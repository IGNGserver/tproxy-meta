@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.igngserver.tproxymeta.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.igngserver.tproxymeta.core.ProxyNodeInfo

@Composable
fun ProxiesScreen(
    state: UiState,
    vm: MainViewModel
) {
    val status = state.status

    if (!status.mihomoRunning) {
        Box(
            modifier = Modifier.fillMaxSize().padding(28.dp),
            contentAlignment = Alignment.Center
        ) {
            AppCard {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = if (status.runtimeState == "sleep_wifi") Icons.Rounded.Bedtime else Icons.Rounded.CloudOff,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = if (status.runtimeState == "sleep_wifi") AppColors.SleepAmber
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (status.runtimeState == "sleep_wifi") "指定 Wi-Fi 自动休眠中" else "代理尚未启动",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (status.runtimeState == "sleep_wifi")
                            "当前 Wi-Fi「${status.currentWifiSsid}」在免代理列表中。可临时开启，离开该 Wi-Fi 后自动恢复休眠。"
                        else
                            "启动透明代理后即可在此查看策略组、批量测速并切换节点。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (status.runtimeState == "sleep_wifi") vm.forceStartOnBypassWifi()
                            else vm.toggleProxy()
                        },
                        enabled = !state.busy && state.rootGranted,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(if (status.runtimeState == "sleep_wifi") "本次临时开启" else "立即开启代理")
                    }
                }
            }
        }
        return
    }

    val currentGroup = state.proxyGroups.firstOrNull { it.name == state.selectedGroupName }
        ?: state.proxyGroups.firstOrNull()

    Column(modifier = Modifier.fillMaxSize()) {
        // Group Selector Row
        if (state.proxyGroups.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.proxyGroups, key = { it.name }) { group ->
                    val selected = group.name == currentGroup?.name
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { vm.selectGroupTab(group.name) }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            Text(
                                text = group.now.ifEmpty { group.type },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.8f)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Action Bar (Group type + Test All + Sort)
        if (currentGroup != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = when (currentGroup.type) {
                                "Selector" -> "手动选择"
                                "URLTest" -> "自动测速"
                                "Fallback" -> "故障回退"
                                "LoadBalance" -> "负载均衡"
                                else -> currentGroup.type
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${currentGroup.all.size} 个节点",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = state.sortNodesByDelay,
                        onClick = { vm.toggleSortNodes() },
                        label = { Text("按延迟", style = MaterialTheme.typography.labelMedium) },
                        leadingIcon = {
                            Icon(Icons.AutoMirrored.Rounded.Sort, null, modifier = Modifier.size(16.dp))
                        }
                    )
                    FilledTonalButton(
                        onClick = { vm.testCurrentGroup() },
                        enabled = !state.testingGroup,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (state.testingGroup) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("测速中", style = MaterialTheme.typography.labelMedium)
                        } else {
                            Icon(Icons.Rounded.Speed, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("全部测速", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }

            // Build node list
            val rawNames = currentGroup.all
            val displayNames = if (state.sortNodesByDelay) {
                rawNames.sortedBy { name ->
                    val d = state.nodesMap[name]?.delay
                    when {
                        d == null -> 50_000
                        d < 0 -> 99_999
                        else -> d
                    }
                }
            } else {
                rawNames
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(displayNames, key = { "${currentGroup.name}::$it" }) { nodeName ->
                    val info = state.nodesMap[nodeName]
                    val isSelected = currentGroup.now == nodeName
                    val isTesting = nodeName in state.testingNodes
                    ProxyNodeCard(
                        name = nodeName,
                        info = info,
                        selected = isSelected,
                        testing = isTesting,
                        selectable = currentGroup.type == "Selector",
                        onSelect = {
                            if (currentGroup.type == "Selector") {
                                vm.selectProxyNode(currentGroup.name, nodeName)
                            } else {
                                vm.showMessage("「${currentGroup.name}」为自动策略组，当前生效：${currentGroup.now}")
                            }
                        },
                        onTest = { vm.testSingleNode(nodeName) }
                    )
                }
            }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun ProxyNodeCard(
    name: String,
    info: ProxyNodeInfo?,
    selected: Boolean,
    testing: Boolean,
    selectable: Boolean,
    onSelect: () -> Unit,
    onTest: () -> Unit
) {
    val border = if (selected) {
        BorderStroke(1.6.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelect)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        lineHeight = 18.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (selected) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = info?.type ?: if (selectable) "Node" else "Auto",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                val delayVal = info?.delay
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(delayColor(delayVal).copy(alpha = 0.14f))
                        .clickable(enabled = !testing, onClick = onTest)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    if (testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.6.dp
                        )
                    } else {
                        Text(
                            text = when {
                                delayVal == null -> "测速"
                                delayVal < 0 -> "超时"
                                else -> "${delayVal}ms"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = delayColor(delayVal)
                        )
                    }
                }
            }
        }
    }
}
