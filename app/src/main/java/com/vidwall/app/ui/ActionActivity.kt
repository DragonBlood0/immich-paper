package com.vidwall.app.ui

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import com.vidwall.app.playback.Controller

/** Invisible activity behind the launcher shortcuts "Next video" / "Random video". */
class ActionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val random = intent?.action == ACTION_RANDOM
        val v = Controller.skip(this, random)
        Toast.makeText(this, v?.let { "Wallpaper: ${it.name}" } ?: "No videos added yet", Toast.LENGTH_SHORT).show()
        finish()
    }

    companion object {
        const val ACTION_NEXT = "com.vidwall.app.NEXT"
        const val ACTION_RANDOM = "com.vidwall.app.RANDOM"
    }
}
