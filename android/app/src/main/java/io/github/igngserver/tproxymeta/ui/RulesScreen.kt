@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package io.github.igngserver.tproxymeta.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.isActive
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.igngserver.tproxymeta.core.ProfileMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RulesScreen(
    state: UiState, vm: MainViewModel, seed: String?, seedPolicy: String,
    onConsumed: () -> Unit, onProfiles: () -> Unit
) {
    val session = vm.rules
    val current by session.state.collectAsStateWithLifecycle()
    val draft = current.draft
    val profile = state.profiles.find { it.id == state.status.activeProfile }
    val id = profile?.id
    LaunchedEffect(id, state.backendError) {
        if (id != null && state.backendError == null) session.load(id)
    }
    when {
        state.backendError != null && draft == null -> Box(Modifier.padding(pagePadding)) {
            EmptyPanel("无法读取配置", state.backendError, "重新连接", vm::refreshAll)
        }
        profile == null && !state.loading -> Box(Modifier.padding(pagePadding)) {
            EmptyPanel("还没有选中配置", "请先导入并选中一份订阅或本地配置。", "管理配置", onProfiles)
        }
        current.loading && draft == null || profile == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
        draft == null -> Column(Modifier.padding(pagePadding)) {
            EmptyPanel("无法打开规则", current.error ?: "请检查当前配置", "重试") { session.load(profile.id) }
            TextButton(onClick = onProfiles) { Text("编辑配置原文") }
        }
        draft.profileId != profile.id -> Box(Modifier.padding(pagePadding)) {
            EmptyPanel("配置已切换", "其他配置仍有草稿，请切回原配置后处理。", "选择配置", onProfiles)
        }
        else -> key(profile.id) {
            RuleList(state, vm, profile, current, draft, seed, seedPolicy, onConsumed)
        }
    }
}

