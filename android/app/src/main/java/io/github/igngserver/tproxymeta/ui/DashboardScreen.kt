package io.github.igngserver.tproxymeta.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.igngserver.tproxymeta.core.TrafficStats

private val ROOT_MANAGER_PACKAGES = listOf(
    "me.weishu.kernelsu" to "KernelSU",
    "com.rifsxd.ksunext" to "KernelSU Next",
    "com.sukisu.ultra" to "SukiSU Ultra",
    "com.zayu.mizu" to "MizuSU",
    "me.bmax.apatch" to "APatch",
    "com.topjohnwu.magisk" to "Magisk"
)

private fun findRootManager(context: Context): Pair<String, Intent>? {
    val pm = context.packageManager
    for ((pkg, label) in ROOT_MANAGER_PACKAGES) {
        val intent = pm.getLaunchIntentForPackage(pkg)
        if (intent != null) {
            return label to intent
        }
    }
    return null
}

@Composable
fun DashboardScreen(
    state: UiState,
    vm: MainViewModel,
    onSettings: (String) -> Unit,
    onProxies: (String) -> Unit,
    onMonitor: (String) -> Unit,
    onRules: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val rootManager = remember { findRootManager(context) }
    val status = state.status
    val ruleState by vm.rules.state.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    ScrollToTop { scroll.animateScrollTo(0) }
    val enabled = state.rootGranted && !state.loading && !state.busy && state.backendError == null
    val haptic = LocalHapticFeedback.current
    val wide = LocalWide.current

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = pagePadding, vertical = 8.dp)) {
        if (state.backendError != null) {
            EmptyPanel(
                if (!state.rootGranted) "需要 Root 权限" else "暂时无法连接控制模块",
                state.backendError + if (state.lastSync > 0) " · 上次同步 ${formatTime(state.lastSync)}" else "",
                "重新检测", vm::refreshAll
            )
            if (!state.rootGranted && rootManager != null) {
                TextButton(onClick = {
                    runCatching { context.startActivity(rootManager.second) }.onFailure { vm.showMessage("无法打开权限管理器") }
                }) { Text("打开 ${rootManager.first}") }
            }
            Spacer(Modifier.height(12.dp))
        }
        val controls: @Composable () -> Unit = {
            ServiceCard(state, vm, enabled) { onMonitor("connections") }
            if (state.backendError == null && state.lastSync > 0) {
                Spacer(Modifier.height(12.dp))
                SegmentedChoiceBar(listOf("rule" to "规则模式", "global" to "全局代理", "direct" to "全局直连"),
                    status.proxyMode, enabled) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    vm.setProxyMode(it)
                }
            }
        }
        val options: @Composable () -> Unit = {
            if (ruleState.draft?.dirty == true) {
                AppCard {
                    ActionSettingRow("有待处理的规则", ruleState.error ?: "本地草稿尚未应用", "查看 ›") { onRules(false) }
                }
                Spacer(Modifier.height(12.dp))
            }
            val group = state.proxyGroups.find { it.name == if (status.proxyMode == "global") "GLOBAL"
                else state.pinnedGroup.ifBlank { state.selectedGroupName } } ?: state.proxyGroups.firstOrNull()
            AppCard {
                if (status.mihomoRunning && state.backendError == null && status.proxyMode != "direct") {
                    ActionSettingRow(
                        if (state.proxyError != null) "暂时无法读取策略组" else group?.now?.ifBlank { null } ?: "选择代理",
                        state.proxyError ?: group?.let { "${it.name} · ${it.all.size} 个选项" } ?: "查看策略组",
                        if (state.proxyError != null) "重试 ›" else group?.let { delayLabel(state.nodesMap[it.now]?.delay) } ?: "查看 ›"
                    ) {
                        group?.let { vm.selectGroupTab(it.name) }
                        onProxies("groups")
                    }
                    CardDivider()
                }
                ActionSettingRow(
                    state.profiles.find { it.id == status.activeProfile }?.name ?: "添加配置",
                    if (state.profiles.isEmpty()) "导入订阅或本地 YAML" else "当前配置 · 共 ${state.profiles.size} 份",
                    "管理 ›"
                ) { onProxies("profiles") }
            }
            if (state.appearance.shortcuts.isNotEmpty()) {
                SectionTitle("快捷操作")
                state.appearance.shortcuts.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { id ->
                            val source = remember { MutableInteractionSource() }
                            val testing = id == "speed" && state.testingGroup
                            Surface(
                                onClick = {
                                    when (id) {
                                        "speed" -> if (testing) vm.cancelTests() else {
                                            if (state.proxyGroups.isEmpty()) onProxies("groups") else vm.testCurrentGroup()
                                        }
                                        "profiles" -> onProxies("profiles")
                                        "logs" -> onMonitor("logs")
                                        "add" -> onRules(true)
                                        else -> if (enabled) onSettings(id) else vm.showMessage("请等待服务连接")
                                    }
                                },
                                interactionSource = source, modifier = Modifier.weight(1f).pressFeedback(source),
                                shape = MaterialTheme.shapes.large
                            ) {
                                Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Icon(when (id) {
                                        "speed" -> if (testing) Icons.Rounded.Stop else Icons.Rounded.Speed
                                        "add" -> Icons.Rounded.AddCircleOutline
                                        "wifi" -> Icons.Rounded.Wifi
                                        "apps" -> Icons.Rounded.Apps
                                        "logs" -> Icons.AutoMirrored.Rounded.Notes
                                        else -> Icons.Rounded.FolderOpen
                                    }, null, tint = MaterialTheme.colorScheme.primary)
                                    Text(if (testing) "取消测速" else shortcutNames[id].orEmpty(),
                                        style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                Column(Modifier.weight(1f)) { controls() }
                Column(Modifier.weight(1f)) { options() }
            }
        } else {
            controls()
            SectionTitle("代理与配置")
            options()
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ServiceCard(state: UiState, vm: MainViewModel, enabled: Boolean, monitor: () -> Unit) {
    val status = state.status
    val scheme = MaterialTheme.colorScheme
    val offline = state.backendError != null || state.lastSync == 0L
    val sleeping = status.runtimeState == "sleep_wifi"
    val active = !offline && status.runtimeState == "active" && status.mihomoRunning && status.rulesIntact
    val broken = !offline && (status.runtimeState == "error" || status.enabled && !sleeping && !active)
    val temporary = active && status.wifiAutoSleep && status.onBypassWifi
    val title = state.serviceAction ?: when {
        state.backendError != null -> "状态未知"
        offline -> "正在连接"
        broken -> "服务异常"
        sleeping -> "Wi-Fi 休眠"
        temporary -> "临时开启"
        active -> "代理运行中"
        else -> "服务已停止"
    }
    val background by animateColorAsState(when {
        broken -> scheme.errorContainer
        active -> scheme.primaryContainer
        else -> scheme.surfaceVariant
    }, tween(360), label = "service")
    val haptic = LocalHapticFeedback.current
    Surface(shape = MaterialTheme.shapes.extraLarge, color = background, contentColor = when {
        broken -> scheme.onErrorContainer
        active -> scheme.onPrimaryContainer
        else -> scheme.onSurface
    }) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    ChipStatus(title, when {
                        offline -> scheme.onSurfaceVariant
                        broken -> scheme.error
                        active -> AppColors.ActiveGreen
                        sleeping -> AppColors.SleepAmber
                        else -> scheme.onSurfaceVariant
                    })
                    Spacer(Modifier.height(10.dp))
                    Text(when {
                        offline -> "本机控制端"
                        sleeping || temporary -> status.currentWifiSsid.ifBlank { "免代理 Wi-Fi" }
                        active -> when (status.appMode) {
                            "whitelist" -> "仅白名单 · ${status.whitelistCount} 个应用"
                            "blacklist" -> "排除黑名单 · ${status.blacklistCount} 个应用"
                            else -> "全部应用"
                        }
                        broken -> status.lastError.ifBlank { "检查内核和透明代理路由" }
                        else -> "轻触电源启动"
                    }, style = MaterialTheme.typography.bodyMedium)
                }
                val source = remember { MutableInteractionSource() }
                FilledIconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        vm.toggleProxy()
                    },
                    enabled = enabled, shape = CircleShape, interactionSource = source,
                    modifier = Modifier.padding(start = 12.dp).size(68.dp).pressFeedback(source)
                ) {
                    if (state.serviceAction != null || offline && state.loading) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                    } else Icon(Icons.Rounded.PowerSettingsNew, if (status.enabled) "停止服务" else "启动服务", Modifier.size(32.dp))
                }
            }
            if (!offline && (sleeping || temporary || broken)) {
                Toolbar {
                    if (broken) FilledTonalButton(onClick = vm::reloadCore, enabled = enabled) { Text("重载重试") }
                    if (sleeping) FilledTonalButton(onClick = vm::forceStartOnBypassWifi, enabled = enabled) { Text("临时开启") }
                    if (temporary) FilledTonalButton(onClick = vm::resumeWifiSleep, enabled = enabled) { Text("恢复休眠") }
                }
            }
            if (active) {
                Column(Modifier.fillMaxWidth().clickable(onClickLabel = "查看连接", onClick = monitor)) {
                    TrafficSummary(state, state.appearance.chart)
                }
            }
        }
    }
}

