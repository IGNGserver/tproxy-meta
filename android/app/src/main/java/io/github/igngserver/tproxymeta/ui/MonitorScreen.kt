@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.igngserver.tproxymeta.core.ConnectionInfo

@Composable
fun MonitorScreen(
    state: UiState,
    vm: MainViewModel,
    page: String,
    onPage: (String) -> Unit,
    onAdd: (String, String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var protocol by rememberSaveable { mutableStateOf("全部") }
    val list = rememberLazyListState()
    ScrollToTop { list.animateScrollToItem(0) }
    val status = state.status
    var frozen by remember(status.activeProfile, status.mihomoPid, state.backendError) { mutableStateOf<List<ConnectionInfo>?>(null) }
    var detail by remember(status.activeProfile, status.mihomoPid, state.backendError) { mutableStateOf<ConnectionInfo?>(null) }
    val visible = page == "connections" || page == "sources"
    DisposableEffect(visible) {
        vm.watchConnections(visible)
        onDispose { vm.watchConnections(false) }
    }
    val live = state.connections
    val scrolling by remember { derivedStateOf { list.isScrollInProgress } }
    LaunchedEffect(scrolling, page) {
        if (scrolling && visible && frozen == null) frozen = live
    }
    val snapshot = frozen ?: live
    val filtered = remember(snapshot, query, protocol) {
        val keyword = query.trim()
        snapshot.orEmpty().filter {
            (protocol == "全部" || it.network.equals(protocol, true)) &&
                (keyword.isEmpty() || listOf(it.host, it.destination, it.source, it.port, it.rule, it.payload)
                    .any { field -> field.contains(keyword, true) } || it.chains.any { policy -> policy.contains(keyword, true) })
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = pagePadding)) {
        SegmentedChoiceBar(listOf("connections" to "连接", "traffic" to "流量", "sources" to "来源",
            "diagnostics" to "诊断", "logs" to "日志"),
            page) {
            frozen = null
            onPage(it)
        }
        if (page == "diagnostics") {
            DiagnosticsPanel(vm.diagnostics)
            return@Column
        }
        if (page == "logs") {
            LogsPanel(state, vm)
            return@Column
        }
        if (state.backendError != null || !status.mihomoRunning) {
            Spacer(Modifier.height(12.dp))
            EmptyPanel(if (state.backendError != null) "控制模块离线" else "内核未运行",
                state.backendError ?: "启动后可查看连接与流量，历史日志仍可查阅。", "刷新", vm::refreshAll)
            return@Column
        }
        LazyColumn(state = list, contentPadding = PaddingValues(vertical = 12.dp), modifier = Modifier.fillMaxSize()) {
            item("summary") {
                AppCard {
                    Column(Modifier.padding(18.dp)) {
                        TrafficSummary(state, true)
                        if (!visible && state.samples.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            CardDivider()
                            Spacer(Modifier.height(12.dp))
                            Text("已下载 ${formatBytes(state.traffic.downTotal)}")
                            Text("已上传 ${formatBytes(state.traffic.upTotal)}")
                            Caption("累计量来自当前内核。曲线保留最近 ${state.samples.size} 个前台样本，暂停浏览时曲线仍会更新。")
                        }
                    }
                }
            }
            if (!visible) return@LazyColumn
            item("filter") {
                SearchField(query, "域名、IP、策略或命中规则") { query = it }
                Toolbar {
                    TextButton(onClick = { frozen = if (frozen == null) live else null }, enabled = live != null) {
                        Icon(if (frozen == null) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null)
                        Text(if (frozen == null) "暂停列表" else "恢复实时")
                    }
                    ChoiceMenu(protocol, listOf("全部", "TCP", "UDP"), { it }) { protocol = it }
                    Text("${filtered.size} 条", style = MaterialTheme.typography.labelLarge)
                }
                if (frozen != null) {
                    val count = remember(frozen, live) {
                        val ids = frozen.orEmpty().mapTo(hashSetOf()) { it.id }
                        live.orEmpty().count { it.id !in ids }
                    }
                    Caption("列表已暂停 · ${count} 条新连接", Modifier.padding(bottom = 10.dp))
                }
            }
            if (snapshot == null || filtered.isEmpty()) {
                item("empty") {
                    EmptyPanel(if (snapshot == null) "等待连接数据" else "没有匹配的连接",
                        state.trafficError ?: "仅展示当前内核返回的连接。", "重置筛选") { query = ""; protocol = "全部" }
                }
            } else if (page == "sources") {
                val sources = filtered.filter { it.source.isNotBlank() }.groupBy { it.source }.toList()
                item { Caption("仅按连接来源 IP 汇总。地址可能变化，无法据此确定设备身份。", Modifier.padding(12.dp)) }
                if (sources.isEmpty()) item { Caption("当前连接没有来源地址") }
                itemsIndexed(sources, key = { _, pair -> "source:${pair.first}" }) { index, (ip, items) ->
                    GroupItem(index, sources.size) {
                        ActionSettingRow(ip, "${items.size} 个连接 · ${formatBytes(items.sumOf { it.download + it.upload })}", "查看 ›") {
                            query = ip
                            onPage("connections")
                        }
                    }
                }
            } else {
                itemsIndexed(filtered, key = { _, item -> "conn:${item.id}" }) { index, item ->
                    GroupItem(index, filtered.size) {
                        Column(Modifier.fillMaxWidth().clickable {
                            frozen = snapshot
                            detail = item
                        }.padding(horizontal = 16.dp, vertical = 13.dp)) {
                            Text(item.target.ifBlank { item.network }, style = MaterialTheme.typography.bodyLarge)
                            Caption(listOf(item.network.uppercase(), item.source, item.chains.lastOrNull().orEmpty(),
                                formatBytes(item.download + item.upload)).filter { it.isNotBlank() }.joinToString(" · "))
                        }
                    }
                }
            }
        }
    }
    detail?.let { item ->
        ModalBottomSheet(onDismissRequest = { detail = null }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(item.target, style = MaterialTheme.typography.titleLarge)
                        Caption("来源 ${item.source}  ·  ${item.network.uppercase()}  →  ${item.destination}  ${item.port}")
                        Text("内核命中 · " + item.rule.ifBlank { "未返回" } + " " + item.payload)
                        Text("出站链 · " + item.chains.asReversed().joinToString(" → ").ifBlank { "未返回" })
                        Caption("下载 ${formatBytes(item.download)} · 上传 ${formatBytes(item.upload)}")
                    }
                }
                Toolbar {
                    Button(onClick = {
                        detail = null
                        onAdd(item.target, item.chains.asReversed().firstOrNull { it in state.nodesMap }.orEmpty())
                    }, enabled = item.target.isNotBlank()) { Text("为目标创建规则") }
                    TextButton(onClick = { detail = null; vm.closeConnection(item.id) }) { Text("关闭此连接") }
                }
                if (item.source.isNotBlank()) {
                    TextButton(onClick = {
                        detail = null
                        onAdd("SRC-IP-CIDR,${item.source}", "")
                    }) { Text("为来源 IP 创建规则") }
                }
            }
        }
    }
}

