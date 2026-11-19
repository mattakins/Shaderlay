package com.shaderlay.app.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.shaderlay.app.ui.ProjectionActivity

/** Quick Settings tile that turns the overlay on and off. */
class ToggleTileService : TileService() {
    override fun onStartListening() = refresh()

    override fun onClick() {
        if (CaptureService.running) {
            CaptureService.stop(this)
        } else {
            val intent = Intent(this, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE),
                )
            } else {
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
        qsTile?.let {
            it.state = if (CaptureService.running) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
            it.updateTile()
        }
    }

    private fun refresh() {
        qsTile?.let {
            it.state = if (CaptureService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            it.updateTile()
        }
    }
}
