package app.pact.enforce

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.pact.PactApp
import app.pact.modules.Module

/** Quick settings tile: tap for 5 minutes of colour, tap again for 5 more. */
class ColourTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        draw()
    }

    override fun onClick() {
        super.onClick()
        val app = application as? PactApp ?: return
        if (!app.modules.isOn(Module.BLACK_AND_WHITE)) return
        ColourPeek.add(this, ColourPeek.MINUTES)
        draw()
    }

    private fun draw() {
        val tile = qsTile ?: return
        val app = application as? PactApp
        val end = ColourPeek.until(this)
        val greyOn = app?.modules?.isOn(Module.BLACK_AND_WHITE) == true
        tile.label = "Colour"
        tile.state = when {
            !greyOn -> Tile.STATE_UNAVAILABLE
            end > 0 -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !greyOn -> "Black and white is off"
                end > 0 -> "${((end - System.currentTimeMillis()) / 60_000L + 1)} min left · tap +5"
                else -> "5 minutes"
            }
        }
        tile.updateTile()
    }
}
