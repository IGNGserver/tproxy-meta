@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.igngserver.tproxymeta.core.ProfileMeta

internal data class EditorRequest(val id: Int? = null, val target: String = "", val policy: String = "") : java.io.Serializable

@Composable
internal fun PolicyPicker(
    state: UiState, document: RuleDocument, selected: String,
    onDismiss: () -> Unit, onSelect: (String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val groups = (document.groups + state.proxyGroups.map { it.name }).distinct().filter { it != "GLOBAL" || it in document.groups }
    val nodes = document.nodes + state.nodesMap.values.filterNot { it.isGroup }.map { it.name }
    val basic = listOf("DIRECT", "REJECT")
    val names = (basic + groups + nodes).distinct().filter { name ->
        name.contains(query.trim(), true) || policyLabel(name).contains(query.trim(), true)
    }.sortedBy {
        when {
            it in basic -> 0
            it in state.favorites -> 1
            it in groups -> 2
            else -> 3
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).imePadding()) {
            Text("选择访问策略", style = MaterialTheme.typography.titleLarge)
            Caption("建议优先选择策略组，订阅更新后单个节点可能失效。")
            SearchField(query, "搜索策略组或节点") { query = it }
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(vertical = 12.dp)) {
                if (names.isEmpty()) item { Caption("没有匹配项，可通过原始规则指定其他策略。") }
                items(names, key = { it }) { name ->
                    val info = state.nodesMap[name]
                    Row(Modifier.fillMaxWidth().clickable { onSelect(name) }.heightIn(min = 60.dp).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(policyLabel(name), style = MaterialTheme.typography.bodyLarge)
                            Caption(when (name) {
                                in basic -> name
                                in groups -> "策略组 · ${info?.now ?: "未查询到当前节点"}"
                                else -> "节点 · ${info?.type ?: "来自配置"}"
                            })
                        }
                        if (name in state.favorites) Icon(Icons.Rounded.Star, "已收藏", Modifier.size(18.dp))
                        if (info?.delay != null) Text(delayLabel(info.delay), color = delayColor(info.delay))
                        if (selected == name) Icon(Icons.Rounded.Check, "当前策略")
                    }
                }
            }
        }
    }
}

