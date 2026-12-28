package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.CorePaths
import io.github.igngserver.tproxymeta.core.NetworkDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal data class DiagnosticsState(
    val input: String = "",
    val uid: Int? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val snapshot: NetworkDiagnostics? = null,
    val paths: CorePaths? = null,
    val sampledAt: Long = 0
) {
    val requestedUid = input.trim().takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()
    val invalid = input.isNotBlank() && requestedUid == null
}

internal class DiagnosticsSession(
    private val scope: CoroutineScope,
    private val read: suspend (Int?) -> NetworkDiagnostics,
    private val observe: suspend (Int) -> CorePaths?
) {
    private val current = MutableStateFlow(DiagnosticsState())
    val state = current.asStateFlow()

    fun edit(input: String) {
        if (!current.value.loading) current.value = current.value.copy(input = input)
    }

    fun refresh() {
        val before = current.value
        if (before.loading || before.invalid) return
        val uid = before.requestedUid
        val request = DiagnosticsState(input = before.input, uid = uid)
        // Keep expanded details in place during a refresh, never across different UIDs.
        current.value = if (uid == before.uid) before.copy(loading = true, failed = false)
            else request.copy(loading = true)
        scope.launch {
            val snapshot = try {
                read(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Root and JSON errors can contain the raw response.
                current.value = request.copy(failed = true)
                return@launch
            }
            val sampledAt = Instant.now().epochSecond
            val paths = if (uid != null && snapshot.coreAlive) {
                try {
                    observe(uid)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else null
            current.value = request.copy(snapshot = snapshot, paths = paths, sampledAt = sampledAt)
        }
    }
}

internal fun phaseLabel(phase: String) = when (phase) {
    "active" -> "运行中"
    "bypass" -> "快速旁路"
    "suspended" -> "休眠 · 已停核"
    "stopped" -> "已停止"
    "starting" -> "启动中"
    "switching" -> "切换中"
    "degraded" -> "运行降级"
    "error" -> "运行异常"
    else -> "未知"
}

internal fun routeLabel(route: String) = when (route) {
    "installed" -> "已安装"
    "absent" -> "未安装"
    "incomplete" -> "不完整"
    "conflict" -> "冲突"
    else -> "未知"
}

private val eventFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

internal fun eventTime(seconds: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    if (seconds <= 0) return "未知"
    return try {
        eventFormat.format(Instant.ofEpochSecond(seconds).atZone(zone))
    } catch (_: java.time.DateTimeException) {
        "未知"
    }
}

internal fun pathSummary(paths: CorePaths?): String = when {
    paths == null || paths == CorePaths(0, 0, 0) -> "未知"
    else -> "DIRECT ${paths.direct} · 转发 ${paths.forwarded} · 未知 ${paths.unknown}"
}
