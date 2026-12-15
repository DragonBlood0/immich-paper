package com.vidwall.app.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewConfiguration
import com.vidwall.app.data.Store
import com.vidwall.app.playback.Controller
import com.vidwall.app.ui.EditorActivity
import com.vidwall.app.ui.MainActivity
import com.vidwall.app.ui.PlaylistDetailActivity

/**
 * Invisible screen behind the widget's text while a playlist plays. Widgets cannot tell a single tap
 * from a double tap, so this waits briefly: one tap opens the playlist, two taps open the editor of
 * the item that is playing. Both taps reach the same instance (singleInstance -> onNewIntent).
 */
class WidgetTapActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var waiting = false
    private val single = Runnable { open(editor = false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(applicationContext)
        onTap()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        onTap()
    }

    /** The second tap lands on this (invisible, full-screen) window instead of the widget. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN && waiting) onTap()
        return true
    }

    private fun onTap() {
        if (waiting) {
            main.removeCallbacks(single)
            open(editor = true)
            return
        }
        waiting = true
        main.postDelayed(single, (ViewConfiguration.getDoubleTapTimeout() + 50).toLong())
    }

    private fun open(editor: Boolean) {
        waiting = false
        val s = Store.state
        val home = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val playlist = s.activePlaylist()
        val item = Controller.current(s)
        val target = when {
            editor && item != null -> Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, item.id)
            playlist != null -> Intent(this, PlaylistDetailActivity::class.java).putExtra(PlaylistDetailActivity.EXTRA_ID, playlist.id)
            item != null -> Intent(this, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_ID, item.id)
            else -> null
        }
        startActivities(listOfNotNull(home, target).toTypedArray())
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        main.removeCallbacks(single)
        super.onDestroy()
    }

    companion object {
        fun intent(ctx: Context): Intent = Intent(ctx, WidgetTapActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
