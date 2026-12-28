@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun NativePickerDialog(state: UiState, vm: MainViewModel) {
    val session = vm.native
    val editor by session.state.collectAsStateWithLifecycle()
    val data = editor ?: return
    val draft = data.draft
    val offline = !state.rootGranted || state.backendError != null
    val busy = state.loading || state.busy || data.saving || data.finding
    var discard by rememberSaveable { mutableStateOf(false) }
    fun dismiss() {
        if (data.saving) return
        if (draft?.dirty == true) discard = true else session.close()
    }

    Dialog(onDismissRequest = ::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text("原生直通名单") },
                    navigationIcon = {
                        IconButton(onClick = ::dismiss, enabled = !data.saving) { Icon(Icons.Rounded.Close, "关闭") }
                    },
                    actions = {
                        TextButton(onClick = vm::saveNativeList,
                            enabled = draft?.dirty == true && !busy && !offline && !data.missingAdditions) {
                            Text(if (data.saveFailed) "重试保存" else "保存 (${draft?.selected?.size ?: 0})")
                        }
                    }
                )
            }
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).imePadding().padding(horizontal = pagePadding),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (data.loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (draft == null) {
                    if (!data.loading) EmptyPanel("无法读取原生直通名单",
                        "请检查 Root 授权和模块版本，旧模块可能不支持原生直通。", "重试", session::open)
                    return@Column
                }
                if (offline && !state.loading) {
                    EmptyPanel("模块未连接", "已保留当前选择，重新连接后可保存。", "重新连接", vm::refreshAll)
                }
                AnimatedVisibility(data.saveFailed) {
                    Text("保存失败，当前选择已保留。请检查 Root 权限和模块状态后重试。",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
                if (data.missingAdditions) {
                    Text("新选的用户或分身已查不到 UID，请重新查询或取消该项。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 12.dp)) {
                    item("intro") {
                        Caption("选中的应用不经过核心，原生直通优先于黑白名单。微信和推送服务需手动选择，分身可单独设置。")
                    }
                    item("search") { PackageQuery(data.finding || data.saving, session::search) }
                    data.notice?.let { item("notice") { Caption(it) } }
                    item("summary") {
                        Text("名单与候选 · 已选 ${draft.selected.size} 项", style = MaterialTheme.typography.titleMedium)
                    }
                    items(data.groups, key = { "app:${it.key}" }) { (pkg, entries) ->
                        if (!data.finding && !data.saving && entries.any { it !in data.candidates }) {
                            LaunchedEffect(pkg) { session.resolveSaved(pkg) }
                        }
                        NativeAppCard(pkg, entries, data, draft, session::toggle)
                    }
                }
            }
        }
    }
    if (discard) {
        AlertDialog(
            onDismissRequest = { discard = false },
            title = { Text("放弃名单修改？") },
            text = { Text("本次勾选和移除尚未保存。") },
            confirmButton = { TextButton(onClick = session::close) { Text("放弃修改") } },
            dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } }
        )
    }
}

@Composable
private fun PackageQuery(busy: Boolean, search: (String) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val name = input.trim()
    val valid = validPackageName(name)
    val focus = LocalFocusManager.current
    fun submit() {
        if (busy || !valid) return
        focus.clearFocus()
        search(name)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f),
            label = { Text("按完整包名添加") }, placeholder = { Text("com.example.app") },
            singleLine = true, enabled = !busy, isError = name.isNotEmpty() && !valid,
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            trailingIcon = if (input.isEmpty()) null else ({
                IconButton(onClick = { input = "" }, enabled = !busy) { Icon(Icons.Rounded.Close, "清除包名") }
            })
        )
        FilledTonalButton(onClick = ::submit, enabled = valid && !busy) { Text("查询") }
    }
    if (name.isNotEmpty() && !valid) {
        Text("请输入合法包名，无需附加 @用户编号。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun NativeAppCard(
    pkg: String, entries: List<String>, data: NativeState, draft: NativeDraft, toggle: (String) -> Unit
) {
    val pm = LocalContext.current.packageManager
    val app by produceState<Pair<String, Drawable?>?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            // A package installed only in a work profile may be invisible to this user's PackageManager.
            runCatching {
                val info = pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
                info.loadLabel(pm).toString() to runCatching { info.loadIcon(pm) }.getOrNull()
            }.getOrNull()
        }
    }
    AppCard {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppIconImage(app?.second, Modifier.size(36.dp))
            Column(Modifier.weight(1f)) {
                Text(app?.first ?: "应用名未知", style = MaterialTheme.typography.bodyLarge)
                Caption(pkg)
            }
            if (pkg == data.searched) ChipStatus("查询结果")
        }
        entries.forEach { entry ->
            val identity = data.candidates[entry]
            val peers = identity?.packages.orEmpty() - pkg
            val checked = entry in draft.selected
            val user = identity?.userId?.toString() ?: entry.substringAfter('@', "0")
            CardDivider()
            Row(Modifier.fillMaxWidth()
                .toggleable(checked, enabled = !data.saving, role = Role.Checkbox) { toggle(entry) }
                .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("用户 $user · UID ${identity?.uid ?: "未知"}", style = MaterialTheme.typography.labelLarge)
                    if (peers.isNotEmpty()) {
                        Text("共享 UID，加入后以下应用也会一起原生直通。", color = AppColors.SleepAmber,
                            style = MaterialTheme.typography.bodySmall)
                        Caption(peers.sorted().joinToString("、"))
                    }
                    if (checked != (entry in draft.original)) {
                        Caption(if (checked) "待加入" else "待移除")
                    }
                }
                Checkbox(checked, onCheckedChange = null, enabled = !data.saving)
            }
        }
    }
}