@Composable
private fun RuleList(
    state: UiState, vm: MainViewModel, profile: ProfileMeta, current: RuleState,
    draft: RuleDraft, seed: String?, seedPolicy: String, onConsumed: () -> Unit
) {
    val session = vm.rules
    val rows = draft.rows
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val haptic = LocalHapticFeedback.current
    val wide = LocalWide.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("全部") }
    var manage by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    var editing by rememberSaveable { mutableStateOf<EditorRequest?>(null) }
    var right by remember { mutableStateOf<Int?>(null) }
    var dialog by remember { mutableStateOf("") }
    var ordering by remember { mutableStateOf(false) }
    val filtered = filter != "全部" || query.isNotBlank()
    val canChange = !current.loading && !current.saving && !state.busy && !state.loading && state.backendError == null
    val unresolved = remember(rows, draft.document, state.nodesMap.keys) {
        val known = (listOf("DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE") +
            draft.document.groups + draft.document.nodes + state.nodesMap.keys).toSet()
        rows.filter { row ->
            val value = row.fields
            value != null && (value.policy !in known || value.type == "RULE-SET" && value.value !in draft.document.providers)
        }.mapTo(hashSetOf()) { it.id }
    }
    val display = remember(rows, query, filter, unresolved) {
        rows.withIndex().filter { (_, row) ->
            val field = row.fields
            val matches = when (filter) {
                "代理" -> field != null && field.policy !in listOf("DIRECT", "REJECT")
                "拦截" -> field?.policy == "REJECT"
                "直连" -> field?.policy == "DIRECT"
                "来源" -> field?.type == "SRC-IP-CIDR"
                "规则集" -> field?.type == "RULE-SET"
                "高级" -> field == null
                "待核实" -> row.id in unresolved
                else -> true
            }
            matches && (row.raw.contains(query.trim(), true) || field?.title?.contains(query.trim()) == true ||
                field?.policy?.let { policyLabel(it).contains(query.trim()) } == true)
        }
    }
    val mode = when (state.status.proxyMode) {
        "rule" -> "规则模式"
        "global" -> "全局代理 · 分流未启用"
        else -> "全局直连 · 分流未启用"
    }
    fun finishSelection() {
        selected = emptySet()
        manage = false
        ordering = false
    }
    fun change(updated: RuleDraft, apply: Boolean = false) {
        if (!canChange) return
        session.edit(updated)
        editing = null
        dialog = ""
        finishSelection()
        if (apply && updated.dirty) vm.applyRules(profile)
    }
    fun select(id: Int) {
        manage = true
        selected = if (id in selected) selected - id else selected + id
    }
    fun open(row: RuleRow) {
        if (wide) right = row.id else editing = EditorRequest(row.id)
    }

    ScrollToTop { list.animateScrollToItem(0) }
    LaunchedEffect(draft.document) {
        right = null
        finishSelection()
    }
    LaunchedEffect(seed, canChange) {
        if (seed != null && canChange) {
            editing = EditorRequest(target = seed, policy = seedPolicy)
            onConsumed()
        }
    }
    LaunchedEffect(current.receipt) {
        if (current.receipt != null) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            vm.showMessage(current.receipt)
        }
    }
    BackHandler(manage || ordering) { finishSelection() }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            if (current.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (draft.dirty || current.error != null) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                        if (current.saving) {
                            Text("正在校验并应用…")
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            current.error?.let { error ->
                                TextButton(onClick = { dialog = "error" }) {
                                    Text(error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Toolbar {
                                Button(enabled = canChange, onClick = { dialog = "review" }) { Text("查看并应用") }
                                TextButton(enabled = canChange && draft.previous != null,
                                    onClick = { change(draft.undo()) }) { Text("撤销") }
                                TextButton(onClick = { dialog = "discard" }) { Text("重新读取") }
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(manage || ordering) {
                Toolbar {
                    IconButton(onClick = { finishSelection() }) { Icon(Icons.Rounded.Close, "退出管理") }
                    if (ordering) {
                        Text("长按把手排序 · 上方优先", style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { finishSelection() }) { Text("完成") }
                    } else {
                        Text("已选 ${selected.size}")
                        TextButton(onClick = { selected = display.mapTo(hashSetOf()) { it.value.id } }) { Text("全选") }
                        TextButton(enabled = selected.isNotEmpty(), onClick = { dialog = "batch" }) { Text("批量操作") }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                val dragList = ordering && !filtered && canChange
                var dragging by remember(rows, dragList) { mutableStateOf<Int?>(null) }
                var center by remember { mutableFloatStateOf(0f) }
                var destination by remember { mutableIntStateOf(-1) }
                val ordered = remember(display, dragging, destination) {
                    val id = dragging
                    if (id == null) display else draft.move(setOf(id), destination).rows.withIndex().toList()
                }
                val edge = with(LocalDensity.current) { 56.dp.toPx() }
                fun updateDestination() {
                    val layout = list.layoutInfo
                    val target = layout.visibleItemsInfo.minByOrNull {
                        kotlin.math.abs(it.offset + it.size / 2f - center)
                    } ?: return
                    if (target.index in rows.indices) destination = target.index
                }
                LaunchedEffect(dragging, dragList) {
                    if (dragging == null || !dragList) return@LaunchedEffect
                    while (isActive) {
                        withFrameNanos { }
                        val layout = list.layoutInfo
                        val step = when {
                            center < layout.viewportStartOffset + edge -> -edge / 8
                            center > layout.viewportEndOffset - edge -> edge / 8
                            else -> 0f
                        }
                        if (step != 0f && list.scrollBy(step) != 0f) updateDestination()
                    }
                }
                val reorder = if (!dragList) Modifier else Modifier.pointerInput(rows, dragList) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { point ->
                            val layout = list.layoutInfo
                            val y = point.y + layout.viewportStartOffset
                            val item = layout.visibleItemsInfo.find { y >= it.offset && y < it.offset + it.size }
                            if (item != null && item.key is Int) {
                                center = item.offset + item.size / 2f
                                destination = item.index
                                dragging = item.key as Int
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDragCancel = { dragging = null },
                        onDragEnd = {
                            val id = dragging
                            dragging = null
                            if (id != null) session.edit(draft.move(setOf(id), destination))
                        }
                    ) { event, amount ->
                        if (dragging != null) {
                            event.consume()
                            center += amount.y
                            updateDestination()
                        }
                    }
                }
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().then(reorder),
                    contentPadding = PaddingValues(start = pagePadding, end = pagePadding, top = 8.dp, bottom = 92.dp)
                ) {
                    if (!ordering) item(key = "tools") {
                        AppCard {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                                Caption("$mode · ${rows.size} 条规则 · ${draft.document.providers.size} 个规则集")
                                if (!state.status.mihomoRunning) Caption("内核未运行 · 编辑仅保存到配置")
                                if (state.backendError != null) Caption("控制端离线 · 暂时无法应用")
                                if (draft.dirty) Caption("正在查看本地草稿")
                                if (unresolved.isNotEmpty()) TextButton(onClick = {
                                    filter = "待核实"
                                    selected = emptySet()
                                    query = ""
                                }) { Text("查看 ${unresolved.size} 条待核实引用", color = AppColors.SleepAmber) }
                                Toolbar {
                                    if (!wide) FilledTonalButton(onClick = { dialog = "test" }) {
                                        Icon(Icons.Rounded.Science, null)
                                        Text("匹配测试")
                                    }
                                    TextButton(onClick = { dialog = "order" }) { Text("执行顺序 ›") }
                                }
                            }
                        }
                        SearchField(query, "域名、IP、规则类型或策略") { query = it; selected = emptySet() }
                        Toolbar {
                            listOf("全部", "代理", "直连", "拦截", "来源", "规则集", "高级", "待核实").forEach { option ->
                                FilterChip(selected = filter == option, onClick = { filter = option; selected = emptySet() },
                                    label = { Text(option) })
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("配置顺序 · ${display.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                            TextButton(enabled = canChange && !filtered && !manage && rows.size > 1, onClick = {
                                ordering = true
                                scope.launch { list.scrollToItem(0) }
                            }) { Text("排序") }
                            TextButton(enabled = canChange, onClick = { if (manage) finishSelection() else manage = true }) {
                                Text(if (manage) "完成" else "管理")
                            }
                        }
                        if (filtered) Caption("清除搜索和筛选后可排序", Modifier.padding(bottom = 8.dp))
                        else Caption("自上而下匹配 · 局域网等系统直连保护由编译器补充", Modifier.padding(bottom = 8.dp))
                        if (display.isEmpty()) EmptyPanel(
                            if (filtered) "没有匹配的规则" else "从第一条网站规则开始",
                            if (filtered) "" else "例如为 example.org 及其子域名选择代理策略",
                            if (filtered) "清除筛选" else "新增规则"
                        ) {
                            if (filtered) { filter = "全部"; query = "" } else editing = EditorRequest()
                        }
                    }
                    itemsIndexed(ordered, key = { _, indexed -> indexed.value.id }) { visibleIndex, indexed ->
                        val row = indexed.value
                        val field = row.fields
                        val moving = dragging == row.id
                        val scale by animateFloatAsState(if (moving) 1.025f else 1f, spring(.86f, 500f), label = "lift")
                        val highlight = row.id in selected || row.id == right && wide || moving
                        val color by animateColorAsState(
                            if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                            label = "rule focus"
                        )
                        GroupItem(visibleIndex, display.size,
                            (if (moving) Modifier else Modifier.animateItem()).zIndex(if (moving) 1f else 0f).graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationY = if (moving) {
                                    val measured = list.layoutInfo.visibleItemsInfo.find { it.key == row.id }
                                    measured?.let { center - it.offset - it.size / 2f } ?: 0f
                                } else 0f
                                shadowElevation = if (moving) 8.dp.toPx() else 0f
                            }
                        ) {
                            Surface(color = color) {
                                Row(
                                    Modifier.fillMaxWidth().combinedClickable(
                                        enabled = canChange,
                                        onClick = {
                                            when {
                                                manage -> select(row.id)
                                                ordering -> { selected = setOf(row.id); dialog = "position" }
                                                else -> open(row)
                                            }
                                        },
                                        onLongClick = if (ordering) null else ({
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            select(row.id)
                                        }), onLongClickLabel = "多选"
                                    ).padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (manage) Checkbox(checked = row.id in selected, onCheckedChange = null)
                                    Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                                        Text(field?.value?.ifEmpty { "其余所有流量" } ?: row.raw,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Caption("#${indexed.index + 1} · ${field?.title ?: "高级规则 · 原文"}")
                                        if (row.id in unresolved) Text("引用待核实", style = MaterialTheme.typography.labelMedium, color = AppColors.SleepAmber)
                                    }
                                    if (dragList) {
                                        Icon(Icons.Rounded.DragHandle, "长按拖动，点按规则可指定位置",
                                            Modifier.size(48.dp).padding(12.dp))
                                    } else if (field != null) {
                                        Text(policyLabel(field.policy), Modifier.widthIn(max = 118.dp),
                                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!manage && !ordering && canChange) {
                    ExtendedFloatingActionButton(
                        onClick = { editing = EditorRequest() }, icon = { Icon(Icons.Rounded.Add, null) },
                        text = { Text("新增") },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
                        expanded = !list.isScrollInProgress
                    )
                }
            }
        }
        if (wide) {
            Column(Modifier.weight(.8f).verticalScroll(rememberScrollState()).padding(end = 20.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val detail = rows.find { it.id == right }
                AppCard {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("规则详情", style = MaterialTheme.typography.titleMedium)
                        if (detail == null) Caption("选择左侧规则查看匹配条件与原文")
                        else {
                            Caption(detail.fields?.title ?: "高级规则")
                            Text(detail.raw, fontFamily = FontFamily.Monospace)
                            Button(enabled = canChange, onClick = { editing = EditorRequest(detail.id) }) { Text("编辑规则") }
                        }
                    }
                }
                AppCard {
                    Column(Modifier.padding(18.dp)) {
                        Simulator(draft, onLocate = { index ->
                            query = ""
                            filter = "全部"
                            right = rows[index].id
                            scope.launch { list.animateScrollToItem(index + 1) }
                        })
                    }
                }
            }
        }
    }

    editing?.let { request ->
        RuleEditor(request, draft, profile, state, { editing = null }, ::change)
    }
    when (dialog) {
        "order" -> ModalBottomSheet(
            onDismissRequest = { dialog = "" },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("执行顺序预览", style = MaterialTheme.typography.titleLarge)
                Caption("根据当前草稿在本地编译。补充的直连规则由控制端保护，修改配置后才会重新生成。")
                WithRuleOrder(draft) { order ->
                    LazyColumn(contentPadding = PaddingValues(vertical = 12.dp)) {
                        itemsIndexed(order.rows, key = { index, _ -> index }) { index, row ->
                            GroupItem(index, order.rows.size) {
                                Column(Modifier.padding(14.dp)) {
                                    Caption("第 ${index + 1} 条 · " + if (index < order.protectedCount) "系统直连"
                                        else "配置 #${index + 1 - order.protectedCount}")
                                    Text(row.raw, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
        "test" -> ModalBottomSheet(onDismissRequest = { dialog = "" }) {
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp)) {
                Simulator(draft, onLocate = { index ->
                    dialog = ""
                    filter = "全部"
                    query = ""
                    scope.launch { list.animateScrollToItem(index + 1) }
                })
            }
        }
        "review" -> ModalBottomSheet(onDismissRequest = { dialog = "" }) {
            val changes = remember(draft) { draft.preview() }
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("应用至 ${profile.name}", style = MaterialTheme.typography.titleLarge)
                Caption("将校验 ${rows.size} 条规则，服务运行时会重载。")
                if (profile.sourceType == "url") Caption("更新订阅会覆盖本地修改。")
                if (draft.committed != null) Caption("上次已写入文件，将重新核对后应用。")
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(changes) { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
                }
                Button(onClick = {
                    dialog = ""
                    finishSelection()
                    vm.applyRules(profile)
                }, enabled = canChange, modifier = Modifier.fillMaxWidth()) { Text("确认校验并应用") }
                TextButton(onClick = { dialog = "" }) { Text("返回修改") }
            }
        }
        "error", "discard" -> AlertDialog(
            onDismissRequest = { dialog = "" },
            title = { Text(if (dialog == "error") "应用详情" else "放弃草稿并重新读取？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(if (dialog == "error") current.error.orEmpty() else "重新读取文件会丢弃未写入的修改，已写入的配置不会回滚。")
                    TextButton(onClick = { clipboard.setText(AnnotatedString(rows.joinToString("\n") { it.raw })) }) {
                        Text("复制草稿原文")
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                if (dialog == "discard") {
                    finishSelection()
                    session.load(profile.id, discard = true)
                }
                dialog = ""
            }) { Text(if (dialog == "error") "知道了" else "放弃并重读") } },
            dismissButton = { if (dialog == "discard") TextButton(onClick = { dialog = "" }) { Text("取消") } }
        )
        "batch" -> {
            val chosen = rows.filter { it.id in selected }
            ModalBottomSheet(onDismissRequest = { dialog = "" }) {
                Column(Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
                    Text("管理 ${chosen.size} 条规则", style = MaterialTheme.typography.titleLarge)
                    val visual = chosen.all { it.fields != null }
                    if (visual) TextButton(onClick = { dialog = "policy" }) { Text("统一修改策略") }
                    else Caption("所选条目包含高级语法，需在原文中修改策略。")
                    if (!filtered) {
                        TextButton(onClick = { dialog = "position" }) { Text("移动优先级") }
                    } else Caption("筛选期间不可调整优先级")
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(chosen.joinToString("\n") { it.raw }))
                        dialog = ""
                    }) { Text("复制选中原文") }
                    TextButton(onClick = { change(draft.replace(rows.filterNot { it.id in selected })) }) {
                        Text("从草稿删除 ${chosen.size} 条", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        "policy" -> PolicyPicker(state, draft.document, "", { dialog = "" }) { name ->
            if (name.contains(',')) vm.showMessage("策略名称含逗号，需使用原始规则")
            else change(draft.replace(rows.map { row ->
                if (row.id in selected && row.fields != null) row.copy(raw = row.fields.copy(policy = name).raw())
                else row
            }))
        }
        "position" -> {
            var position by remember { mutableStateOf("1") }
            val max = rows.size - selected.size + 1
            AlertDialog(
                onDismissRequest = { dialog = "" },
                title = { Text("移动 ${selected.size} 条规则") },
                text = {
                    Column {
                        OutlinedTextField(position, { position = it.filter(Char::isDigit).take(7) },
                            label = { Text("移动后起始序号 · 1 至 $max") }, singleLine = true)
                        Toolbar {
                            TextButton(onClick = { position = "1" }) { Text("置顶") }
                            TextButton(onClick = { position = max.toString() }) { Text("置底") }
                        }
                    }
                },
                confirmButton = { TextButton(enabled = position.toIntOrNull() in 1..max,
                    onClick = { change(draft.move(selected, position.toInt() - 1)) }) { Text("加入草稿") } },
                dismissButton = { TextButton(onClick = { dialog = "" }) { Text("取消") } }
            )
        }
    }
}

@Composable
private fun WithRuleOrder(draft: RuleDraft, content: @Composable (RuleOrder) -> Unit) {
    var failed by remember(draft) { mutableStateOf(false) }
    var order by remember(draft) { mutableStateOf<RuleOrder?>(null) }
    LaunchedEffect(draft) {
        try {
            order = withContext(Dispatchers.Default) { draft.executionOrder() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    when {
        failed -> Text("无法生成顺序预览，请检查规则与配置原文。", color = MaterialTheme.colorScheme.error)
        order == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> content(checkNotNull(order))
    }
}

@Composable
private fun Simulator(draft: RuleDraft, onLocate: (Int) -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    var tested by rememberSaveable { mutableStateOf("") }
    Text("本地匹配测试", style = MaterialTheme.typography.titleMedium)
    Caption("包含编译器补充的直连规则。不执行 DNS 解析、规则集与高级条件。实际命中请看监控。")
    SearchField(address, "域名或 IP") { address = it; tested = "" }
    Button(onClick = { tested = address }, enabled = address.isNotBlank()) { Text("开始测试") }
    if (tested.isNotBlank()) {
        WithRuleOrder(draft) { order ->
            val result = remember(order, tested) { simulate(order.rows, tested) }
            val index = result.index - order.protectedCount
            val matched = order.rows.getOrNull(result.index)
            if (matched == null) Text("未找到可模拟的匹配项")
            else {
                Text("候选 #${result.index + 1} · ${matched.raw}")
                if (index < 0) Caption("系统补充的直连规则")
                else TextButton(onClick = { onLocate(index) }) { Text("查看配置第 ${index + 1} 条") }
            }
            if (result.skipped > 0) Caption("之前有 ${result.skipped} 条无法推演，实际结果可能不同。")
        }
    }
}
