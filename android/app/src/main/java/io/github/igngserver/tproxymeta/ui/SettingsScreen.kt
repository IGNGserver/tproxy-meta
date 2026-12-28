@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.igngserver.tproxymeta.R
import io.github.igngserver.tproxymeta.core.InstalledAppInfo
import io.github.igngserver.tproxymeta.tile.TProxyTileService

@Composable
fun SettingsScreen(
    state: UiState,
    vm: MainViewModel,
    dialog: String,
    onClosed: () -> Unit,
    onProfiles: () -> Unit,
    onMonitor: (String) -> Unit
) {
    var showAppPicker by remember { mutableStateOf(false) }
    var showWifiBypassDialog by remember { mutableStateOf(false) }
    var showTestUrlDialog by remember { mutableStateOf(false) }
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val status = state.status
    val enabled = state.backendError == null && state.rootGranted && !state.loading && !state.busy
    val context = LocalContext.current
    val scroll = rememberScrollState()
    ScrollToTop { scroll.animateScrollTo(0) }

    LaunchedEffect(dialog) {
        if (dialog == "apps") {
            vm.loadInstalledAppsIfNeeded()
            showAppPicker = true
        } else if (dialog == "wifi") {
            vm.loadSavedWifi()
            showWifiBypassDialog = true
        }
    }

    fun matches(keywords: String) = keywords.contains(search.trim(), ignoreCase = true)
    val sections = listOf(
        "服务 核心 Root 透明代理 启动 开机 恢复 日志 重载 配置 订阅 YAML DNS 网络诊断 路由 UID 关于 版本",
        "应用 范围 分应用 名单 白名单 黑名单 VPN 绕过 共存 native 原生直通名单 微信 推送 UID 分身",
        "网络 Wi-Fi SSID 休眠 免代理 测速 节点 延迟 URL",
        "外观 交互 深色 浅色 主题 取色 动态 首页 图表 快捷 操作 OLED",
        "快捷控制 磁贴 一键 开关 控制中心"
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = pagePadding, vertical = 8.dp)
    ) {
        SearchField(search, "搜索设置") { search = it }
        if (!enabled && !state.loading && !state.busy) {
            Caption("服务设置不可用 · ${state.backendError.orEmpty()}", Modifier.padding(12.dp))
        }
        if (matches(sections[0])) {
            SectionTitle("服务与配置")
            AppCard {
                ActionSettingRow(
                    "配置与订阅", state.profiles.find { it.id == status.activeProfile }?.name ?: "导入或编辑 YAML",
                    "管理 ›", onProfiles
                )
                CardDivider()
                SwitchSettingRow("开机恢复代理", "沿用关机前的服务状态", status.restoreOnBoot, enabled, vm::setRestoreOnBoot)
                CardDivider()
                ActionSettingRow("内核与路由", "Mihomo · TPROXY ${status.tproxyPort} · DNS 由运行配置管理", "重载") {
                    if (enabled) vm.reloadCore() else vm.showMessage("请等待服务连接")
                }
                CardDivider()
                ActionSettingRow("网络诊断", "接管状态、路由与 UID 连接路径", "查看 ›") { onMonitor("diagnostics") }
                CardDivider()
                ActionSettingRow("运行日志", "查看守护进程和核心事件", "查看 ›") { onMonitor("logs") }
            }
        }
        if (matches(sections[1])) {
            SectionTitle("应用范围")
            AppCard {
                Box(Modifier.padding(12.dp)) {
                    SegmentedChoiceBar(listOf("all" to "全部", "blacklist" to "黑名单", "whitelist" to "白名单"),
                        status.appMode, enabled, vm::setAppMode)
                }
                ActionSettingRow(
                    "分应用名单", "排除黑名单 ${state.blacklist.size} 个 · 仅代理白名单 ${state.whitelist.size} 个",
                    "管理 ›"
                ) {
                    if (enabled) {
                        vm.loadInstalledAppsIfNeeded()
                        showAppPicker = true
                    } else vm.showMessage("请等待服务连接")
                }
                CardDivider()
                ActionSettingRow("原生直通名单", "不经过核心，优先于黑白名单",
                    if (status.protocol >= 2) "${status.nativeCount} 个 ›" else "管理 ›") {
                    vm.native.open()
                }
                CardDivider()
                SwitchSettingRow("绕过 VPN 应用", "与其他 VPN 共存 · 已绕过 ${status.vpnBypassCount} 个",
                    status.bypassVpnApps, enabled, vm::setBypassVpnApps)
            }
        }
        if (matches(sections[2])) {
            SectionTitle("网络与检测")
            AppCard {
                SwitchSettingRow("Wi-Fi 自动休眠", "连接指定网络时停核，离开后自动恢复",
                    status.wifiAutoSleep, enabled, vm::setWifiAutoSleep)
                CardDivider()
                ActionSettingRow("免代理 Wi-Fi", state.wifiBypassList.joinToString("、").ifBlank { "按 SSID 添加" },
                    "${state.wifiBypassList.size} 个 ›") {
                    if (enabled) {
                        vm.loadSavedWifi()
                        showWifiBypassDialog = true
                    } else vm.showMessage("请等待服务连接")
                }
                CardDivider()
                ActionSettingRow("节点测速地址", state.testUrl, "修改") { showTestUrlDialog = true }
            }
        }
        if (matches(sections[3])) {
            SectionTitle("外观与首页")
            AppCard {
                val style = state.appearance
                Box(Modifier.padding(12.dp)) {
                    SegmentedChoiceBar(listOf("system" to "系统", "light" to "浅色", "dark" to "深色", "oled" to "纯黑"),
                        style.mode) { vm.appearance(style.copy(mode = it)) }
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    SwitchSettingRow("动态取色", "使用系统壁纸配色", style.dynamic) {
                        vm.appearance(style.copy(dynamic = it))
                    }
                }
                SwitchSettingRow("首页流量图", "显示近期前台采样", style.chart) {
                    vm.appearance(style.copy(chart = it))
                }
                CardDivider()
                ShortcutSettings(style, vm)
            }
        }
        if (matches(sections[4]) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            SectionTitle("快捷控制")
            AppCard {
                ActionSettingRow(
                    title = "添加控制中心一键开关按钮",
                    subtitle = "下拉控制中心直接开关代理，长按按钮直达本应用",
                    trailingText = "添加 ›",
                    onClick = {
                        try {
                            val sbm = context.getSystemService(StatusBarManager::class.java)
                            sbm?.requestAddTileService(
                                ComponentName(context, TProxyTileService::class.java),
                                "TProxy Meta",
                                Icon.createWithResource(context, R.drawable.ic_tile_proxy),
                                context.mainExecutor
                            ) { resultCode ->
                                when (resultCode) {
                                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
                                        vm.showMessage("已添加到控制中心")
                                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
                                        vm.showMessage("控制中心中已存在该按钮")
                                    else -> Unit
                                }
                            }
                        } catch (_: Throwable) {
                            vm.showMessage("请下拉控制中心 → 编辑，手动添加 TProxy Meta")
                        }
                    }
                )
            }
        }

        if (matches(sections[0])) {
            SectionTitle("关于")
            AppCard {
                ActionSettingRow("TProxy Meta", "本机 Root 控制端 · 退出后服务继续运行", "v2.1.0") { vm.refreshAll() }
            }
        }
        if (sections.take(if (Build.VERSION.SDK_INT >= 33) 5 else 4).none(::matches)) {
            EmptyPanel("没有匹配的设置", "", "清除搜索") { search = "" }
        }
        Spacer(Modifier.height(32.dp))
    }

    NativePickerDialog(state, vm)

    if (showWifiBypassDialog) {
        WifiBypassDialog(
            state = state,
            onDismiss = {
                showWifiBypassDialog = false
                onClosed()
            },
            onSave = { selected ->
                showWifiBypassDialog = false
                onClosed()
                vm.updateWifiBypassList(selected)
            }
        )
    }

    if (showTestUrlDialog) {
        var url by remember { mutableStateOf(state.testUrl) }
        AlertDialog(
            onDismissRequest = { showTestUrlDialog = false },
            title = { Text("节点测速 URL") },
            text = {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("204 测速地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    showTestUrlDialog = false
                    vm.setTestUrl(url)
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showTestUrlDialog = false }) { Text("取消") }
            }
        )
    }

    if (showAppPicker) {
        AppPickerDialog(
            state = state,
            onDismiss = {
                showAppPicker = false
                onClosed()
            },
            onSave = { kind, selected ->
                showAppPicker = false
                onClosed()
                vm.updateAppList(kind, selected)
            }
        )
    }
}

