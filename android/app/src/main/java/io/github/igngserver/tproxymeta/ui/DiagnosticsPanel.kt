package io.github.igngserver.tproxymeta.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.igngserver.tproxymeta.core.NetworkDiagnostics

@Composable
internal fun DiagnosticsPanel(session: DiagnosticsSession) {
    val state by session.state.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    val focus = LocalFocusManager.current
    ScrollToTop { scroll.animateScrollTo(0) }
    LaunchedEffect(session) { session.refresh() }
    fun submit() {
        focus.clearFocus()
        session.refresh()
    }

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = state.input, onValueChange = session::edit, modifier = Modifier.weight(1f),
                enabled = !state.loading, singleLine = true, isError = state.invalid,
                shape = MaterialTheme.shapes.medium, label = { Text("UID（留空查全局）") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = if (state.input.isEmpty()) null else ({
                    IconButton(onClick = { session.edit("") }, enabled = !state.loading) {
                        Icon(Icons.Rounded.Close, "清除 UID")
                    }
                })
            )
            FilledTonalButton(onClick = ::submit, enabled = !state.loading && !state.invalid) {
                Text(if (state.requestedUid != state.uid) "查询" else "刷新")
            }
        }
        if (state.invalid) {
            Text("请输入 0 至 ${Int.MAX_VALUE} 的数字 UID", color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (state.failed) {
            EmptyPanel("网络诊断不可用", "请检查 Root 授权和模块版本。旧模块可能不支持诊断。",
                if (state.invalid) null else "重试", ::submit)
        }
        val data = state.snapshot ?: return@Column
        val scope = state.uid?.let { "UID $it" } ?: "全局"
        Caption("$scope · 采样于 ${eventTime(state.sampledAt)}", Modifier.padding(horizontal = 6.dp))
        HealthCard(data)
        AppCard {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("连接路径 · $scope", style = MaterialTheme.typography.titleMedium)
                Text("核心内观测", style = MaterialTheme.typography.labelLarge)
                Text(pathSummary(state.paths), style = MaterialTheme.typography.bodyMedium)
                Caption(if (state.uid == null) "输入 UID 可查看当前可识别的核心连接和 RETURN 命中。"
                    else "DIRECT 仍经过核心。缺少 UID 或连接记录时，无法判断是否原生直通。")
                CardDivider()
                Text("RETURN 命中", style = MaterialTheme.typography.labelLarge)
                DiagnosticRow("IPv4", data.ipv4ReturnHits?.toString() ?: "未知")
                DiagnosticRow("NAT", data.natReturnHits?.toString() ?: "未知")
                DiagnosticRow("IPv6", data.ipv6ReturnHits?.toString() ?: "未知")
                Caption("自上次更新规则起累计。NAT 只统计新连接，无法据此确定 DNS 请求来源。")
            }
        }
        DiagnosticDetails("路由与策略", Icons.AutoMirrored.Rounded.AltRoute) {
            DiagnosticRow("DNS 模式", when (data.dnsMode) {
                "auto" -> "自动"
                "system" -> "系统"
                else -> "未知"
            })
            DiagnosticRow("IPv6 模式", when (data.ipv6Mode) {
                "dual" -> "双栈"
                "fallback" -> "兼容回落"
                else -> "未知"
            })
            DiagnosticRow("IPv4 路由", routeLabel(data.ipv4Route))
            DiagnosticRow("IPv6 路由", routeLabel(data.ipv6Route))
            DiagnosticRow("iptables 后端", data.iptablesBackend)
            DiagnosticRow("fwmark", data.fwmark)
            DiagnosticRow("规则优先级", data.priority.toString())
            DiagnosticRow("路由表", data.table.toString())
        }
        DiagnosticDetails("最近事件 · 本地时间", Icons.Rounded.History) {
            DiagnosticRow("核心就绪", eventTime(data.coreAt))
            DiagnosticRow("热重载", eventTime(data.reloadAt))
            DiagnosticRow("网络变化", eventTime(data.networkAt))
            DiagnosticRow("规则更新", eventTime(data.rulesAt))
        }
    }
}

@Composable
private fun HealthCard(data: NetworkDiagnostics) {
    val color = when (data.phase) {
        "active" -> AppColors.ActiveGreen
        "bypass", "suspended" -> AppColors.SleepAmber
        "degraded", "error" -> AppColors.ErrorRed
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    AppCard {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("网络诊断", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                ChipStatus(phaseLabel(data.phase), color)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HealthIndicator("流量接管", if (data.takeoverActive) "已接管" else "未接管")
                HealthIndicator("核心存活", if (data.coreAlive) "存活" else "未运行")
            }
            DiagnosticRow("端口监听", if (data.listenersReady) "就绪" else "未就绪")
            DiagnosticRow("透明代理规则", if (data.rulesIntact) "完整" else "不完整")
            DiagnosticRow("故障阻断规则", if (data.guardAttached) "已挂载" else "未挂载")
            DiagnosticRow("连接跟踪", if (data.flowTracking) "已启用" else "未启用")
            Caption("监听就绪仅表示本地端口可用，无法确认外网连通或 DNS 查询成功。")
        }
    }
}

@Composable
private fun RowScope.HealthIndicator(title: String, value: String) {
    Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp)) {
            Caption(title)
            Text(value, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun DiagnosticDetails(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val angle by animateFloatAsState(if (open) 180f else 0f, tween(Motion.normal), label = "expand")
    AppCard {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Icon(Icons.Rounded.ExpandMore, if (open) "收起" else "展开", Modifier.rotate(angle))
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Caption(label, Modifier.weight(1f))
        Text(value.takeUnless { it.isBlank() || it == "unknown" } ?: "未知",
            modifier = Modifier.weight(1.6f), textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium)
    }
}
