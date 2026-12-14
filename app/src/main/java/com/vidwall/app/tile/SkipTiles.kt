package com.vidwall.app.tile

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.vidwall.app.playback.Controller

abstract class SkipTileBase(private val random: Boolean) : TileService() {
    override fun onStartListening() {
        qsTile?.let { it.state = Tile.STATE_ACTIVE; it.updateTile() }
    }

    override fun onClick() {
        val v = Controller.skip(this, random)
        Toast.makeText(this, v?.let { "Wallpaper: ${it.name}" } ?: "No videos added yet", Toast.LENGTH_SHORT).show()
    }
}

class NextTileService : SkipTileBase(false)
class RandomTileService : SkipTileBase(true)
