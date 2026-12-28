@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package io.github.igngserver.tproxymeta.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.igngserver.tproxymeta.core.ProxyGroupInfo

fun delayLabel(delay: Int?) = when {
    delay == null -> "未测速"
    delay == -2 -> "超时"
    delay <= 0 -> "失败"
    else -> "$delay ms"
}

private fun ProxyGroupInfo.description() = when (type) {
    "Selector" -> "手动选择"
    "URLTest" -> "自动测速"
    "Fallback" -> "故障回退"
    "LoadBalance" -> "负载均衡"
    else -> type
}

@Composable
fun ProxiesScreen(state: UiState, vm: MainViewModel, page: String, onPage: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var layout by rememberSaveable { mutableStateOf("网格") }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var detail by remember(state.status.activeProfile, state.status.mihomoPid) { mutableStateOf<String?>(null) }
    val group = state.proxyGroups.find { it.name == state.selectedGroupName }
    val grid = rememberLazyGridState()
    ScrollToTop { grid.animateScrollToItem(0) }
    val groups = page == "groups"
    val selectedGroup = if (groups) group else null
    val enabled = state.backendError == null && !state.loading && !state.busy
    val status = state.status
    val active = status.mihomoRunning && state.backendError == null
    val orderSource = if (state.testingGroup) state.orderDelays else state.nodesMap
    val names = remember(selectedGroup, orderSource, state.sortNodesByDelay, state.testingGroup, query, favorites,
        state.favorites, groups) {
        val candidates = if (groups) selectedGroup?.all.orEmpty() else
            state.nodesMap.values.filterNot { it.isGroup }.map { it.name }
        val filtered = candidates.distinct().filter {
            (!favorites || it in state.favorites) && (it.contains(query.trim(), true) ||
                state.nodesMap[it]?.type?.contains(query.trim(), true) == true)
        }
        if (!state.sortNodesByDelay) filtered else filtered.sortedBy { name ->
            val ms = if (state.testingGroup) state.orderDelays[name] else state.nodesMap[name]?.delay
            when {
                ms == null -> Int.MAX_VALUE - 1
                ms < 0 -> Int.MAX_VALUE
                else -> ms
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = pagePadding, vertical = 6.dp)) {
            SegmentedChoiceBar(listOf("groups" to "策略组", "nodes" to "全部节点", "profiles" to "订阅"),
                page, onSelect = onPage)
        }
        if (page == "profiles") {
            ProfilesScreen(state, vm)
        } else if (!active) {
            Box(Modifier.padding(pagePadding)) {
                val sleep = status.runtimeState == "sleep_wifi"
                EmptyPanel(
                    when {
                        state.backendError != null -> "控制端离线"
                        state.loading -> "正在连接"
                        sleep -> "Wi-Fi 休眠中"
                        else -> "内核未运行"
                    }, state.backendError ?: "启动后即可选择节点，也可以先在订阅中管理配置。",
                    when {
                        !enabled -> "重新检测"
                        sleep -> "临时开启"
                        status.enabled -> "重载内核"
                        else -> "启动代理"
                    }
                ) {
                    when {
                        !enabled -> vm.refreshAll()
                        sleep -> vm.forceStartOnBypassWifi()
                        status.enabled -> vm.reloadCore()
                        else -> vm.toggleProxy()
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = if (layout == "网格") GridCells.Adaptive(if (LocalDensity.current.fontScale > 1.3f) 232.dp else 146.dp) else GridCells.Fixed(1),
                state = grid, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = pagePadding, end = pagePadding, top = 8.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(if (layout == "紧凑") 4.dp else 10.dp)
            ) {
                item(key = "tools", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (state.proxyError != null) {
                            EmptyPanel("节点信息暂不可用", state.proxyError, "重试", vm::refreshProxies)
                        }
                        if (groups && state.proxyGroups.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(state.proxyGroups, key = { it.name }) { item ->
                                    val chosen = item.name == group?.name
                                    val bg by animateColorAsState(
                                        if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                        tween(Motion.normal), label = "group"
                                    )
                                    Surface(
                                        onClick = { vm.selectGroupTab(item.name) },
                                        shape = MaterialTheme.shapes.medium, color = bg,
                                        modifier = Modifier.semantics { selected = chosen }.widthIn(max = 220.dp)
                                    ) {
                                        Column(Modifier.padding(horizontal = 16.dp, vertical = 11.dp)) {
                                            Text(item.name, style = MaterialTheme.typography.labelLarge,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(item.now.ifBlank { item.description() }, style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            if (group != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).animateContentSize()) {
                                        Text(group.name, style = MaterialTheme.typography.titleMedium)
                                        Caption("${group.description()} · ${group.all.size} 个选项 · ${group.now}")
                                    }
                                    IconToggleButton(checked = group.name == state.pinnedGroup,
                                        onCheckedChange = { vm.pinGroup(group.name) }) {
                                        Icon(Icons.Rounded.PushPin, "固定到首页")
                                    }
                                }
                            }
                        }
                        SearchField(query, "搜索节点或协议") { query = it }
                        Toolbar {
                            FilledTonalButton(
                                enabled = enabled && state.proxyError == null,
                                onClick = {
                                    if (state.testingGroup) vm.cancelTests()
                                    else if (groups) vm.testCurrentGroup() else vm.testAll()
                                }
                            ) { Text(if (state.testingGroup) "取消 ${state.tested}/${state.testCount}"
                                else if (groups) "本组测速" else "全部测速") }
                            FilterChip(favorites, { favorites = !favorites }, label = { Text("收藏") })
                            FilterChip(state.sortNodesByDelay, vm::toggleSortNodes, label = { Text("按延迟") },
                                enabled = !state.testingGroup)
                            ChoiceMenu(layout, listOf("网格", "列表", "紧凑"), { it }) { layout = it }
                        }
                        AnimatedVisibility(state.testingGroup) {
                            LinearProgressIndicator(
                                progress = { state.tested.toFloat() / state.testCount.coerceAtLeast(1) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (names.isEmpty() && state.proxyError == null) {
                            EmptyPanel("没有匹配节点", if (groups && group == null) "请查看全部节点" else "试试其他名称或协议",
                                "清除筛选") { query = ""; favorites = false }
                        }
                    }
                }
                items(names, key = { "node:$it" }) { name ->
                    val manual = selectedGroup?.takeIf { it.type == "Selector" && state.proxyError == null }
                    NodeCard(
                        name, state, selectedGroup, layout,
                        onDetail = { detail = name },
                        onSelect = {
                            if (manual != null && manual.now != name)
                                vm.selectProxyNode(manual.name, name)
                            else detail = name
                        },
                        onFavorite = { vm.favorite(name) }, onTest = { vm.testSingleNode(name) }
                    )
                }
            }
        }
    }
    detail?.let { name ->
        val info = state.nodesMap[name]
        ModalBottomSheet(onDismissRequest = { detail = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, style = MaterialTheme.typography.titleLarge)
                Caption(listOfNotNull(info?.type, info?.now, delayLabel(info?.delay)).joinToString(" · "))
                SwitchSettingRow("收藏", "仅在当前配置下保存", name in state.favorites) { vm.favorite(name) }
                if (selectedGroup?.type != "Selector" && groups) Caption("自动策略组由内核选择节点")
                Toolbar {
                    Button(onClick = { vm.testSingleNode(name) }, enabled = !state.testingGroup) { Text("测延迟") }
                    val selectors = state.proxyGroups.filter { it.type == "Selector" && name in it.all }
                    if (selectors.isNotEmpty() && state.proxyError == null) {
                        ChoiceMenu("切换到此节点", selectors, { it.name }) {
                            vm.selectProxyNode(it.name, name)
                            detail = null
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeCard(
    name: String, state: UiState, group: ProxyGroupInfo?, layout: String,
    onDetail: () -> Unit, onSelect: () -> Unit, onFavorite: () -> Unit, onTest: () -> Unit
) {
    val info = state.nodesMap[name]
    val current = group?.now == name
    val pending = state.switching == (group?.name to name)
    val favorite = name in state.favorites
    val testing = name in state.testingNodes
    val source = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val shape = if (layout == "紧凑") MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    val background by animateColorAsState(
        if (current) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        tween(Motion.normal), label = "selection"
    )
    Surface(
        modifier = Modifier.fillMaxWidth().pressFeedback(source).clip(shape).semantics { selected = current }
            .combinedClickable(
                interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current,
                onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onSelect() },
                onLongClick = onDetail, onLongClickLabel = "节点详情"
            ),
        color = background, shape = shape
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = if (layout == "紧凑") 0.dp else 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(current) {
                    Icon(Icons.Rounded.CheckCircle, "已选中", Modifier.padding(end = 4.dp).size(18.dp))
                }
                Text(if (pending) "正在切换 · $name" else name, Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                    maxLines = if (layout == "紧凑") 1 else 2, overflow = TextOverflow.Ellipsis)
                if (layout == "紧凑") Text(delayLabel(info?.delay), style = MaterialTheme.typography.labelMedium)
                IconToggleButton(checked = favorite, onCheckedChange = { onFavorite() }) {
                    Icon(if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, "收藏 $name")
                }
            }
            if (layout != "紧凑") Row(verticalAlignment = Alignment.CenterVertically) {
                Caption(info?.type.orEmpty(), Modifier.weight(1f))
                TextButton(onClick = onTest, enabled = !state.testingGroup, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Crossfade(testing, label = "delay") {
                        Text(if (it) "测速中…" else info?.delay?.let(::delayLabel) ?: "测速", color = delayColor(info?.delay))
                    }
                }
            }
        }
    }
}
