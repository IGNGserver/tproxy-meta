package io.github.igngserver.tproxymeta

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.igngserver.tproxymeta.ui.*

private enum class MainTab(val title: String, val icon: ImageVector) {
    Home("首页", Icons.Rounded.Home),
    Proxies("代理", Icons.Rounded.Public),
    Rules("规则", Icons.Rounded.AccountTree),
    Monitor("监控", Icons.Rounded.Insights),
    Settings("设置", Icons.Rounded.Tune)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TProxyMetaApp(this) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TProxyMetaApp(activity: MainActivity, vm: MainViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var current by rememberSaveable { mutableStateOf(MainTab.Home) }
    var proxyPage by rememberSaveable { mutableStateOf("groups") }
    var monitorPage by rememberSaveable { mutableStateOf("connections") }
    var settingsDialog by rememberSaveable { mutableStateOf("") }
    var seed by rememberSaveable { mutableStateOf<String?>(null) }
    var seedPolicy by rememberSaveable { mutableStateOf("") }
    var reselect by remember { mutableIntStateOf(0) }
    val pages = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> vm.onForegroundChanged(true)
                Lifecycle.Event.ON_PAUSE -> vm.onForegroundChanged(false)
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it, duration = SnackbarDuration.Short)
            vm.clearMessage()
        }
    }

    fun go(page: MainTab) {
        if (page == current) reselect++ else current = page
        if (page == MainTab.Proxies || page == MainTab.Rules) vm.refreshProxies()
    }
    fun openProxies(page: String) {
        proxyPage = page
        go(MainTab.Proxies)
    }
    fun openMonitor(page: String) {
        monitorPage = page
        go(MainTab.Monitor)
    }
    fun addRule(target: String, policy: String) {
        seed = target
        seedPolicy = policy
        go(MainTab.Rules)
    }

    BackHandler(enabled = current != MainTab.Home) { current = MainTab.Home }
    TProxyMetaTheme(state.appearance) {
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
        DisposableEffect(view, light) {
            WindowCompat.getInsetsController(activity.window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
            onDispose { }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val rail = maxWidth >= 600.dp
            val wide = maxWidth >= 840.dp
            val compactHeight = maxHeight < 500.dp
            val colors = MaterialTheme.colorScheme
            val top = key(current) { TopAppBarDefaults.exitUntilCollapsedScrollBehavior() }
            LaunchedEffect(reselect) { top.state.heightOffset = 0f }
            Row(Modifier.fillMaxSize()) {
                if (rail) {
                    NavigationRail(containerColor = colors.background) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            MainTab.entries.forEach { tab ->
                                NavigationRailItem(
                                    selected = current == tab, onClick = { go(tab) },
                                    icon = { Icon(tab.icon, null) }, label = { Text(tab.title) }
                                )
                            }
                        }
                    }
                }
                Scaffold(
                    modifier = Modifier.weight(1f).nestedScroll(top.nestedScrollConnection),
                    containerColor = colors.background,
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        val title: @Composable () -> Unit = {
                            Text(if (current == MainTab.Home) "TProxy Meta" else current.title)
                        }
                        val actions: @Composable RowScope.() -> Unit = {
                            if (current == MainTab.Monitor && monitorPage == "diagnostics") {
                                val diagnostics by vm.diagnostics.state.collectAsStateWithLifecycle()
                                IconButton(onClick = vm.diagnostics::refresh,
                                    enabled = !diagnostics.loading && !diagnostics.invalid) {
                                    Icon(Icons.Rounded.Refresh, "刷新网络诊断")
                                }
                            } else if (state.busy || state.loading) {
                                CircularProgressIndicator(Modifier.padding(14.dp).size(20.dp), strokeWidth = 2.dp)
                            } else {
                                IconButton(onClick = { vm.refreshAll() }) { Icon(Icons.Rounded.Refresh, "刷新状态") }
                            }
                        }
                        val barColors = TopAppBarDefaults.topAppBarColors(
                            containerColor = colors.background, scrolledContainerColor = colors.surface
                        )
                        if (compactHeight) TopAppBar(title = title, actions = actions, colors = barColors)
                        else LargeTopAppBar(title = title, actions = actions, colors = barColors, scrollBehavior = top)
                    },
                    bottomBar = {
                        if (!rail) NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp) {
                            MainTab.entries.forEach { tab ->
                                NavigationBarItem(
                                    selected = current == tab, onClick = { go(tab) },
                                    icon = { Icon(tab.icon, null) }, label = { Text(tab.title) }
                                )
                            }
                        }
                    }
                ) { insets ->
                    Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding(), Alignment.TopCenter) {
                        AnimatedContent(
                            targetState = current, label = "navigation",
                            modifier = Modifier.widthIn(max = 1120.dp).fillMaxSize(),
                            transitionSpec = {
                                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                                (slideInHorizontally(tween(Motion.normal)) { direction * it / 14 } +
                                    fadeIn(tween(Motion.normal))) togetherWith fadeOut(tween(Motion.fast))
                            }
                        ) { page ->
                            pages.SaveableStateProvider(page.name) {
                                CompositionLocalProvider(LocalReselect provides reselect, LocalWide provides wide) {
                                    when (page) {
                                        MainTab.Home -> DashboardScreen(state, vm,
                                            onSettings = { settingsDialog = it; go(MainTab.Settings) },
                                            onProxies = ::openProxies, onMonitor = ::openMonitor,
                                            onRules = { if (it) addRule("", "") else go(MainTab.Rules) })
                                        MainTab.Proxies -> ProxiesScreen(state, vm, proxyPage) { proxyPage = it }
                                        MainTab.Rules -> RulesScreen(state, vm, seed, seedPolicy,
                                            onConsumed = { seed = null }, onProfiles = { openProxies("profiles") })
                                        MainTab.Monitor -> MonitorScreen(state, vm, monitorPage,
                                            onPage = { monitorPage = it }, onAdd = ::addRule)
                                        MainTab.Settings -> SettingsScreen(state, vm, settingsDialog,
                                            onClosed = { settingsDialog = "" },
                                            onProfiles = { openProxies("profiles") }, onMonitor = ::openMonitor)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
