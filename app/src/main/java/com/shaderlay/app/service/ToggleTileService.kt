package com.shaderlay.app.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.shaderlay.app.core.Session
import com.shaderlay.app.ui.ProjectionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Quick Settings tile that turns the overlay on and off. */
class ToggleTileService : TileService() {
    private var watching: Job? = null

    /** While the panel is open, the tile follows the real state as it starts and stops. */
    override fun onStartListening() {
        watching?.cancel()
        watching = CoroutineScope(Dispatchers.Main.immediate).launch {
            Session.state.map { it.running || it.starting }.distinctUntilChanged().collect { on ->
                qsTile?.let {
                    it.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    it.updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        watching?.cancel()
        watching = null
    }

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
    }
}
