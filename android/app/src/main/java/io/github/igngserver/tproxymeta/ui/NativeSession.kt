package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.AppIdentity
import io.github.igngserver.tproxymeta.core.DaemonStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val packagePattern = Regex("""[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)*""")

internal fun validPackageName(name: String) = name.length <= 255 && packagePattern.matches(name)

// The module treats an explicit @0 and a bare package as the same owner entry.
private fun nativeKey(entry: String) = entry.removeSuffix("@0")

internal data class NativeDraft(val original: Set<String>, val selected: Set<String> = original) {
    val dirty get() = original != selected

    fun toggle(entry: String) = copy(
        selected = if (entry in selected) selected - entry else selected + entry
    )

    fun merge(latest: Set<String>): Set<String> {
        val removed = original - selected
        val retained = latest.filterNotTo(linkedSetOf()) { nativeKey(it) in removed }
        val present = retained.mapTo(hashSetOf(), ::nativeKey)
        return retained + (selected - original - present)
    }
}

internal data class NativeState(
    val draft: NativeDraft? = null,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val saveFailed: Boolean = false,
    val finding: Boolean = false,
    val notice: String? = null,
    val candidates: Map<String, AppIdentity> = emptyMap(),
    val searched: String? = null
) {
    // Keep saved but uninstalled entries visible and removable, even if UID lookup fails.
    val groups get() = (draft?.original.orEmpty() + candidates.keys + draft?.selected.orEmpty())
        .groupBy { it.substringBefore('@') }.entries.sortedByDescending { it.key == searched }
    val missingAdditions get() = draft != null && draft.selected.any { it !in draft.original && it !in candidates }
}

internal class NativeSession(
    private val scope: CoroutineScope,
    private val read: suspend () -> Set<String>,
    private val write: suspend (Set<String>) -> DaemonStatus,
    private val suggestions: suspend () -> Map<String, List<AppIdentity>>,
    private val lookup: suspend (String) -> List<AppIdentity>
) {
    private val current = MutableStateFlow<NativeState?>(null)
    val state = current.asStateFlow()
    private var reading: Job? = null
    private val resolved = mutableSetOf<String>()
    private val lookupLock = Mutex()

    fun close() {
        if (current.value?.saving == true) return
        reading?.cancel()
        resolved.clear()
        current.value = null
    }

    fun open() {
        if (current.value?.draft != null || current.value?.loading == true) return
        current.value = NativeState()
        reading = scope.launch {
            val saved = try {
                read().mapTo(linkedSetOf(), ::nativeKey)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.value = NativeState(loading = false)
                return@launch
            }
            current.value = NativeState(NativeDraft(saved), loading = false, finding = true)
            find(null) { suggestions() }
        }
    }

    fun search(name: String) {
        val state = current.value ?: return
        if (state.draft == null || state.saving || state.finding || !validPackageName(name)) return
        current.value = state.copy(finding = true, notice = null, searched = null)
        reading = scope.launch { find(name) { mapOf(name to lookup(name)) } }
    }

    // Called only for visible saved packages, once per dialog, including all their profiles.
    suspend fun resolveSaved(name: String) = lookupLock.withLock {
        if (name in resolved || !validPackageName(name)) return@withLock
        val identities = try {
            lookup(name)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        resolved.add(name)
        val state = current.value ?: return@withLock
        val matches = identities.filter { name in it.packages }.associateBy { it.entry(name) }
        current.value = state.copy(candidates = matches.filterKeys { it in state.draft?.original.orEmpty() } + state.candidates)
    }

    private suspend fun find(name: String?, query: suspend () -> Map<String, List<AppIdentity>>) {
        try {
            val result = lookupLock.withLock { query() }
            val matches = buildMap {
                for ((pkg, identities) in result) {
                    for (identity in identities.sortedBy { it.userId }) {
                        put(identity.entry(pkg), identity)
                    }
                }
            }
            resolved.addAll(result.keys)
            val state = current.value ?: return
            current.value = state.copy(
                candidates = state.candidates.filterKeys { it.substringBefore('@') !in result } + matches,
                finding = false, searched = name?.takeIf { matches.isNotEmpty() },
                notice = when {
                    matches.isNotEmpty() -> null
                    name == null -> "未找到消息或推送候选，可按包名查询其他应用。"
                    else -> "未找到该包的用户或分身。"
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            current.value = current.value?.copy(finding = false, notice = "无法查询用户和共享 UID，请按包名重试。")
        }
    }

    fun toggle(entry: String) {
        val state = current.value ?: return
        val draft = state.draft ?: return
        if (!state.saving && (entry in draft.original || entry in draft.selected || entry in state.candidates)) {
            current.value = state.copy(draft = draft.toggle(entry), saveFailed = false)
        }
    }

    suspend fun save(): DaemonStatus? {
        val state = current.value ?: return null
        val draft = state.draft ?: return null
        if (!draft.dirty || state.saving || state.finding || state.missingAdditions) return null
        current.value = state.copy(saving = true, saveFailed = false)
        return try {
            val saved = write(draft.merge(read()))
            resolved.clear()
            current.value = null
            saved
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            current.value = state.copy(saveFailed = true)
            null
        }
    }
}
