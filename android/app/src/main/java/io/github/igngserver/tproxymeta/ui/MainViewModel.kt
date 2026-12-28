package io.github.igngserver.tproxymeta.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.igngserver.tproxymeta.core.*
import io.github.igngserver.tproxymeta.tile.TProxyTileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class UiState(
    val loading: Boolean = true,
    val busy: Boolean = false,
    val rootGranted: Boolean = false,
    val backendError: String? = null,
    val proxyError: String? = null,
    val trafficError: String? = null,
    val lastSync: Long = 0L,
    val serviceAction: String? = null,
    val appearance: Appearance = Appearance(),
    val favorites: Set<String> = emptySet(),
    val pinnedGroup: String = "",
    val switching: Pair<String, String>? = null,
    val tested: Int = 0,
    val testCount: Int = 0,
    val orderDelays: Map<String, Int?> = emptyMap(),
    val status: DaemonStatus = DaemonStatus(),
    val profiles: List<ProfileMeta> = emptyList(),
    val proxyGroups: List<ProxyGroupInfo> = emptyList(),
    val nodesMap: Map<String, ProxyNodeInfo> = emptyMap(),
    val selectedGroupName: String = "",
    val testingGroup: Boolean = false,
    val testingNodes: Set<String> = emptySet(),
    val sortNodesByDelay: Boolean = false,
    val traffic: TrafficStats = TrafficStats(),
    val samples: List<TrafficStats> = emptyList(),
    val connections: List<ConnectionInfo>? = null,
    val whitelist: Set<String> = emptySet(),
    val blacklist: Set<String> = emptySet(),
    val wifiBypassList: List<String> = emptyList(),
    val savedWifiList: List<String> = emptyList(),
    val loadingSavedWifi: Boolean = false,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val loadingApps: Boolean = false,
    val logs: String = "",
    val testUrl: String = "https://www.gstatic.com/generate_204",
    val message: String? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = BackendRepository(application.applicationContext)
    private val prefs = application.getSharedPreferences("ui_prefs", Context.MODE_PRIVATE)

    val rules = RuleSession(viewModelScope, repo)
    private var speedJob: Job? = null
    private var selectionJob: Job? = null
    private var fetchGeneration = 0
    private var observeConnections = false
    private var refreshing = false
    private val _state = MutableStateFlow(
        UiState(
            appearance = Appearance(
                mode = prefs.getString("theme", null) ?: "system",
                dynamic = prefs.getBoolean("dynamic", false),
                chart = prefs.getBoolean("chart", true),
                shortcuts = prefs.getString("shortcuts", null)?.split(",")?.filter { it.isNotBlank() }
                    ?: Appearance().shortcuts
            ),
            testUrl = prefs.getString("test_url", "https://www.gstatic.com/generate_204")
                ?: "https://www.gstatic.com/generate_204"
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    internal val diagnostics = DiagnosticsSession(viewModelScope, repo::diagnostics) { uid ->
        repo.api.observedPaths(state.value.status, uid)
    }
    internal val native = NativeSession(
        viewModelScope,
        read = { repo.getPackages("native") },
        write = { repo.savePackages("native", it) },
        suggestions = { repo.messagingCandidates() },
        lookup = repo::appIdentities
    )

    private var trafficJob: Job? = null
    private var prevUpTotal = 0L
    private var prevDownTotal = 0L
    private var prevTrafficTs = 0L

    private var foreground = false
    private var monitorJob: Job? = null

    fun clearMessage() {
        _state.update { it.copy(message = null) }
    }

    fun showMessage(msg: String) {
        _state.update { it.copy(message = msg) }
    }

    fun setTestUrl(url: String) {
        val clean = url.trim().ifEmpty { "https://www.gstatic.com/generate_204" }
        prefs.edit().putString("test_url", clean).apply()
        _state.update { it.copy(testUrl = clean, message = "已更新测速地址") }
    }

    fun appearance(value: Appearance) {
        prefs.edit().putString("theme", value.mode).putBoolean("dynamic", value.dynamic)
            .putBoolean("chart", value.chart).putString("shortcuts", value.shortcuts.joinToString(",")).apply()
        _state.update { it.copy(appearance = value) }
    }

    fun favorite(name: String) {
        val cur = state.value
        val names = if (name in cur.favorites) cur.favorites - name else cur.favorites + name
        prefs.edit().putStringSet("favorites_${cur.status.activeProfile}", names).apply()
        _state.update { it.copy(favorites = names) }
    }

    fun pinGroup(name: String) {
        val cur = state.value
        val pin = if (cur.pinnedGroup == name) "" else name
        prefs.edit().putString("pin_${cur.status.activeProfile}", pin).apply()
        _state.update { it.copy(pinnedGroup = pin) }
    }

    fun toggleSortNodes() {
        _state.update { it.copy(sortNodesByDelay = !it.sortNodesByDelay) }
    }

    fun selectGroupTab(groupName: String) {
        _state.update { it.copy(selectedGroupName = groupName) }
    }

    fun refreshAll() {
        if (state.value.busy || refreshing) return
        refreshing = true
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            try {
                if (!repo.checkRoot()) {
                    offline("未获得 Root 权限", false)
                    return@launch
                }
                val status = repo.getStatus()
                val profiles = repo.listProfiles()
                val wl = repo.getPackages("whitelist")
                val bl = repo.getPackages("blacklist")
                val wifi = repo.getWifiBypassList()
                _state.update { it.copy(profiles = profiles, whitelist = wl, blacklist = bl, wifiBypassList = wifi) }
                applyNewStatus(status, reloadProxies = status.mihomoRunning)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                offline(e.message ?: "无法连接 Root 模块", true)
            } finally {
                refreshing = false
                _state.update { it.copy(loading = false) }
            }
        }
    }

    private fun offline(reason: String, hasRoot: Boolean) {
        resetRuntime()
        _state.update { it.copy(rootGranted = hasRoot, backendError = reason) }
    }

    fun refreshProxies() {
        val cur = state.value
        if (!cur.status.mihomoRunning || cur.backendError != null || cur.testingGroup || cur.switching != null) return
        viewModelScope.launch { refreshProxiesInternal(cur.status) }
    }

    private suspend fun refreshProxiesInternal(status: DaemonStatus) {
        val generation = ++fetchGeneration
        try {
            val (groups, map) = repo.api.getProxies(status.apiPort, status.secret)
            if (generation != fetchGeneration) return
            val global = map["GLOBAL"]?.takeIf { it.isGroup }?.let {
                ProxyGroupInfo(it.name, it.type, it.now.orEmpty(), it.all)
            }
            val ordered = if (global == null) groups else groups + global
            _state.update { cur ->
                val selected = listOf(cur.selectedGroupName, cur.pinnedGroup).firstOrNull { name ->
                    ordered.any { it.name == name }
                } ?: ordered.firstOrNull()?.name.orEmpty()
                cur.copy(proxyGroups = ordered, nodesMap = map, selectedGroupName = selected, proxyError = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == fetchGeneration) _state.update { it.copy(proxyError = e.message ?: "节点查询失败") }
        }
    }

    fun toggleProxy() {
        runAction(if (state.value.status.enabled) "正在停止" else "正在启动") {
            val cur = _state.value.status
            val newStatus = if (cur.enabled) repo.stop() else repo.start()
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            if (newStatus.runtimeState == "sleep_wifi") {
                showMessage("当前 Wi-Fi「${newStatus.currentWifiSsid}」在免代理列表中，已自动休眠")
            } else if (newStatus.runtimeState == "error") {
                showMessage("启动失败：${newStatus.lastError}")
            }
        }
    }

    fun forceStartOnBypassWifi() {
        runAction("正在临时开启") {
            val newStatus = repo.forceStart()
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            check(newStatus.runtimeState == "active" && newStatus.mihomoRunning) {
                newStatus.lastError.ifBlank { "尚未确认已临时开启" }
            }
            showMessage("已在当前 Wi-Fi 临时开启，离开该 Wi-Fi 后自动恢复休眠设置")
        }
    }

    fun resumeWifiSleep() {
        runAction {
            applyNewStatus(repo.resumeWifi(), reloadProxies = false)
        }
    }

    fun reloadCore() {
        runAction("正在重载") {
            val newStatus = repo.reload()
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage(if (newStatus.enabled) newStatus.saveReceipt() else "服务未开启")
        }
    }

    fun setProxyMode(mode: String) {
        runAction {
            val newStatus = repo.setProxyMode(_state.value.status, mode)
            applyNewStatus(newStatus, reloadProxies = false)
        }
    }

    fun setAppMode(appMode: String) {
        runAction {
            val newStatus = repo.setSetting("APP_MODE", appMode)
            applyNewStatus(newStatus, reloadProxies = false)
        }
    }

    fun setWifiAutoSleep(enabled: Boolean) {
        runAction {
            val newStatus = repo.setSetting("WIFI_AUTO_SLEEP", if (enabled) "1" else "0")
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
        }
    }

    fun setRestoreOnBoot(enabled: Boolean) {
        runAction {
            val newStatus = repo.setSetting("RESTORE_ON_BOOT", if (enabled) "1" else "0")
            applyNewStatus(newStatus, reloadProxies = false)
        }
    }

    fun setBypassVpnApps(enabled: Boolean) {
        runAction {
            val newStatus = repo.setSetting("BYPASS_VPN_APPS", if (enabled) "1" else "0")
            applyNewStatus(newStatus, reloadProxies = false)
        }
    }

    fun loadSavedWifi() {
        if (_state.value.loadingSavedWifi) return
        viewModelScope.launch {
            _state.update { it.copy(loadingSavedWifi = true) }
            val saved = runCatching { repo.listSavedWifi() }.getOrDefault(emptyList())
            _state.update { it.copy(savedWifiList = saved, loadingSavedWifi = false) }
        }
    }

    fun updateWifiBypassList(ssids: List<String>) {
        runAction {
            val cleaned = ssids.map { it.trimEnd('\r') }.filter { it.isNotBlank() }.distinct()
            val wasEmpty = _state.value.wifiBypassList.isEmpty()
            var newStatus = repo.saveWifiBypassList(cleaned)
            var autoEnabled = false
            if (wasEmpty && cleaned.isNotEmpty() && !newStatus.wifiAutoSleep) {
                newStatus = repo.setSetting("WIFI_AUTO_SLEEP", "1")
                autoEnabled = true
            }
            _state.update { it.copy(wifiBypassList = cleaned) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage(
                if (autoEnabled) "已保存 ${cleaned.size} 个免代理 Wi-Fi 并开启自动休眠"
                else "已更新免代理 Wi-Fi 列表 (${cleaned.size} 个)"
            )
        }
    }

    fun switchProfile(profileId: String) {
        runAction {
            rules.protectDraft(state.value.status.activeProfile)
            val newStatus = repo.switchProfile(profileId)
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            val name = _state.value.profiles.firstOrNull { it.id == profileId }?.name ?: profileId
            showMessage("已切换配置：$name")
        }
    }

    fun importSubscription(name: String, url: String) {
        runAction {
            val (meta, newStatus) = repo.importFromUrl(name, url, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = false)
            showMessage("已导入订阅：${meta.name}")
        }
    }

    fun updateSubscription(profile: ProfileMeta) {
        runAction {
            rules.protectDraft(profile.id)
            val (updated, newStatus) = repo.updateUrlProfile(profile, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已更新订阅：${updated.name}")
        }
    }

    fun importLocalYaml(name: String, rawYaml: String) {
        runAction {
            val meta = repo.importFromLocalYaml(name, rawYaml, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            showMessage("已导入本地配置：${meta.name}")
        }
    }

    suspend fun loadProfileRaw(profileId: String): Result<String> {
        return try {
            Result.success(repo.readProfileRaw(profileId))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun saveEditedProfile(profile: ProfileMeta, original: String, rawYaml: String, done: (String?) -> Unit) {
        runAction {
            val newStatus = try {
                rules.protectDraft(profile.id)
                val latest = repo.readProfileRaw(profile.id)
                check(latest == original || latest == rawYaml) { "原文已变化，请先复制编辑内容后重新读取" }
                val current = repo.getStatus()
                val result = if (latest != rawYaml) repo.saveEditedYaml(profile, rawYaml, current, original)
                    else if (current.enabled && current.activeProfile == profile.id) repo.reload() else current
                if (result.activeProfile == profile.id) result.saveReceipt()
                result
            } catch (e: Exception) {
                done(e.message ?: "保存失败")
                throw e
            }
            done(null)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已保存并校验配置：${profile.name}")
        }
    }

    fun applyRules(profile: ProfileMeta) {
        runAction {
            val after = rules.apply(profile)
            applyNewStatus(after, reloadProxies = after.mihomoRunning)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
        }
    }

    fun deleteProfile(profile: ProfileMeta) {
        runAction {
            rules.protectDraft(profile.id)
            val newStatus = repo.deleteProfile(profile.id, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已删除配置：${profile.name}")
        }
    }

    fun syncFromClashMeta() {
        runAction {
            rules.state.value.draft?.profileId?.let(rules::protectDraft)
            val count = repo.syncFromClashMeta(_state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            showMessage(if (count > 0) "已从 Clash Meta 同步 $count 份配置" else "未找到可同步的 Clash Meta 配置")
        }
    }

    fun selectProxyNode(group: String, node: String) {
        val cur = state.value
        val status = cur.status
        if (!status.mihomoRunning || cur.switching != null || cur.busy || cur.loading || cur.backendError != null) return
        selectionJob = viewModelScope.launch {
            _state.update { it.copy(switching = group to node) }
            try {
                check(repo.api.selectProxy(status.apiPort, status.secret, group, node)) {
                    "内核拒绝切换，请检查策略组和节点"
                }
                if (state.value.switching != (group to node)) return@launch
                refreshProxiesInternal(status)
                check(state.value.proxyError == null && state.value.nodesMap[group]?.now == node) {
                    "未能确认切换结果，请刷新策略组"
                }
                showMessage("已切换至 $node")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage("切换失败 · ${e.message}")
            } finally {
                if (isActive) _state.update { it.copy(switching = null) }
            }
        }
    }

    fun testSingleNode(name: String) = measure(listOf(name))

    fun testCurrentGroup() {
        val cur = state.value
        measure(cur.proxyGroups.firstOrNull { it.name == cur.selectedGroupName }?.all.orEmpty())
    }

    fun testAll() = measure(state.value.nodesMap.values.filterNot { it.isGroup }.map { it.name })

    fun cancelTests() {
        speedJob?.cancel()
        speedJob = null
        _state.update { it.copy(testingGroup = false, testingNodes = emptySet(), orderDelays = emptyMap()) }
    }

    private fun measure(candidates: List<String>) {
        val cur = state.value
        val status = cur.status
        if (!status.mihomoRunning || cur.testingGroup || cur.busy || cur.backendError != null) return
        val names = candidates.distinct().filter { it !in listOf("DIRECT", "REJECT", "REJECT-DROP", "PASS") }
        if (names.isEmpty()) return showMessage("没有可测速的节点")
        speedJob = viewModelScope.launch {
            _state.update {
                it.copy(testingGroup = true, tested = 0, testCount = names.size,
                    orderDelays = it.nodesMap.mapValues { entry -> entry.value.delay })
            }
            try {
                coroutineScope {
                    val queue = names.iterator()
                    // Workers and iterator stay on Main. Only the HTTP calls switch to IO.
                    repeat(minOf(6, names.size)) {
                        launch {
                            while (queue.hasNext()) {
                                ensureActive()
                                val name = queue.next()
                                _state.update { it.copy(testingNodes = it.testingNodes + name) }
                                val ms = repo.api.testNodeDelay(status.apiPort, status.secret, name, cur.testUrl)
                                ensureActive()
                                _state.update { latest ->
                                    val info = latest.nodesMap[name]
                                    latest.copy(
                                        nodesMap = if (info == null) latest.nodesMap else
                                            latest.nodesMap + (name to info.copy(delay = ms)),
                                        testingNodes = latest.testingNodes - name,
                                        tested = latest.tested + 1
                                    )
                                }
                            }
                        }
                    }
                }
                if (names.size > 1) showMessage("测速结束 · ${names.size} 个节点")
            } finally {
                if (isActive) _state.update {
                    it.copy(testingGroup = false, testingNodes = emptySet(), orderDelays = emptyMap())
                }
            }
        }
    }

    fun loadInstalledAppsIfNeeded() {
        if (_state.value.installedApps.isNotEmpty() || _state.value.loadingApps) return
        viewModelScope.launch {
            _state.update { it.copy(loadingApps = true) }
            val apps = repo.loadInstalledApps()
            _state.update { it.copy(installedApps = apps, loadingApps = false) }
        }
    }

    fun updateAppList(kind: String, packages: Set<String>) {
        runAction {
            val newStatus = repo.savePackages(kind, packages)
            _state.update {
                if (kind == "whitelist") it.copy(whitelist = packages)
                else it.copy(blacklist = packages)
            }
            applyNewStatus(newStatus, reloadProxies = false)
            showMessage("已更新${if (kind == "whitelist") "白名单" else "黑名单"} (${packages.size} 个应用)")
        }
    }

    fun saveNativeList() {
        runAction {
            val status = native.save() ?: return@runAction
            applyNewStatus(status, reloadProxies = false)
            showMessage("已保存原生直通名单")
        }
    }

    fun loadLogs() {
        viewModelScope.launch {
            val txt = repo.getLogs()
            _state.update { it.copy(logs = txt) }
        }
    }

    fun watchConnections(visible: Boolean) {
        observeConnections = visible
        if (!visible) _state.update { it.copy(connections = null) }
    }

    fun closeConnection(id: String) {
        val cur = state.value
        if (cur.connections?.none { it.id == id } != false) return showMessage("连接已结束")
        viewModelScope.launch {
            try {
                repo.api.closeConnection(cur.status.apiPort, cur.status.secret, id)
                showMessage("已请求关闭连接")
            } catch (e: Exception) {
                showMessage(e.message ?: "关闭连接失败")
            }
        }
    }

    private fun resetRuntime() {
        fetchGeneration++
        selectionJob?.cancel()
        cancelTests()
        stopTrafficPolling()
        _state.update {
            it.copy(proxyGroups = emptyList(), nodesMap = emptyMap(), switching = null,
                proxyError = null, trafficError = null, traffic = TrafficStats(),
                samples = emptyList(), connections = null)
        }
    }

    private suspend fun applyNewStatus(newStatus: DaemonStatus, reloadProxies: Boolean) {
        val old = state.value.status
        val changed = old.activeProfile != newStatus.activeProfile
        val restarted = changed || old.mihomoPid != newStatus.mihomoPid ||
            old.mihomoRunning != newStatus.mihomoRunning || old.apiPort != newStatus.apiPort
        if (restarted || !newStatus.mihomoRunning) resetRuntime()
        val id = newStatus.activeProfile
        _state.update {
            it.copy(status = newStatus, lastSync = System.currentTimeMillis(), rootGranted = true, backendError = null,
                favorites = prefs.getStringSet("favorites_$id", emptySet()).orEmpty(),
                pinnedGroup = prefs.getString("pin_$id", "").orEmpty(),
                selectedGroupName = if (changed) "" else it.selectedGroupName)
        }
        TProxyTileService.requestSync(getApplication())
        if (newStatus.mihomoRunning) {
            startTrafficPolling()
            if (reloadProxies || restarted) {
                if (restarted) delay(250)
                refreshProxiesInternal(newStatus)
            }
        }
    }

    private fun runAction(serviceAction: String? = null, block: suspend () -> Unit) {
        if (state.value.busy || state.value.loading) return
        if (state.value.backendError != null || !state.value.rootGranted) return showMessage("请先重新连接 Root 模块")
        viewModelScope.launch {
            _state.update { it.copy(busy = true, serviceAction = serviceAction) }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showMessage(e.message ?: "操作失败")
                runCatching { applyNewStatus(repo.getStatus(), reloadProxies = true) }
                    .onFailure { offline(it.message ?: "无法连接 Root 模块", true) }
            } finally {
                _state.update { it.copy(busy = false, serviceAction = null) }
            }
        }
    }

    fun onForegroundChanged(inForeground: Boolean) {
        foreground = inForeground
        monitorJob?.cancel()
        if (!inForeground) {
            stopTrafficPolling()
            return
        }
        refreshAll()
        monitorJob = viewModelScope.launch {
            while (isActive) {
                delay(10_000)
                val before = _state.value
                if (!before.rootGranted || before.loading || before.busy) continue
                val latest = runCatching { repo.getStatus() }.getOrNull()
                val current = _state.value
                if (!foreground || current.busy || current.loading || current.status != before.status) continue
                if (latest == null) {
                    offline("暂时无法读取模块状态", true)
                } else if (latest != current.status || current.backendError != null) {
                    applyNewStatus(latest, reloadProxies = true)
                } else {
                    _state.update { it.copy(lastSync = System.currentTimeMillis()) }
                }
            }
        }
    }

    private fun startTrafficPolling() {
        if (!foreground) return
        if (trafficJob?.isActive == true) return
        prevUpTotal = 0L
        prevDownTotal = 0L
        prevTrafficTs = 0L
        _state.update { it.copy(samples = emptyList(), connections = null) }
        trafficJob = viewModelScope.launch {
            while (isActive) {
                val st = _state.value.status
                if (!st.mihomoRunning) break
                try {
                    val details = observeConnections
                    val snapshot = repo.api.connections(st.apiPort, st.secret, details)
                    val snap = snapshot.totals
                    val now = android.os.SystemClock.elapsedRealtime()
                    var upSpeed = 0L
                    var downSpeed = 0L
                    if (prevTrafficTs > 0 && now > prevTrafficTs) {
                        val dtSec = (now - prevTrafficTs) / 1000.0
                        if (dtSec > 0.2 && snap.upTotal >= prevUpTotal && snap.downTotal >= prevDownTotal) {
                            upSpeed = ((snap.upTotal - prevUpTotal) / dtSec).toLong()
                            downSpeed = ((snap.downTotal - prevDownTotal) / dtSec).toLong()
                        }
                    }
                    prevUpTotal = snap.upTotal
                    prevDownTotal = snap.downTotal
                    prevTrafficTs = now
                    val sample = snap.copy(upSpeed = upSpeed, downSpeed = downSpeed)
                    _state.update {
                        it.copy(traffic = sample, samples = (it.samples + sample).takeLast(48), trafficError = null,
                            connections = if (details && observeConnections) stableConnections(it.connections, snapshot.items) else null)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(trafficError = e.message ?: "无法读取流量", connections = null) }
                }
                delay(1500)
            }
        }
    }

    private fun stopTrafficPolling() {
        trafficJob?.cancel()
        trafficJob = null
    }

    override fun onCleared() {
        super.onCleared()
        stopTrafficPolling()
    }
}