@Composable
private fun WifiBypassDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit
) {
    var draft by remember(state.wifiBypassList) { mutableStateOf(state.wifiBypassList) }
    var manualInput by remember { mutableStateOf("") }
    val currentSsid = state.status.currentWifiSsid

    fun addSsid(raw: String) {
        val clean = raw.trimEnd('\r')
        if (clean.isNotBlank() && clean !in draft) {
            draft = draft + clean
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("不启用服务的 Wi-Fi") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, "关闭")
                        }
                    },
                    actions = {
                        TextButton(onClick = { onSave(draft) }) {
                            Text("保存 (${draft.size})", fontWeight = FontWeight.Bold)
                        }
                    }
                )
            }
        ) { inner ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                item {
                    Text(
                        text = "当手机连接到列表中的任意 Wi-Fi 且开启「指定 Wi-Fi 自动休眠」时，透明代理将自动停核，离开后自动恢复。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (currentSsid.isNotEmpty()) {
                    item {
                        val alreadyIn = currentSsid in draft
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "当前连接的 Wi-Fi",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        currentSsid,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (alreadyIn) {
                                    Text(
                                        "已添加",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AppColors.ActiveGreen
                                    )
                                } else {
                                    FilledTonalButton(
                                        onClick = { addSsid(currentSsid) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("加入列表")
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = manualInput,
                            onValueChange = { manualInput = it },
                            placeholder = { Text("手动输入 Wi-Fi 名称（区分大小写）") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                addSsid(manualInput)
                                manualInput = ""
                            },
                            enabled = manualInput.isNotBlank(),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("添加")
                        }
                    }
                }

                item {
                    SectionTitle("已添加 (${draft.size})", modifier = Modifier.padding(top = 6.dp, bottom = 0.dp))
                }

                if (draft.isEmpty()) {
                    item {
                        Text(
                            "暂无免代理 Wi-Fi，可从上方输入或从下方已保存 Wi-Fi 勾选。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                    }
                } else {
                    items(draft, key = { "added::$it" }) { ssid ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.WifiOff,
                                    contentDescription = null,
                                    tint = AppColors.SleepAmber,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = ssid,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                IconButton(onClick = { draft = draft - ssid }) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "移除",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    SectionTitle("手机已保存的 Wi-Fi", modifier = Modifier.padding(top = 10.dp, bottom = 0.dp))
                }

                if (state.loadingSavedWifi) {
                    item {
                        Box(
                            Modifier.fillMaxWidth().padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                } else if (state.savedWifiList.isEmpty()) {
                    item {
                        Text(
                            "未能读取系统已保存 Wi-Fi，请使用上方输入框手动添加。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(state.savedWifiList, key = { "saved::$it" }) { ssid ->
                        val checked = ssid in draft
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    draft = if (checked) draft - ssid else draft + ssid
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Wifi,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = ssid,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { isChecked ->
                                    draft = if (isChecked) draft + ssid else draft - ssid
                                }
                            )
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPickerDialog(
    state: UiState,
    onDismiss: () -> Unit,
    onSave: (String, Set<String>) -> Unit
) {
    val initialKind = if (state.status.appMode == "whitelist") "whitelist" else "blacklist"
    var activeKind by remember { mutableStateOf(initialKind) }
    var search by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }

    var wlDraft by remember(state.whitelist) { mutableStateOf(state.whitelist) }
    var blDraft by remember(state.blacklist) { mutableStateOf(state.blacklist) }

    val currentSet = if (activeKind == "whitelist") wlDraft else blDraft

    val filteredApps = remember(state.installedApps, search, showSystem, currentSet) {
        val q = search.trim().lowercase()
        state.installedApps
            .filter { app ->
                val matchesSys = showSystem || !app.isSystem || app.packageName in currentSet
                val matchesQuery = q.isEmpty() ||
                    app.label.lowercase().contains(q) ||
                    app.packageName.lowercase().contains(q)
                matchesSys && matchesQuery
            }
            .sortedWith(
                compareByDescending<InstalledAppInfo> { it.packageName in currentSet }
                    .thenBy { it.label.lowercase() }
            )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("分应用代理名单") },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, "关闭")
                        }
                    },
                    actions = {
                        TextButton(onClick = { onSave(activeKind, currentSet) }) {
                            Text("保存 (${currentSet.size})", fontWeight = FontWeight.Bold)
                        }
                    }
                )
            }
        ) { inner ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .padding(horizontal = 16.dp)
            ) {
                SegmentedChoiceBar(
                    options = listOf(
                        "whitelist" to "白名单 (${wlDraft.size})",
                        "blacklist" to "黑名单 (${blDraft.size})"
                    ),
                    selectedKey = activeKind,
                    onSelect = { activeKind = it }
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索应用名或包名") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (activeKind == "whitelist") "白名单模式：仅勾选的应用走代理"
                        else "黑名单模式：勾选的应用绕过代理（可走其他 VPN）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("系统应用", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        Checkbox(checked = showSystem, onCheckedChange = { showSystem = it })
                    }
                }

                if (state.loadingApps) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val checked = app.packageName in currentSet
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val next = if (checked) currentSet - app.packageName
                                        else currentSet + app.packageName
                                        if (activeKind == "whitelist") wlDraft = next else blDraft = next
                                    }
                                    .padding(vertical = 9.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AppIconImage(app.icon, modifier = Modifier.size(36.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = app.packageName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        val next = if (isChecked) currentSet + app.packageName
                                        else currentSet - app.packageName
                                        if (activeKind == "whitelist") wlDraft = next else blDraft = next
                                    }
                                )
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppIconImage(drawable: Drawable?, modifier: Modifier = Modifier) {
    val bmp = remember(drawable) {
        if (drawable == null) null
        else {
            try {
                val w = 96
                val h = 96
                val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                drawable.setBounds(0, 0, w, h)
                drawable.draw(c)
                b.asImageBitmap()
            } catch (_: Throwable) {
                null
            }
        }
    }
    if (bmp != null) {
        Image(bitmap = bmp, contentDescription = null, modifier = modifier)
    } else {
        Icon(Icons.Rounded.Android, null, modifier = modifier, tint = MaterialTheme.colorScheme.primary)
    }
}

val shortcutNames = linkedMapOf("speed" to "一键测速", "add" to "新增规则", "apps" to "应用名单",
    "wifi" to "免代理 Wi-Fi", "logs" to "运行日志", "profiles" to "配置管理")

@Composable
private fun ShortcutSettings(style: Appearance, vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    ActionSettingRow("首页快捷操作", style.shortcuts.mapNotNull { shortcutNames[it] }.joinToString(" · ")
        .ifEmpty { "已隐藏" }, "编辑 ›") { open = true }
    if (!open) return
    var names by remember { mutableStateOf(style.shortcuts) }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("按点选顺序排列") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                shortcutNames.forEach { (key, name) ->
                    val index = names.indexOf(key)
                    SwitchSettingRow(if (index < 0) name else "${index + 1}   $name", "", index >= 0) {
                        names = if (it) names + key else names - key
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { vm.appearance(style.copy(shortcuts = names)); open = false }) { Text("保存") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } }
    )
}
