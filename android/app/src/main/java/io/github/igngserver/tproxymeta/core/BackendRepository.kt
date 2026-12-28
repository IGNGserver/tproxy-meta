package io.github.igngserver.tproxymeta.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class BackendRepository(private val context: Context) {

    val api = MihomoApi()

    suspend fun checkRoot(): Boolean = RootShell.checkRoot()

    suspend fun getStatus(): DaemonStatus {
        val res = RootShell.ctl("status")
        if (!res.isSuccess || res.stdout.isBlank()) {
            throw IllegalStateException(res.stderr.ifBlank { "无法读取后端状态（请确认已授予 Root 且模块已启用）" })
        }
        return parseStatus(res.stdout.trim())
    }

    suspend fun start(): DaemonStatus = parseCtlStatus(RootShell.ctl("start"))
    suspend fun forceStart(): DaemonStatus = parseCtlStatus(RootShell.ctl("force-start"))
    suspend fun resumeWifi(): DaemonStatus = parseCtlStatus(RootShell.ctl("resume-wifi"))
    suspend fun stop(): DaemonStatus = parseCtlStatus(RootShell.ctl("stop"))
    suspend fun toggle(): DaemonStatus = parseCtlStatus(RootShell.ctl("toggle"))
    suspend fun reload(): DaemonStatus = parseCtlStatus(RootShell.ctl("reload"))

    suspend fun setSetting(key: String, value: String): DaemonStatus =
        parseCtlStatus(RootShell.ctl("set", key, value))

    suspend fun setProxyMode(status: DaemonStatus, mode: String): DaemonStatus {
        if (status.mihomoRunning) {
            check(api.setMode(status.apiPort, status.secret, mode)) { "内核拒绝切换模式，已保留原设置" }
        }
        return setSetting("PROXY_MODE", mode)
    }

    suspend fun switchProfile(profileId: String): DaemonStatus =
        parseCtlStatus(RootShell.ctl("switch-profile", profileId))

    suspend fun listProfiles(): List<ProfileMeta> {
        val res = RootShell.ctl("get-profiles")
        check(res.isSuccess && res.stdout.isNotBlank()) { "读取配置列表失败" }
        return parseProfiles(res.stdout.trim())
    }

    private suspend fun saveProfilesList(list: List<ProfileMeta>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("name", p.name)
                    put("sourceType", p.sourceType)
                    put("url", p.url)
                    put("updatedAt", p.updatedAt)
                    put("upload", p.upload)
                    put("download", p.download)
                    put("total", p.total)
                    put("expire", p.expire)
                }
            )
        }
        val res = RootShell.ctl("save-profiles", stdin = arr.toString(2))
        if (!res.isSuccess) throw IllegalStateException("保存配置列表失败: ${res.stderr}")
    }

    suspend fun readProfileRaw(profileId: String): String {
        val res = RootShell.ctl("read-profile", profileId, "raw")
        if (!res.isSuccess) throw IllegalStateException("读取配置文件失败: ${res.stderr}")
        return res.stdout
    }

    suspend fun importFromUrl(
        nameInput: String,
        url: String,
        status: DaemonStatus
    ): Pair<ProfileMeta, DaemonStatus> {
        val dl = api.downloadSubscription(url.trim(), status.mixedPort, status.mihomoRunning)
        val id = "sub_" + UUID.randomUUID().toString().take(8)
        val finalName = nameInput.trim().ifEmpty { dl.suggestedName ?: "订阅配置" }
        writeAndValidateProfile(id, dl.yaml, status)

        val meta = ProfileMeta(
            id = id,
            name = finalName,
            sourceType = "url",
            url = url.trim(),
            updatedAt = System.currentTimeMillis(),
            upload = dl.upload,
            download = dl.download,
            total = dl.total,
            expire = dl.expire
        )
        val list = listProfiles().toMutableList()
        list.add(meta)
        saveProfilesList(list)
        return meta to getStatus()
    }

    suspend fun updateUrlProfile(
        profile: ProfileMeta,
        status: DaemonStatus
    ): Pair<ProfileMeta, DaemonStatus> {
        if (profile.url.isBlank()) throw IllegalStateException("该配置没有订阅链接")
        val dl = api.downloadSubscription(profile.url, status.mixedPort, status.mihomoRunning)
        writeAndValidateProfile(profile.id, dl.yaml, status)

        val updated = profile.copy(
            updatedAt = System.currentTimeMillis(),
            upload = if (dl.total > 0) dl.upload else profile.upload,
            download = if (dl.total > 0) dl.download else profile.download,
            total = if (dl.total > 0) dl.total else profile.total,
            expire = if (dl.expire > 0) dl.expire else profile.expire
        )
        val list = listProfiles().map { if (it.id == profile.id) updated else it }
        saveProfilesList(list)

        val newStatus = if (status.activeProfile == profile.id && status.enabled) {
            reload()
        } else {
            getStatus()
        }
        return updated to newStatus
    }

    suspend fun importFromLocalYaml(
        name: String,
        rawYaml: String,
        status: DaemonStatus
    ): ProfileMeta {
        val id = "loc_" + UUID.randomUUID().toString().take(8)
        writeAndValidateProfile(id, rawYaml, status)
        val meta = ProfileMeta(
            id = id,
            name = name.trim().ifEmpty { "本地配置" },
            sourceType = "local",
            updatedAt = System.currentTimeMillis()
        )
        val list = listProfiles().toMutableList()
        list.add(meta)
        saveProfilesList(list)
        return meta
    }

    suspend fun saveEditedYaml(
        profile: ProfileMeta,
        rawYaml: String,
        status: DaemonStatus,
        expectedRaw: String
    ): DaemonStatus {
        writeAndValidateProfile(profile.id, rawYaml, status, expectedRaw)
        val list = listProfiles().map {
            if (it.id == profile.id) it.copy(updatedAt = System.currentTimeMillis()) else it
        }
        saveProfilesList(list)
        return if (status.activeProfile == profile.id && status.enabled) reload() else getStatus()
    }

    suspend fun deleteProfile(profileId: String, status: DaemonStatus): DaemonStatus {
        val original = listProfiles()
        val list = original.filterNot { it.id == profileId }
        if (list.isEmpty()) throw IllegalStateException("至少保留一个配置文件")
        if (status.activeProfile == profileId) switchProfile(list.first().id)
        saveProfilesList(list)
        val result = RootShell.ctl("delete-profile", profileId)
        if (!result.isSuccess) {
            saveProfilesList(original)
            error(result.stderr.ifBlank { "删除配置失败" })
        }
        return getStatus()
    }

    suspend fun syncFromClashMeta(status: DaemonStatus): Int {
        val uuidsRes = RootShell.ctl("list-cmfa")
        if (!uuidsRes.isSuccess) return 0
        val uuids = uuidsRes.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (uuids.isEmpty()) return 0

        val existing = listProfiles().toMutableList()
        var importedCount = 0
        for (uuid in uuids) {
            val id = "cmfa_${uuid.take(8)}"
            val yamlRes = RootShell.ctl("read-cmfa", uuid)
            if (!yamlRes.isSuccess || yamlRes.stdout.isBlank()) continue
            writeAndValidateProfile(id, yamlRes.stdout, status)
            val idx = existing.indexOfFirst { it.id == id }
            val meta = ProfileMeta(
                id = id,
                name = if (idx >= 0) existing[idx].name else "ClashMeta-${uuid.take(6)}",
                sourceType = "local",
                updatedAt = System.currentTimeMillis()
            )
            if (idx >= 0) existing[idx] = meta else existing.add(meta)
            importedCount++
        }
        if (importedCount > 0) saveProfilesList(existing)
        return importedCount
    }

    private suspend fun writeAndValidateProfile(
        id: String,
        rawYaml: String,
        status: DaemonStatus,
        expectedRaw: String? = null
    ) {
        val compiled = withContext(Dispatchers.Default) {
            ConfigCompiler.compileForTproxy(
                rawYaml = rawYaml,
                secret = status.secret,
                proxyMode = status.proxyMode,
                tproxyPort = status.tproxyPort,
                mixedPort = status.mixedPort,
                apiPort = status.apiPort
            )
        }
        val stage = "stage_" + UUID.randomUUID().toString()
        try {
            for ((kind, data) in listOf("raw" to rawYaml, "runtime" to compiled)) {
                val res = RootShell.ctl("write-profile", stage, kind, stdin = data)
                check(res.isSuccess) { res.stderr.ifBlank { "暂存配置失败" } }
            }
            // Compilation and the two stage writes can take seconds. Recheck the editor's
            // baseline as late as the existing ctl interface permits, before replacing the file.
            if (expectedRaw != null) {
                check(readProfileRaw(id) == expectedRaw) { "原配置已变化，请复制草稿后重新读取" }
            }
            val result = RootShell.ctl("commit-profile", id, stage)
            check(result.isSuccess) {
                val detail = (result.stdout + "\n" + result.stderr).lineSequence()
                    .filter { it.isNotBlank() }.toList().takeLast(3).joinToString("\n")
                "Mihomo 配置校验或保存失败\n$detail"
            }
        } catch (e: Exception) {
            RootShell.ctl("delete-profile", stage)
            throw e
        }
    }

    suspend fun getPackages(kind: String): Set<String> {
        val res = RootShell.ctl("get-packages", kind)
        if (!res.isSuccess) return emptySet()
        return res.stdout.lines()
            .map { it.substringBefore("#").trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    suspend fun savePackages(kind: String, packages: Set<String>): DaemonStatus {
        val content = packages.sorted().joinToString("\n") + "\n"
        return parseCtlStatus(RootShell.ctl("set-packages", kind, stdin = content))
    }

    suspend fun getWifiBypassList(): List<String> {
        val res = RootShell.ctl("get-wifi-bypass")
        if (!res.isSuccess) return emptyList()
        return res.stdout.lines()
            .filter { line ->
                val trimmed = line.trim()
                trimmed.isNotEmpty() && !trimmed.startsWith("#")
            }
            .map { it.trimEnd('\r') }
            .distinct()
    }

    suspend fun saveWifiBypassList(ssids: List<String>): DaemonStatus {
        val cleaned = ssids.map { it.trimEnd('\r') }.filter { it.isNotBlank() }.distinct()
        val content = if (cleaned.isEmpty()) "" else cleaned.joinToString("\n") + "\n"
        return parseCtlStatus(RootShell.ctl("set-wifi-bypass", stdin = content))
    }

    suspend fun listSavedWifi(): List<String> {
        val res = RootShell.ctl("list-saved-wifi")
        if (!res.isSuccess) return emptyList()
        return res.stdout.lines()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() }
            .distinct()
    }

    suspend fun getLogs(): String {
        val res = RootShell.ctl("logs")
        return if (res.isSuccess) res.stdout else res.stderr
    }

    suspend fun loadInstalledApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        apps.mapNotNull { info ->
            if (info.packageName == context.packageName) return@mapNotNull null
            val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            val label = try {
                pm.getApplicationLabel(info).toString()
            } catch (_: Throwable) {
                info.packageName
            }
            val icon = try {
                pm.getApplicationIcon(info)
            } catch (_: Throwable) {
                null
            }
            InstalledAppInfo(
                packageName = info.packageName,
                label = label,
                isSystem = isSys,
                uid = info.uid,
                icon = icon
            )
        }.sortedBy { it.label.lowercase() }
    }

    private fun parseCtlStatus(res: ExecResult): DaemonStatus {
        val line = res.stdout.lines().lastOrNull { it.trim().startsWith("{") }
        val status = line?.let { parseStatus(it.trim()) }
        if (!res.isSuccess) {
            error(res.stderr.trim().ifBlank { status?.lastError.orEmpty().ifBlank { "操作失败 (exit=${res.exitCode})" } })
        }
        return checkNotNull(status) { "未收到后端状态" }
    }

    private fun parseStatus(jsonStr: String): DaemonStatus {
        val j = JSONObject(jsonStr)
        return DaemonStatus(
            enabled = j.optBoolean("enabled", false),
            runtimeState = j.optString("runtimeState", "stopped"),
            mihomoRunning = j.optBoolean("mihomoRunning", false),
            mihomoPid = j.optString("mihomoPid", ""),
            daemonRunning = j.optBoolean("daemonRunning", false),
            rulesIntact = j.optBoolean("rulesIntact", false),
            activeProfile = j.optString("activeProfile", ""),
            proxyMode = j.optString("proxyMode", "rule"),
            appMode = j.optString("appMode", "all"),
            wifiAutoSleep = j.optBoolean("wifiAutoSleep", false),
            currentWifiSsid = j.optString("currentWifiSsid", ""),
            onBypassWifi = j.optBoolean("onBypassWifi", false),
            wifiBypassCount = j.optInt("wifiBypassCount", 0),
            restoreOnBoot = j.optBoolean("restoreOnBoot", true),
            bypassVpnApps = j.optBoolean("bypassVpnApps", true),
            vpnBypassCount = j.optInt("vpnBypassCount", 0),
            whitelistCount = j.optInt("whitelistCount", 0),
            blacklistCount = j.optInt("blacklistCount", 0),
            secret = j.optString("secret", ""),
            apiPort = j.optInt("apiPort", 19093),
            mixedPort = j.optInt("mixedPort", 7890),
            tproxyPort = j.optInt("tproxyPort", 7893),
            lastError = j.optString("lastError", "")
        )
    }

    private fun parseProfiles(jsonStr: String): List<ProfileMeta> {
        val arr = JSONArray(jsonStr)
        val list = mutableListOf<ProfileMeta>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                ProfileMeta(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    sourceType = o.optString("sourceType", "local"),
                    url = o.optString("url", ""),
                    updatedAt = o.optLong("updatedAt", 0L),
                    upload = o.optLong("upload", 0L),
                    download = o.optLong("download", 0L),
                    total = o.optLong("total", 0L),
                    expire = o.optLong("expire", 0L)
                )
            )
        }
        return list
    }
}
