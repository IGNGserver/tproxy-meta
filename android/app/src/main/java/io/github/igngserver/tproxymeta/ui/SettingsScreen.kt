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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.igngserver.tproxymeta.R
import io.github.igngserver.tproxymeta.core.InstalledAppInfo
import io.github.igngserver.tproxymeta.tile.TProxyTileService

@Composable
fun SettingsScreen(
    state: UiState,
    vm: MainViewModel,
    openAppPickerImmediately: Boolean,
    onAppPickerClosed: () -> Unit,
    openWifiBypassImmediately: Boolean,
    onWifiBypassClosed: () -> Unit
) {
    var showAppPicker by remember { mutableStateOf(false) }
    var showWifiBypassDialog by remember { mutableStateOf(false) }
    var showTestUrlDialog by remember { mutableStateOf(false) }
    var showLogsDialog by remember { mutableStateOf(false) }

    LaunchedEffect(openAppPickerImmediately) {
        if (openAppPickerImmediately) {
            vm.loadInstalledAppsIfNeeded()
            showAppPicker = true
        }
    }

    LaunchedEffect(openWifiBypassImmediately) {
        if (openWifiBypassImmediately) {
            vm.loadSavedWifi()
            showWifiBypassDialog = true
        }
    }

    val status = state.status
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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

        SectionTitle("分应用代理")
        AppCard {
            ActionSettingRow(
                title = "编辑白名单 / 黑名单应用",
                subtitle = "白名单 ${state.whitelist.size} 个 · 黑名单 ${state.blacklist.size} 个（实时生效）",
                trailingText = "管理 ›",
                onClick = {
                    vm.loadInstalledAppsIfNeeded()
                    showAppPicker = true
                }
            )
        }

        SectionTitle("网络与检测")
        AppCard {
            ActionSettingRow(
                title = "不启用服务的 Wi-Fi 列表",
                subtitle = if (state.wifiBypassList.isEmpty()) {
                    "未添加免代理 Wi-Fi，可按 SSID 自动休眠"
                } else {
                    state.wifiBypassList.joinToString("、")
                },
                trailingText = "${state.wifiBypassList.size} 个 ›",
                onClick = {
                    vm.loadSavedWifi()
                    showWifiBypassDialog = true
                }
            )
            CardDivider()
            ActionSettingRow(
                title = "节点延迟测速地址",
                subtitle = state.testUrl,
                trailingText = "修改",
                onClick = { showTestUrlDialog = true }
            )
        }

        SectionTitle("内核与诊断")
        AppCard {
            ActionSettingRow(
                title = "查看守护进程与内核日志",
                subtitle = "实时排障、查看 TPROXY 规则与 Mihomo 输出",
                trailingText = "查看 ›",
                onClick = {
                    vm.loadLogs()
                    showLogsDialog = true
                }
            )
            CardDivider()
            ActionSettingRow(
                title = "重载 Mihomo 与 iptables 规则",
                subtitle = "无需重启手机即可强制重新加载当前配置与路由",
                trailingText = "重载",
                onClick = { vm.reloadCore() }
            )
            CardDivider()
            ActionSettingRow(
                title = "底层架构信息",
                subtitle = "Root 模块 tproxy_meta · Mihomo TPROXY (:${status.tproxyPort}) · 不占 VPN 槽位 · 退出本软件持续生效",
                trailingText = "v2.0.0",
                onClick = { vm.refreshAll() }
            )
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showWifiBypassDialog) {
        WifiBypassDialog(
            state = state,
            onDismiss = {
                showWifiBypassDialog = false
                onWifiBypassClosed()
            },
            onSave = { selected ->
                showWifiBypassDialog = false
                onWifiBypassClosed()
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

    if (showLogsDialog) {
        Dialog(
            onDismissRequest = { showLogsDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("运行日志") },
                        navigationIcon = {
                            IconButton(onClick = { showLogsDialog = false }) {
                                Icon(Icons.Rounded.Close, "关闭")
                            }
                        },
                        actions = {
                            IconButton(onClick = { vm.loadLogs() }) {
                                Icon(Icons.Rounded.Refresh, "刷新")
                            }
                        }
                    )
                }
            ) { inner ->
                Text(
                    text = state.logs.ifBlank { "暂无日志" },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    ),
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inner)
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp)
                )
            }
        }
    }

    if (showAppPicker) {
        AppPickerDialog(
            state = state,
            onDismiss = {
                showAppPicker = false
                onAppPickerClosed()
            },
            onSave = { kind, selected ->
                showAppPicker = false
                onAppPickerClosed()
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
private fun AppIconImage(drawable: Drawable?, modifier: Modifier = Modifier) {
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
