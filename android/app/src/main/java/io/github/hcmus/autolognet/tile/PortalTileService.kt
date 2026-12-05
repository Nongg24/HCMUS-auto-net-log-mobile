package io.github.hcmus.autolognet.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.hcmus.autolognet.R
import io.github.hcmus.autolognet.service.AppContainer
import io.github.hcmus.autolognet.state.BadgeColor
import io.github.hcmus.autolognet.state.TriggerSource
import io.github.hcmus.autolognet.state.UiSnapshot
import io.github.hcmus.autolognet.ui.MainActivity
import java.util.concurrent.Executors

class PortalTileService : TileService() {

    private val executor = Executors.newSingleThreadExecutor()

    override fun onStartListening() {
        super.onStartListening()
        val snapshot = AppContainer.controller(this).state.value
        applySnapshotToTile(snapshot)
    }

    override fun onClick() {
        super.onClick()
        val controller = AppContainer.controller(this)
        val cm = getSystemService(ConnectivityManager::class.java)

        qsTile?.let { tile ->
            tile.state = Tile.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) {
                tile.subtitle = "Đang kiểm tra..."
            }
            tile.updateTile()
        }

        executor.execute {
            val wifi = AppContainer.resolveCurrentWifiContext(cm)
            controller.evaluate(wifi, TriggerSource.TILE)
            val snap = controller.state.value
            applySnapshotToTile(snap)

            if (snap.openAppRequired) {
                openMainActivity()
            }
        }
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun applySnapshotToTile(snapshot: UiSnapshot) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_wifi_status)
        tile.label = getString(R.string.app_name)
        tile.state = when (snapshot.badge) {
            BadgeColor.GREEN -> Tile.STATE_ACTIVE
            BadgeColor.AMBER, BadgeColor.GRAY -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = snapshot.headline
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openMainActivity() {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pending = PendingIntent.getActivity(
                this,
                10,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
