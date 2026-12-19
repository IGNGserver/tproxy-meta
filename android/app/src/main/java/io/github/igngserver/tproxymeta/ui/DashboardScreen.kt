package io.github.igngserver.tproxymeta.ui

import android.content.Context
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    onOpenAppPicker: () -> Unit,
    onOpenWifiBypass: () -> Unit,
    onJumpProfiles: () -> Unit,
    onJumpProxies: () -> Unit
) {
    val context = LocalContext.current
    val rootManager = remember { findRootManager(context) }
    val status = state.status
    val activeProfileName = state.profiles.firstOrNull { it.id == status.activeProfile }?.name
        ?: status.activeProfile.ifEmpty { "未选择配置" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        if (!state.rootGranted) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = AppColors.ErrorRed.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.AdminPanelSettings, null, tint = AppColors.ErrorRed)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "需要 Root 权限",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = AppColors.ErrorRed
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "请在 Root 管理器（KernelSU / Magisk / APatch 等）中为「TProxy Meta」开启 Root 授权，然后点击重新检测。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (rootManager != null) {
                            Button(
                                onClick = {
                                    val intent = rootManager.second.apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("打开 ${rootManager.first}")
                            }
                        }
                        OutlinedButton(
                            onClick = { vm.refreshAll() },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("重新检测")
                        }
                    }
                }
            }
        }

        val temporary = status.wifiAutoSleep && status.onBypassWifi && status.mihomoRunning
        // Hero Power Card
        val heroColor = animateColorAsState(
            targetValue = when {
                !status.enabled -> MaterialTheme.colorScheme.surface
                status.runtimeState == "active" -> AppColors.AccentBlue
                status.runtimeState == "sleep_wifi" -> Color(0xFFD97706)
                status.runtimeState == "error" -> AppColors.ErrorRed
                else -> AppColors.AccentBlue
            },
            label = "heroColor"
        ).value

        val isColoredHero = status.enabled
        val heroTextColor = if (isColoredHero) Color.White else MaterialTheme.colorScheme.onSurface
        val heroSubColor = if (isColoredHero) Color.White.copy(alpha = 0.85f)
        else MaterialTheme.colorScheme.onSurfaceVariant

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .clickable(enabled = !state.busy && state.rootGranted) { vm.toggleProxy() },
            shape = RoundedCornerShape(24.dp),
            color = heroColor
        ) {
            Column(modifier = Modifier.padding(22.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(
                                if (isColoredHero) Color.White.copy(alpha = 0.2f)
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.5.dp,
                                color = if (isColoredHero) Color.White else MaterialTheme.colorScheme.primary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (isColoredHero) Color.White else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(16.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                !status.enabled -> "已停止"
                                temporary && status.runtimeState == "active" -> "当前 Wi-Fi 临时开启中"
                                status.runtimeState == "active" -> "透明代理运行中"
                                status.runtimeState == "sleep_wifi" -> "指定 Wi-Fi 休眠中"
                                status.runtimeState == "error" -> "启动异常"
                                else -> "正在启动..."
                            },
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 21.sp
                            ),
                            color = heroTextColor
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = when {
                                !status.enabled -> "点击开启 · 不占 VPN 槽位"
                                status.runtimeState == "sleep_wifi" -> "当前 Wi-Fi「${status.currentWifiSsid}」已设为不启用代理"
                                status.runtimeState == "error" -> status.lastError.ifEmpty { "请检查配置或日志" }
                                else -> "退出本应用后台照常运行 · 不占 VPN"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = heroSubColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isColoredHero) Color.White.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onJumpProfiles)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Description,
                                null,
                                modifier = Modifier.size(16.dp),
                                tint = heroTextColor
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = activeProfileName,
                                style = MaterialTheme.typography.labelLarge,
                                color = heroTextColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (status.runtimeState == "sleep_wifi") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White,
                            modifier = Modifier.clickable(enabled = !state.busy) { vm.forceStartOnBypassWifi() }
                        ) {
                            Text(
                                text = "临时开启",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFFB45309),
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                            )
                        }
                    } else if (temporary) {
                        TextButton(onClick = { vm.resumeWifiSleep() }, enabled = !state.busy) {
                            Text("恢复休眠", color = Color.White)
                        }
                    } else if (status.mihomoRunning) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = 0.18f),
                            modifier = Modifier.clickable(onClick = onJumpProxies)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.SwapHoriz, null, modifier = Modifier.size(16.dp), tint = Color.White)
                                Spacer(Modifier.width(4.dp))
                                Text("切换节点", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // Traffic & Core Telemetry (when mihomo is running)
        if (status.mihomoRunning) {
            SectionTitle("实时流量")
            AppCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TrafficMetric("上传", formatSpeed(state.traffic.upSpeed), formatBytes(state.traffic.upTotal))
                    TrafficMetric("下载", formatSpeed(state.traffic.downSpeed), formatBytes(state.traffic.downTotal))
                    TrafficMetric("连接", "${state.traffic.connectionsCount}", "PID ${status.mihomoPid}")
                }
                CardDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "TPROXY :${status.tproxyPort}  ·  Mixed :${status.mixedPort}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (status.rulesIntact) "规则正常" else "规则重建中",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (status.rulesIntact) AppColors.ActiveGreen else AppColors.SleepAmber
                    )
                }
            }
        }

        // Mode & Scope Control
        SectionTitle("代理策略")
        AppCard {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    "出站模式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                SegmentedChoiceBar(
                    options = listOf("rule" to "规则模式", "global" to "全局代理", "direct" to "全局直连"),
                    selectedKey = status.proxyMode,
                    enabled = !state.busy && state.rootGranted,
                    onSelect = { vm.setProxyMode(it) }
                )

                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "分应用范围",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "管理名单 (${if (status.appMode == "whitelist") status.whitelistCount else status.blacklistCount}) ›",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onOpenAppPicker)
                    )
                }
                Spacer(Modifier.height(8.dp))
                SegmentedChoiceBar(
                    options = listOf("all" to "全部应用", "blacklist" to "黑名单排除", "whitelist" to "白名单专享"),
                    selectedKey = status.appMode,
                    enabled = !state.busy && state.rootGranted,
                    onSelect = { vm.setAppMode(it) }
                )
            }
        }

        // Behavior Toggles
        SectionTitle("行为与共存")
        AppCard {
            val wifiSub = buildString {
                append("连到免代理 Wi-Fi（已设 ${status.wifiBypassCount} 个）时自动停核")
                if (status.currentWifiSsid.isNotEmpty()) {
                    append(" · 当前：${status.currentWifiSsid}")
                }
            }
            SwitchSettingRow(
                title = "指定 Wi-Fi 自动休眠",
                subtitle = wifiSub,
                checked = status.wifiAutoSleep,
                enabled = !state.busy && state.rootGranted,
                onCheckedChange = { vm.setWifiAutoSleep(it) }
            )
            CardDivider()
            ActionSettingRow(
                title = "管理不启用服务的 Wi-Fi 列表",
                subtitle = "按 Wi-Fi 名称（SSID）自动休眠，适合已有旁路由/透明网关的网络",
                trailingText = "${status.wifiBypassCount} 个 ›",
                onClick = onOpenWifiBypass
            )
            CardDivider()
            SwitchSettingRow(
                title = "开机恢复上次状态",
                subtitle = "重启手机后由 Root 守护模块自动按上次开关与配置拉起",
                checked = status.restoreOnBoot,
                enabled = !state.busy && state.rootGranted,
                onCheckedChange = { vm.setRestoreOnBoot(it) }
            )
            CardDivider()
            SwitchSettingRow(
                title = "自动绕过 VPN 应用",
                subtitle = "已自动保护 ${status.vpnBypassCount} 个 VPN/隧道 UID（Tailscale 等直接共存）",
                checked = status.bypassVpnApps,
                enabled = !state.busy && state.rootGranted,
                onCheckedChange = { vm.setBypassVpnApps(it) }
            )
        }

        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun TrafficMetric(label: String, main: String, sub: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = main,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