@Composable
internal fun RuleEditor(
    request: EditorRequest, draft: RuleDraft, profile: ProfileMeta, state: UiState,
    onDismiss: () -> Unit, onChange: (RuleDraft, Boolean) -> Unit
) {
    val index = draft.rows.indexOfFirst { it.id == request.id }
    val row = draft.rows.getOrNull(index)
    val existing = row != null
    val doc = draft.document
    val initial = remember {
        val chosen = request.policy.ifBlank {
            state.selectedGroupName.takeIf { it in doc.groups } ?: doc.groups.firstOrNull().orEmpty()
        }
        row?.fields ?: if (request.target.startsWith("SRC-IP-CIDR,")) {
            detectTarget(request.target.substringAfter(','), chosen).copy(type = "SRC-IP-CIDR")
        } else detectTarget(request.target, chosen)
    }
    var kind by rememberSaveable { mutableStateOf(initial.type) }
    var input by rememberSaveable { mutableStateOf(initial.value) }
    var policy by rememberSaveable { mutableStateOf(initial.policy) }
    var noResolve by rememberSaveable { mutableStateOf(initial.noResolve) }
    var rawMode by rememberSaveable { mutableStateOf(existing && row?.fields == null) }
    var raw by rememberSaveable { mutableStateOf(row?.raw.orEmpty()) }
    var position by rememberSaveable { mutableStateOf((if (existing) index + 1 else 1).toString()) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val max = draft.rows.size + if (existing) 0 else 1
    val detected = remember(input, policy) { detectTarget(input, policy) }
    val parsed = if (kind in listOf("DOMAIN", "DOMAIN-SUFFIX") && detected.type.startsWith("IP-CIDR")) {
        detected
    } else RuleFields(kind, input.trim(), policy, noResolve)
    val visual = remember(raw, rawMode, parsed) { if (rawMode) RuleFields.parse(raw) else parsed }
    val lines = remember(raw, rawMode, parsed) {
        if (rawMode) raw.lines().filterNot { it.isBlank() } else listOf(parsed.raw())
    }
    val bad = remember(lines) {
        lines.indexOfFirst { ',' !in it || it.any(Char::isISOControl) || it.substringAfterLast(',').isBlank() }
    }
    val number = position.toIntOrNull()
    val error = when {
        !rawMode && parsed.error() != null -> parsed.error()
        lines.isEmpty() -> "请粘贴规则，每行一条"
        bad >= 0 -> "第 ${bad + 1} 条缺少策略、分隔符或含控制字符"
        number == null || number !in 1..max -> "插入位置应在 1 至 $max 之间"
        else -> null
    }
    val before = remember(number, draft.rows) {
        draft.rows.filterNot { it.id == row?.id }.take(((number ?: 1) - 1).coerceIn(0, max))
    }
    val conflict = if (visual != null) shadowedBy(visual, before) else -1
    val canApply = !draft.dirty && lines.size == 1
    val isChanged = if (existing) lines != listOf(row?.raw) || number != index + 1
        else if (rawMode) raw.isNotBlank() else parsed != initial || number != 1
    var discard by remember { mutableStateOf(false) }
    val confirmDiscard by rememberUpdatedState(isChanged)
    val allowTransition: (SheetValue) -> Boolean = remember {
        { next ->
            if (next == SheetValue.Hidden && confirmDiscard) {
                discard = true
                false
            } else true
        }
    }
    fun close() {
        if (isChanged) discard = true else onDismiss()
    }
    fun update(fields: RuleFields) {
        kind = fields.type
        input = fields.value
        policy = fields.policy
        noResolve = fields.noResolve
    }
    ModalBottomSheet(
        onDismissRequest = ::close,
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true, confirmValueChange = allowTransition
        ),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (existing) "编辑规则" else "新增规则", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, "关闭") }
            }
            SegmentedChoiceBar(listOf("visual" to "可视化", "raw" to "原始规则"),
                if (rawMode) "raw" else "visual") {
                if (it == "raw") {
                    raw = if (input.isBlank() && !existing && kind != "MATCH") "" else parsed.raw()
                    rawMode = true
                } else if (visual != null) {
                    update(visual)
                    rawMode = false
                } else if (raw.isBlank() && !existing) rawMode = false
            }
            Column(Modifier.fillMaxWidth().animateContentSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (rawMode) {
                    OutlinedTextField(
                        value = raw, onValueChange = { raw = it }, label = { Text("规则原文 · 每行一条") },
                        modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 9,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                    )
                    if (visual == null && raw.isNotBlank()) {
                        Caption("高级语法或多条规则仅支持原文编辑。保留所有参数，应用时由内核校验。")
                        if (!existing || row?.fields != null) TextButton(onClick = { rawMode = false }) { Text("返回上次表单") }
                    }
                } else {
                    ChoiceMenu(ruleTypes.getValue(kind), ruleTypes.keys.toList(), { "${ruleTypes[it]} · $it" }) {
                        kind = it
                        noResolve = false
                    }
                    if (kind != "MATCH") {
                        OutlinedTextField(value = input, onValueChange = { text ->
                            when {
                                text.contains(',') && text.substringBefore(',').matches(Regex("[A-Z0-9-]+")) -> {
                                    raw = text
                                    rawMode = true
                                }
                                kind in listOf("DOMAIN", "DOMAIN-SUFFIX") && ("://" in text || text.startsWith("*.") ||
                                    '/' in text || (text.length - input.length > 1 && (':' in text || text.firstOrNull()?.isDigit() == true))) -> {
                                    val detected = detectTarget(text, policy)
                                    update(if (kind == "DOMAIN" && detected.type == "DOMAIN-SUFFIX" && !text.startsWith("*.")) {
                                        detected.copy(type = "DOMAIN")
                                    } else detected)
                                }
                                else -> input = text
                            }
                        }, label = { Text(when (kind) {
                            "DOMAIN", "DOMAIN-SUFFIX" -> "域名或网址"
                            "RULE-SET" -> "规则集名称"
                            "SRC-IP-CIDR", "IP-CIDR", "IP-CIDR6" -> "IP / 前缀长度"
                            "NETWORK" -> "TCP 或 UDP"
                            else -> ruleTypes.getValue(kind)
                        }) }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    }
                    if (kind == "DOMAIN" || kind == "DOMAIN-SUFFIX") {
                        if (parsed.type.startsWith("IP-CIDR")) {
                            TextButton(onClick = { update(parsed) }) { Text("识别为 ${parsed.title} · 编辑网段") }
                        } else SwitchSettingRow("包含所有子域名", "网址只匹配域名，不含路径和端口", kind == "DOMAIN-SUFFIX") {
                            kind = if (it) "DOMAIN-SUFFIX" else "DOMAIN"
                        }
                    }
                    if (kind == "SRC-IP-CIDR") Caption("仅匹配到达内核的来源 IP，地址变化后可能失效。")
                    if (kind == "RULE-SET" && doc.providers.isNotEmpty()) {
                        ChoiceMenu("从配置选择", doc.providers, { it }) { input = it }
                    }
                    SegmentedChoiceBar(listOf("proxy" to "使用代理", "DIRECT" to "直连", "REJECT" to "拦截"),
                        if (policy in listOf("DIRECT", "REJECT")) policy else "proxy") {
                        if (it == "proxy") picker = true else policy = it
                    }
                    if (policy !in listOf("DIRECT", "REJECT")) {
                        AppCard {
                            ActionSettingRow(policy.ifEmpty { "选择访问策略" }, state.nodesMap[policy]?.now ?: "策略组或节点",
                                "选择 ›") { picker = true }
                        }
                    }
                }
            }
            TextButton(onClick = { more = !more }) {
                Text(if (more) "收起更多选项" else "更多选项 · 第 $position 条")
            }
            AnimatedVisibility(more) {
                Column {
                    OutlinedTextField(position, { position = it.filter(Char::isDigit).take(7) },
                        label = { Text("插入位置 · 1 至 $max") }, singleLine = true)
                    if (!rawMode && parsed.supportsNoResolve) {
                        SwitchSettingRow("不触发 DNS 解析", "no-resolve", noResolve) { noResolve = it }
                    }
                }
            }
            if (error == null) {
                SelectionContainer {
                    Column {
                        if (visual != null) Text("${visual.title} ${visual.value} → ${policyLabel(visual.policy)}")
                        Caption(lines.take(3).joinToString("\n") + if (lines.size > 3) "\n共 ${lines.size} 条" else "")
                    }
                }
            } else Text(error, color = MaterialTheme.colorScheme.error)
            AnimatedVisibility(conflict >= 0) {
                TextButton(onClick = { position = (conflict + 1).toString() }) {
                    Text("可能被第 ${conflict + 1} 条遮蔽 · 移到它之前")
                }
            }
            if (visual?.type == "RULE-SET" && visual.value !in doc.providers) {
                Text("当前配置未声明此规则集，请核对名称", color = AppColors.SleepAmber)
            }
            if (profile.sourceType == "url") Caption("订阅更新会覆盖本地规则，请另行保留重要修改。")
            Button(onClick = {
                onChange(draft.edit(row?.id, lines, position.toInt() - 1), canApply)
            }, enabled = error == null && !state.busy && !state.loading && state.backendError == null &&
                !(existing && lines == listOf(row?.raw) && number == index + 1),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text(if (canApply) "校验并应用" else "加入草稿 · ${lines.size} 条")
            }
            Toolbar {
                TextButton(onClick = { clipboard.setText(AnnotatedString(lines.joinToString("\n"))) }) { Text("复制原文") }
                if (existing) TextButton(onClick = { delete = true }) { Text("删除规则", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (picker) PolicyPicker(state, doc, policy, { picker = false }) {
        policy = it
        picker = false
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false }, title = { Text("放弃本次输入？") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("放弃") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("继续编辑") } }
    )
    if (delete) AlertDialog(
        onDismissRequest = { delete = false }, title = { Text("从草稿中删除这条规则？") },
        text = { Text(row?.raw.orEmpty()) },
        confirmButton = { TextButton(onClick = {
            onChange(draft.replace(draft.rows.filterNot { it.id == row?.id }), false)
        }) { Text("删除") } },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("取消") } }
    )
}
