package io.github.igngserver.tproxymeta.tile

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.igngserver.tproxymeta.core.BackendRepository
import io.github.igngserver.tproxymeta.core.DaemonStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class TProxyTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repo: BackendRepository
    private val toggling = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        repo = BackendRepository(applicationContext)
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (!toggling.compareAndSet(false, true)) return
        scope.launch {
            try {
                // Optimistic visual feedback
                qsTile?.apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = if (state == Tile.STATE_ACTIVE) "正在关闭..." else "正在开启..."
                    }
                    updateTile()
                }
                val status = repo.toggle()
                val profileName = resolveProfileName(status.activeProfile)
                applyTileState(status, profileName)
            } catch (_: Throwable) {
                refreshTile()
            } finally {
                toggling.set(false)
            }
        }
    }

    private fun refreshTile() {
        scope.launch {
            try {
                val status = repo.getStatus()
                val profileName = resolveProfileName(status.activeProfile)
                applyTileState(status, profileName)
            } catch (_: Throwable) {
                qsTile?.apply {
                    label = "TProxy Meta"
                    state = Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        subtitle = "需 Root 授权"
                    }
                    updateTile()
                }
            }
        }
    }

    private suspend fun resolveProfileName(profileId: String): String {
        if (profileId.isBlank()) return ""
        return try {
            repo.listProfiles().firstOrNull { it.id == profileId }?.name ?: profileId
        } catch (_: Throwable) {
            profileId
        }
    }

    private fun applyTileState(status: DaemonStatus, profileName: String) {
        val tile = qsTile ?: return
        tile.label = "TProxy Meta"
        tile.state = when {
            !status.enabled -> Tile.STATE_INACTIVE
            status.runtimeState == "error" -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !status.enabled -> "已关闭"
                status.runtimeState == "sleep_wifi" -> "Wi-Fi 休眠"
                status.runtimeState == "active" -> if (profileName.isNotEmpty()) "$profileName · 运行中" else "运行中"
                status.runtimeState == "error" -> "启动异常"
                else -> "开启中"
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }

    companion object {
        fun requestSync(context: Context) {
            try {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, TProxyTileService::class.java)
                )
            } catch (_: Throwable) {
            }
        }
    }
}
