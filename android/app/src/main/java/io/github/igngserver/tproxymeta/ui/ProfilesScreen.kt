@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.igngserver.tproxymeta.core.ProfileMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

@Composable
fun ProfilesScreen(
    state: UiState,
    vm: MainViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showAddUrlDialog by remember { mutableStateOf(false) }
    var editingProfile by remember { mutableStateOf<ProfileMeta?>(null) }
    var editingYamlText by remember { mutableStateOf("") }
    var original by remember { mutableStateOf("") }
    var editorError by remember { mutableStateOf<String?>(null) }
    var loadingEditor by remember { mutableStateOf(false) }
    var pendingUpdate by remember { mutableStateOf<ProfileMeta?>(null) }
    var pendingDelete by remember { mutableStateOf<ProfileMeta?>(null) }

    val profilesList = rememberLazyListState()
    ScrollToTop { profilesList.animateScrollToItem(0) }
    val disabled = state.busy || state.loading || !state.rootGranted || state.backendError != null

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) scope.launch {
            try {
                val (fileName, content) = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }?.removeSuffix(".yaml")?.removeSuffix(".yml") ?: "本地配置"
                    val yaml = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    name to yaml
                }
                if (!content.isNullOrBlank()) {
                    // The document picker also resumes the activity and refreshes the daemon status.
                    vm.state.first { !it.loading && !it.busy }
                    vm.importLocalYaml(fileName, content)
                } else vm.showMessage("所选文件内容为空")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                vm.showMessage("读取文件失败 · ${e.message}")
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Quick Import Actions Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { showAddUrlDialog = true },
                enabled = !disabled,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                Icon(Icons.Rounded.Link, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("订阅链接")
            }
            FilledTonalButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                enabled = !disabled,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("本地导入")
            }
            FilledTonalIconButton(
                onClick = { vm.syncFromClashMeta() },
                enabled = !disabled,
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Rounded.Sync, contentDescription = "从 Clash Meta 同步")
            }
        }

        if (state.profiles.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("暂无配置文件，点击上方添加订阅或导入 YAML", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(
                state = profilesList,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(state.profiles, key = { it.id }) { profile ->
                    val isActive = profile.id == state.status.activeProfile
                    ProfileCard(
                        profile = profile,
                        active = isActive,
                        busy = disabled,
                        onSelect = {
                            if (!isActive) vm.switchProfile(profile.id)
                        },
                        onUpdate = { pendingUpdate = profile },
                        onEdit = {
                            editorError = null
                            editingProfile = profile
                            loadingEditor = true
                            editingYamlText = ""
                            scope.launch {
                                val res = vm.loadProfileRaw(profile.id)
                                if (editingProfile?.id != profile.id) return@launch
                                loadingEditor = false
                                res.onSuccess { original = it; editingYamlText = it }
                                    .onFailure {
                                        editingProfile = null
                                        vm.showMessage(it.message ?: "读取失败")
                                    }
                            }
                        },
                        onDelete = { pendingDelete = profile }
                    )
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    // Add Subscription Dialog
    if (showAddUrlDialog) {
        var name by remember { mutableStateOf("") }
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddUrlDialog = false },
            title = { Text("添加订阅链接") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("配置名称（可留空自动识别）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        label = { Text("Clash / Mihomo 订阅 URL") },
                        placeholder = { Text("https://...") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (url.isNotBlank()) {
                            showAddUrlDialog = false
                            vm.importSubscription(name, url)
                        }
                    },
                    enabled = url.isNotBlank()
                ) {
                    Text("下载并导入")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddUrlDialog = false }) { Text("取消") }
            }
        )
    }

    pendingUpdate?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingUpdate = null },
            title = { Text("更新「${profile.name}」？") },
            text = { Text("订阅内容将替换这份配置，包括已保存的本地规则。") },
            confirmButton = {
                Button(onClick = {
                    pendingUpdate = null
                    vm.updateSubscription(profile)
                }, enabled = !disabled) { Text("更新") }
            },
            dismissButton = { TextButton(onClick = { pendingUpdate = null }) { Text("取消") } }
        )
    }

    // Delete Confirmation Dialog
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除配置") },
            text = { Text("确认删除「${target.name}」吗？") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.ErrorRed),
                    onClick = {
                        pendingDelete = null
                        vm.deleteProfile(target)
                    }
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    // Full-screen YAML Editor Dialog
    editingProfile?.let { target ->
        Dialog(
            onDismissRequest = { if (!state.busy) editingProfile = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                "编辑 ${target.name}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            IconButton(enabled = !state.busy, onClick = { editingProfile = null }) {
                                Icon(Icons.Rounded.Close, "关闭")
                            }
                        },
                        actions = {
                            TextButton(
                                enabled = !loadingEditor && !disabled,
                                onClick = {
                                    editorError = null
                                    vm.saveEditedProfile(target, original, editingYamlText) { error ->
                                        if (error == null) editingProfile = null else editorError = error
                                    }
                                }
                            ) {
                                Text("校验并保存", fontWeight = FontWeight.Bold)
                            }
                        }
                    )
                }
            ) { inner ->
                if (loadingEditor) {
                    Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    OutlinedTextField(
                        value = editingYamlText,
                        readOnly = state.busy,
                        isError = editorError != null,
                        supportingText = { editorError?.let { Text(it) } },
                        onValueChange = { editingYamlText = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(inner)
                            .padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileCard(
    profile: ProfileMeta,
    active: Boolean,
    busy: Boolean,
    onSelect: () -> Unit,
    onUpdate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = if (active) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(enabled = !busy, onClick = onSelect)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (active) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (active) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "${
                                when (profile.sourceType) {
                                    "url" -> "订阅链接"
                                    "builtin" -> "内置预设"
                                    else -> "本地文件"
                                }
                            } · 更新于 ${formatTime(profile.updatedAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (active) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            "使用中",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (profile.total > 0L) {
                val used = profile.upload + profile.download
                val ratio = (used.toFloat() / profile.total.toFloat()).coerceIn(0f, 1f)
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { ratio },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "已用 ${formatBytes(used)} / ${formatBytes(profile.total)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "到期 ${formatDate(profile.expire)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(6.dp))

            Toolbar {
                if (profile.sourceType == "url" && profile.url.isNotBlank()) {
                    TextButton(onClick = onUpdate, enabled = !busy) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("更新")
                    }
                }
                TextButton(onClick = onEdit, enabled = !busy) {
                    Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("编辑")
                }
                TextButton(
                    onClick = onDelete,
                    enabled = !busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = AppColors.ErrorRed)
                ) {
                    Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("删除")
                }
            }
        }
    }
}
