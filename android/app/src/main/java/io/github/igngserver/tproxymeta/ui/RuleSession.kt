package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.BackendRepository
import io.github.igngserver.tproxymeta.core.DaemonStatus
import io.github.igngserver.tproxymeta.core.ProfileMeta
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RuleState(
    val draft: RuleDraft? = null,
    val loading: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
    val receipt: String? = null
)

// Owned by the activity ViewModel. Do not put profile YAML or large lists in a saved-state Bundle.
class RuleSession internal constructor(
    private val scope: CoroutineScope,
    private val read: suspend (String) -> String,
    private val getStatus: suspend () -> DaemonStatus,
    private val save: suspend (ProfileMeta, String, DaemonStatus, String) -> DaemonStatus,
    private val reload: suspend () -> DaemonStatus
) {
    constructor(scope: CoroutineScope, repo: BackendRepository) : this(
        scope, repo::readProfileRaw, repo::getStatus, repo::saveEditedYaml, repo::reload
    )

    private val current = MutableStateFlow(RuleState())
    val state = current.asStateFlow()
    private var reading: Job? = null

    fun load(id: String, discard: Boolean = false) {
        if (id.isBlank() || current.value.saving) return
        if (!discard && current.value.draft?.dirty == true) return
        reading?.cancel()
        val previous = current.value.draft?.takeIf { !discard && it.profileId == id }
        current.value = RuleState(draft = previous, loading = true)
        reading = scope.launch {
            try {
                val yaml = read(id)
                val document = previous?.document?.takeIf { it.source == yaml }
                    ?: withContext(Dispatchers.Default) { RuleDocument.parse(yaml) }
                current.value = RuleState(RuleDraft(id, document))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.value = RuleState(error = if (e is org.yaml.snakeyaml.error.YAMLException)
                    "无法解析配置，请检查 YAML 原文" else e.message ?: "读取规则失败")
            }
        }
    }

    fun edit(draft: RuleDraft) {
        val old = current.value
        if (!old.saving && !old.loading && old.draft?.document === draft.document) current.value = RuleState(draft)
    }

    fun protectDraft(id: String) {
        val draft = current.value.draft
        check(draft == null || !draft.dirty || draft.profileId != id) {
            "此配置还有规则草稿，请先到规则页应用或放弃修改"
        }
    }

    suspend fun apply(profile: ProfileMeta): DaemonStatus {
        val draft = checkNotNull(current.value.draft)
        check(draft.profileId == profile.id && draft.dirty)
        current.value = RuleState(draft, saving = true)
        var attempted: String? = null
        try {
            val (output, parsed) = withContext(Dispatchers.Default) {
                val yaml = draft.document.render(draft.rows)
                yaml to RuleDocument.parse(yaml)
            }
            val status = getStatus()
            check(status.activeProfile == profile.id) { "当前配置已切换，请切回原配置" }
            val baseline = read(profile.id)
            val write = draft.needsWrite(baseline, output)
            attempted = output
            val after = when {
                write -> save(profile, output, status, baseline)
                status.enabled -> reload()
                else -> getStatus()
            }
            check(after.activeProfile == profile.id && read(profile.id) == output) {
                "未能确认保存结果，请检查当前配置"
            }
            val receipt = after.saveReceipt()
            current.value = RuleState(RuleDraft(profile.id, parsed), receipt = receipt)
            return after
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A timeout can occur after commit-profile but before reload. Reconcile before retry.
            val committed = attempted?.takeIf { runCatching { read(profile.id) }.getOrNull() == it }
            val prefix = if (committed != null) "文件已写入，应用结果未确认" else "保存或应用失败"
            val message = "$prefix · ${if (e is org.yaml.snakeyaml.error.YAMLException) "请检查配置语法" else e.message ?: "请检查内核和配置"}"
            current.value = RuleState(draft.copy(committed = committed ?: draft.committed), error = message)
            error(message)
        }
    }
}

fun DaemonStatus.saveReceipt(): String {
    check(runtimeState != "error") { lastError.ifBlank { "内核报告异常" } }
    return when {
        !enabled -> "已保存 · 启动服务后加载"
        runtimeState == "sleep_wifi" -> "已保存 · 退出 Wi-Fi 休眠后加载"
        runtimeState != "active" || !mihomoRunning || !rulesIntact -> error("内核或透明代理路由未就绪")
        proxyMode != "rule" -> "已重载 · 切回规则模式后分流"
        else -> "已保存并重载 · 规则模式"
    }
}
