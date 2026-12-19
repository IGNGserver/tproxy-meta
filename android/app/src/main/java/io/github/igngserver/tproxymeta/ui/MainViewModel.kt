package io.github.igngserver.tproxymeta.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.igngserver.tproxymeta.core.*
import io.github.igngserver.tproxymeta.tile.TProxyTileService
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
    val rootGranted: Boolean = true,
    val status: DaemonStatus = DaemonStatus(),
    val profiles: List<ProfileMeta> = emptyList(),
    val proxyGroups: List<ProxyGroupInfo> = emptyList(),
    val nodesMap: Map<String, ProxyNodeInfo> = emptyMap(),
    val selectedGroupName: String = "",
    val testingGroup: Boolean = false,
    val testingNodes: Set<String> = emptySet(),
    val sortNodesByDelay: Boolean = false,
    val traffic: TrafficStats = TrafficStats(),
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

    private val _state = MutableStateFlow(
        UiState(
            testUrl = prefs.getString("test_url", "https://www.gstatic.com/generate_204")
                ?: "https://www.gstatic.com/generate_204"
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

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

    fun toggleSortNodes() {
        _state.update { it.copy(sortNodesByDelay = !it.sortNodesByDelay) }
    }

    fun selectGroupTab(groupName: String) {
        _state.update { it.copy(selectedGroupName = groupName) }
    }

    fun refreshAll() {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(loading = true) }
            val hasRoot = repo.checkRoot()
            if (!hasRoot) {
                _state.update { it.copy(loading = false, rootGranted = false) }
                stopTrafficPolling()
                return@launch
            }
            try {
                val status = repo.getStatus()
                val profiles = repo.listProfiles()
                val wl = repo.getPackages("whitelist")
                val bl = repo.getPackages("blacklist")
                val wifiBypass = repo.getWifiBypassList()
                _state.update {
                    it.copy(
                        loading = false,
                        rootGranted = true,
                        status = status,
                        profiles = profiles,
                        whitelist = wl,
                        blacklist = bl,
                        wifiBypassList = wifiBypass
                    )
                }
                if (status.mihomoRunning) {
                    refreshProxiesInternal(status)
                    startTrafficPolling()
                } else {
                    stopTrafficPolling()
                    _state.update { it.copy(proxyGroups = emptyList(), nodesMap = emptyMap(), traffic = TrafficStats()) }
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(loading = false, rootGranted = true, message = t.message ?: "刷新失败")
                }
            }
        }
    }

    fun refreshProxies() {
        viewModelScope.launch {
            val status = _state.value.status
            if (!status.mihomoRunning) return@launch
            refreshProxiesInternal(status)
        }
    }

    private suspend fun refreshProxiesInternal(status: DaemonStatus) {
        try {
            val (groups, map) = repo.api.getProxies(status.apiPort, status.secret)
            _state.update { cur ->
                val validSelected = if (groups.any { it.name == cur.selectedGroupName }) {
                    cur.selectedGroupName
                } else {
                    groups.firstOrNull()?.name ?: ""
                }
                cur.copy(
                    proxyGroups = groups,
                    nodesMap = map,
                    selectedGroupName = validSelected
                )
            }
        } catch (_: Throwable) {
        }
    }

    fun toggleProxy() {
        runAction {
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
        runAction {
            val newStatus = repo.forceStart()
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已在当前 Wi-Fi 临时开启，离开该 Wi-Fi 后自动恢复休眠设置")
        }
    }

    fun resumeWifiSleep() {
        runAction {
            applyNewStatus(repo.resumeWifi(), reloadProxies = false)
        }
    }

    fun reloadCore() {
        runAction {
            val newStatus = repo.reload()
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已重载内核与规则")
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
            _state.update { it.copy(profiles = profiles, status = newStatus) }
            showMessage("已导入订阅：${meta.name}")
        }
    }

    fun updateSubscription(profile: ProfileMeta) {
        runAction {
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

    fun saveEditedProfile(profile: ProfileMeta, rawYaml: String) {
        runAction {
            val newStatus = repo.saveEditedYaml(profile, rawYaml, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已保存并校验配置：${profile.name}")
        }
    }

    fun deleteProfile(profile: ProfileMeta) {
        runAction {
            val newStatus = repo.deleteProfile(profile.id, _state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            applyNewStatus(newStatus, reloadProxies = newStatus.mihomoRunning)
            showMessage("已删除配置：${profile.name}")
        }
    }

    fun syncFromClashMeta() {
        runAction {
            val count = repo.syncFromClashMeta(_state.value.status)
            val profiles = repo.listProfiles()
            _state.update { it.copy(profiles = profiles) }
            showMessage(if (count > 0) "已从 Clash Meta 同步 $count 份配置" else "未找到可同步的 Clash Meta 配置")
        }
    }

    fun selectProxyNode(groupName: String, nodeName: String) {
        viewModelScope.launch {
            val status = _state.value.status
            if (!status.mihomoRunning) return@launch
            try {
                val ok = repo.api.selectProxy(status.apiPort, status.secret, groupName, nodeName)
                if (ok) {
                    _state.update { cur ->
                        val updatedGroups = cur.proxyGroups.map {
                            if (it.name == groupName) it.copy(now = nodeName) else it
                        }
                        cur.copy(proxyGroups = updatedGroups)
                    }
                    refreshProxiesInternal(status)
                } else {
                    showMessage("该策略组不支持手动切换节点")
                }
            } catch (t: Throwable) {
                showMessage("切换失败：${t.message}")
            }
        }
    }

    fun testSingleNode(nodeName: String) {
        viewModelScope.launch {
            val status = _state.value.status
            if (!status.mihomoRunning) return@launch
            _state.update { it.copy(testingNodes = it.testingNodes + nodeName) }
            val delay = repo.api.testNodeDelay(status.apiPort, status.secret, nodeName, _state.value.testUrl)
            _state.update { cur ->
                val updatedMap = cur.nodesMap.toMutableMap()
                updatedMap[nodeName]?.let { updatedMap[nodeName] = it.copy(delay = delay) }
                cur.copy(nodesMap = updatedMap, testingNodes = cur.testingNodes - nodeName)
            }
        }
    }

    fun testCurrentGroup() {
        viewModelScope.launch {
            val cur = _state.value
            val status = cur.status
            if (!status.mihomoRunning) return@launch
            val group = cur.proxyGroups.firstOrNull { it.name == cur.selectedGroupName } ?: return@launch
            _state.update { it.copy(testingGroup = true) }
            try {
                val groupDelays = repo.api.testGroupDelay(status.apiPort, status.secret, group.name, cur.testUrl)
                val finalMap = _state.value.nodesMap.toMutableMap()
                if (groupDelays.isNotEmpty()) {
                    for ((k, d) in groupDelays) {
                        finalMap[k]?.let { finalMap[k] = it.copy(delay = d) }
                    }
                    // Mark nodes in group not returned by mihomo as timeout
                    for (nodeName in group.all) {
                        if (nodeName !in groupDelays && nodeName != "DIRECT" && nodeName != "REJECT") {
                            finalMap[nodeName]?.let { finalMap[nodeName] = it.copy(delay = -1) }
                        }
                    }
                } else {
                    // Fallback: parallel per-node test in small batches
                    val chunks = group.all.chunked(8)
                    for (chunk in chunks) {
                        val results = coroutineScope {
                            chunk.map { n ->
                                async { n to repo.api.testNodeDelay(status.apiPort, status.secret, n, cur.testUrl) }
                            }.awaitAll()
                        }
                        for ((n, d) in results) {
                            finalMap[n]?.let { finalMap[n] = it.copy(delay = d) }
                        }
                    }
                }
                _state.update { it.copy(nodesMap = finalMap, testingGroup = false) }
            } catch (t: Throwable) {
                _state.update { it.copy(testingGroup = false, message = "测速失败：${t.message}") }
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

    fun loadLogs() {
        viewModelScope.launch {
            val txt = repo.getLogs()
            _state.update { it.copy(logs = txt) }
        }
    }

    private suspend fun applyNewStatus(newStatus: DaemonStatus, reloadProxies: Boolean) {
        _state.update { it.copy(status = newStatus) }
        TProxyTileService.requestSync(getApplication())
        if (newStatus.mihomoRunning) {
            if (reloadProxies) {
                delay(250)
                refreshProxiesInternal(newStatus)
            }
            startTrafficPolling()
        } else {
            stopTrafficPolling()
            _state.update { it.copy(proxyGroups = emptyList(), nodesMap = emptyMap(), traffic = TrafficStats()) }
        }
    }

    private fun runAction(block: suspend () -> Unit) {
        if (_state.value.busy || _state.value.loading) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                block()
            } catch (t: Throwable) {
                _state.update { it.copy(message = t.message ?: "操作失败") }
                runCatching { applyNewStatus(repo.getStatus(), reloadProxies = true) }
            } finally {
                _state.update { it.copy(busy = false) }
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
                val latest = runCatching { repo.getStatus() }.getOrNull() ?: continue
                val current = _state.value
                if (!foreground || current.busy || current.loading || current.status != before.status) continue
                if (latest != current.status) {
                    applyNewStatus(latest, reloadProxies = latest.mihomoPid != current.status.mihomoPid)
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
        trafficJob = viewModelScope.launch {
            while (isActive) {
                val st = _state.value.status
                if (!st.mihomoRunning) break
                try {
                    val snap = repo.api.getConnectionsSummary(st.apiPort, st.secret)
                    val now = System.currentTimeMillis()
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
                    _state.update {
                        it.copy(
                            traffic = snap.copy(upSpeed = upSpeed, downSpeed = downSpeed)
                        )
                    }
                } catch (_: Throwable) {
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
