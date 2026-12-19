package io.github.igngserver.tproxymeta

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.igngserver.tproxymeta.ui.*

private enum class MainTab(val title: String, val icon: ImageVector) {
    Dashboard("主页", Icons.Rounded.Shield),
    Proxies("节点", Icons.Rounded.Public),
    Profiles("配置", Icons.Rounded.Description),
    Settings("设置", Icons.Rounded.Tune)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TProxyMetaTheme {
                TProxyMetaApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TProxyMetaApp(vm: MainViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    var currentTab by remember { mutableStateOf(MainTab.Dashboard) }
    var openAppPickerFromDash by remember { mutableStateOf(false) }
    var openWifiPickerFromDash by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForegroundChanged(true)
                Lifecycle.Event.ON_PAUSE -> vm.onForegroundChanged(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.message) {
        state.message?.let { msg ->
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            vm.clearMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = when (currentTab) {
                            MainTab.Dashboard -> "TProxy Meta"
                            MainTab.Proxies -> "代理节点"
                            MainTab.Profiles -> "配置文件"
                            MainTab.Settings -> "设置"
                        },
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                actions = {
                    IconButton(onClick = { vm.refreshAll() }, enabled = !state.busy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = {
                            currentTab = tab
                            if (tab == MainTab.Proxies) vm.refreshProxies()
                        },
                        icon = { Icon(tab.icon, contentDescription = tab.title) },
                        label = { Text(tab.title) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    val forward = targetState.ordinal >= initialState.ordinal
                    val slideOffset = { fullWidth: Int -> if (forward) fullWidth / 6 else -fullWidth / 6 }
                    val exitOffset = { fullWidth: Int -> if (forward) -fullWidth / 6 else fullWidth / 6 }
                    (slideInHorizontally(tween(200), slideOffset) + fadeIn(tween(180))) togetherWith
                        (slideOutHorizontally(tween(200), exitOffset) + fadeOut(tween(150)))
                },
                label = "tabTransition"
            ) { tab ->
                when (tab) {
                    MainTab.Dashboard -> DashboardScreen(
                        state = state,
                        vm = vm,
                        onOpenAppPicker = {
                            openAppPickerFromDash = true
                            currentTab = MainTab.Settings
                        },
                        onOpenWifiBypass = {
                            openWifiPickerFromDash = true
                            currentTab = MainTab.Settings
                        },
                        onJumpProfiles = { currentTab = MainTab.Profiles },
                        onJumpProxies = {
                            vm.refreshProxies()
                            currentTab = MainTab.Proxies
                        }
                    )
                    MainTab.Proxies -> ProxiesScreen(state = state, vm = vm)
                    MainTab.Profiles -> ProfilesScreen(state = state, vm = vm)
                    MainTab.Settings -> SettingsScreen(
                        state = state,
                        vm = vm,
                        openAppPickerImmediately = openAppPickerFromDash,
                        onAppPickerClosed = { openAppPickerFromDash = false },
                        openWifiBypassImmediately = openWifiPickerFromDash,
                        onWifiBypassClosed = { openWifiPickerFromDash = false }
                    )
                }
            }
        }
    }
}