@Composable
fun TrafficSummary(state: UiState, graph: Boolean) {
    if (state.trafficError != null) {
        Text("无法读取流量 · ${state.trafficError}", style = MaterialTheme.typography.bodyMedium)
        return
    }
    if (state.samples.isEmpty()) {
        Text("等待流量采样…", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val traffic = state.traffic
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("↓ 下载" to traffic.downSpeed, "↑ 上传" to traffic.upSpeed).forEach { (label, speed) ->
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.labelLarge)
                Crossfade(if (state.samples.size < 2) "—" else formatSpeed(speed),
                    animationSpec = tween(Motion.normal), label = "traffic rate") { rate ->
                    Text(rate, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"))
                }
            }
        }
    }
    if (graph && state.samples.size >= 2) TrafficChart(state.samples)
    Text("${traffic.connectionsCount} 个连接  ·  累计 ${formatBytes(traffic.upTotal + traffic.downTotal)}",
        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun TrafficChart(samples: List<TrafficStats>) {
    val down = LocalContentColor.current
    val up = MaterialTheme.colorScheme.primary
    val progress = remember { Animatable(1f) }
    LaunchedEffect(samples) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(Motion.expand))
    }
    Canvas(Modifier.fillMaxWidth().height(64.dp).padding(vertical = 8.dp)
        .semantics { contentDescription = "近期下载实线与上传虚线趋势" }) {
        val peak = samples.maxOf { maxOf(it.downSpeed, it.upSpeed, 1L) }
        fun trace(value: (TrafficStats) -> Long): Path = Path().apply {
            samples.forEachIndexed { index, sample ->
                val x = size.width * (index + 1 - progress.value) / (samples.size - 1)
                val y = size.height * (1f - value(sample).toFloat() / peak)
                if (index == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        clipRect {
            drawPath(trace { it.downSpeed }, down, style = Stroke(width = 2.dp.toPx()))
            drawPath(trace { it.upSpeed }, up, style = Stroke(width = 1.5.dp.toPx(),
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(12f, 6f))))
        }
    }
}
