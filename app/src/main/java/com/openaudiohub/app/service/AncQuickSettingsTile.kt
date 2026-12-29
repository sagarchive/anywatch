package com.openaudiohub.app.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.openaudiohub.app.data.AncMode

/**
 * Android Quick Settings Tile for one-tap ANC -> Ambient -> Off cycling from the shade.
 */
class AncQuickSettingsTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val next = QuickTileStateBus.cycleAncMode()
        QuickTileStateBus.onAncModeRequested?.invoke(next)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val mode = QuickTileStateBus.currentAncMode
        tile.label = "ANC: ${mode.label}"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = QuickTileStateBus.deviceName
        }
        tile.state = when (mode) {
            AncMode.ANC_ON, AncMode.TRANSPARENCY -> Tile.STATE_ACTIVE
            AncMode.OFF -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