@Composable
private fun LogsPanel(state: UiState, vm: MainViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf("全部") }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { vm.loadLogs() }
    val list = rememberLazyListState()
    ScrollToTop { list.animateScrollToItem(0) }
    val lines = remember(state.logs, query, level) {
        state.logs.lineSequence().filter {
            it.isNotBlank() && it.contains(query.trim(), true) && (level == "全部" || it.contains(level, true))
        }.toList()
    }
    LazyColumn(state = list, contentPadding = PaddingValues(vertical = 10.dp)) {
        item {
            SearchField(query, "搜索内核或守护进程日志") { query = it }
            Toolbar {
                ChoiceMenu(level, listOf("全部", "error", "warn", "info", "debug"), { it }) { level = it }
                TextButton(onClick = vm::loadLogs) { Text("刷新日志") }
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(redactLogs(lines.joinToString("\n"))))
                    vm.showMessage("已隐藏常见凭据、链接和 IP，分享前请复查")
                }, enabled = lines.isNotEmpty()) { Text("脱敏复制") }
            }
        }
        if (lines.isEmpty()) item { Caption("暂无匹配日志") }
        itemsIndexed(lines) { _, line ->
            Text(line, Modifier.padding(vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
    }
}

// The API can enumerate the same connections in a different order each time.
// Preserve surviving IDs while replacing their counters and append arrivals at the end.
internal fun stableConnections(previous: List<ConnectionInfo>?, updates: List<ConnectionInfo>): List<ConnectionInfo> {
    if (previous.isNullOrEmpty()) return updates
    val pending = updates.associateByTo(linkedMapOf()) { it.id }
    return buildList(updates.size) {
        for (item in previous) pending.remove(item.id)?.let { add(it) }
        addAll(pending.values)
    }
}

internal fun redactLogs(text: String): String = text
    .replace(Regex("""(?i)(authorization|secret|token|password|api[-_]?key)["']?\s*[:=].*"""), "[凭据已隐藏]")
    .replace(Regex("""(?i)\b[a-z][\w+.-]*://\S+"""), "[链接]")
    .replace(Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b"""), "[IP]")
    .replace(Regex("""(?i)(?:[\da-f]{0,4}:){2,}[\da-f:]+"""), "[IP]")
