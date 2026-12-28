package io.github.igngserver.tproxymeta.core

import android.graphics.drawable.Drawable

data class DaemonStatus(
    val enabled: Boolean = false,
    val runtimeState: String = "stopped", // active | sleep_wifi | stopped | error
    val mihomoRunning: Boolean = false,
    val mihomoPid: String = "",
    val daemonRunning: Boolean = false,
    val rulesIntact: Boolean = false,
    val activeProfile: String = "",
    val proxyMode: String = "rule",       // rule | global | direct
    val appMode: String = "all",          // all | blacklist | whitelist
    val wifiAutoSleep: Boolean = false,
    val currentWifiSsid: String = "",
    val onBypassWifi: Boolean = false,
    val wifiBypassCount: Int = 0,
    val restoreOnBoot: Boolean = true,
    val bypassVpnApps: Boolean = true,
    val vpnBypassCount: Int = 0,
    val whitelistCount: Int = 0,
    val blacklistCount: Int = 0,
    val secret: String = "",
    val apiPort: Int = 19093,
    val mixedPort: Int = 7890,
    val tproxyPort: Int = 7893,
    val lastError: String = "",
    val protocol: Int = 1,
    val phase: String = runtimeState,
    val listenersReady: Boolean? = null,
    val takeoverActive: Boolean? = null,
    val transport: String = "unknown",
    val validated: Boolean? = null,
    val ipv6Mode: String = "fallback",
    val dnsMode: String = "unknown",
    val failurePolicy: String = "direct",
    val wifiSleepMode: String = "deep",
    val nativeCount: Int = 0
) {
    override fun toString() = "DaemonStatus(phase=$phase, rulesIntact=$rulesIntact)"
}

// Separate from InstalledAppInfo, whose package name is a UI list key.
data class AppIdentity(val userId: Int, val uid: Int, val packages: Set<String>) {
    fun entry(packageName: String): String {
        require(packageName in packages)
        return if (userId == 0) packageName else "$packageName@$userId"
    }
}

data class NetworkDiagnostics(
    val phase: String,
    val coreAlive: Boolean,
    val listenersReady: Boolean,
    val rulesIntact: Boolean,
    val takeoverActive: Boolean,
    val guardAttached: Boolean,
    val flowTracking: Boolean,
    val transport: String,
    val validated: Boolean?,
    val vpnObserved: Boolean?,
    val dnsMode: String,
    val ipv6Mode: String,
    val ipv4Route: String,
    val ipv6Route: String,
    val iptablesBackend: String,
    val fwmark: String,
    val priority: Int,
    val table: Int,
    val coreAt: Long,
    val reloadAt: Long,
    val networkAt: Long,
    val rulesAt: Long,
    val ipv4ReturnHits: Long?,
    val natReturnHits: Long?,
    val ipv6ReturnHits: Long?
)

data class CorePaths(val direct: Int, val forwarded: Int, val unknown: Int)

data class ProfileMeta(
    val id: String,
    val name: String,
    val sourceType: String, // url | local | builtin
    val url: String = "",
    val updatedAt: Long = 0L,
    val upload: Long = 0L,
    val download: Long = 0L,
    val total: Long = 0L,
    val expire: Long = 0L
)

data class ProxyNodeInfo(
    val name: String,
    val type: String,
    val delay: Int? = null, // null = untested, -1 = failed, -2 = timeout, >0 = ms
    val isGroup: Boolean = false,
    val now: String? = null,
    val all: List<String> = emptyList()
)

data class ProxyGroupInfo(
    val name: String,
    val type: String,
    val now: String,
    val all: List<String>
)

data class TrafficStats(
    val upSpeed: Long = 0L,
    val downSpeed: Long = 0L,
    val upTotal: Long = 0L,
    val downTotal: Long = 0L,
    val connectionsCount: Int = 0
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
    val uid: Int,
    val icon: Drawable? = null
)

data class SubDownloadResult(
    val yaml: String,
    val suggestedName: String?,
    val upload: Long = 0L,
    val download: Long = 0L,
    val total: Long = 0L,
    val expire: Long = 0L
)

data class ConnectionInfo(
    val id: String,
    val host: String,
    val source: String,
    val destination: String,
    val port: String,
    val network: String,
    val chains: List<String>,
    val rule: String,
    val payload: String,
    val upload: Long,
    val download: Long
) {
    val target get() = host.ifBlank { destination }
}

data class ConnectionsSnapshot(val totals: TrafficStats, val items: List<ConnectionInfo>)
