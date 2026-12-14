package com.vidwall.app.ui

import android.os.Bundle
import androidx.core.view.WindowCompat
import com.google.android.material.appbar.MaterialToolbar

import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.IntervalInput
import com.vidwall.app.model.LongVideoPolicy
import com.vidwall.app.model.PlayOrder
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.PlaylistSettings
import com.vidwall.app.playback.Controller
import com.vidwall.app.playback.Scheduler
import java.util.Collections


/** Playlist settings, opened from the gear icon on the Playlist tab. */
class PlaylistSettingsActivity : AppCompatActivity() {

    companion object { const val EXTRA_ID = "playlist" }

    private lateinit var p: PlaylistSettings
    private var loading = false

    private lateinit var enabledSwitch: MaterialSwitch
    private lateinit var orderGroup: RadioGroup
    private lateinit var intervalGroup: RadioGroup
    private lateinit var minutesRow: View
    private lateinit var exactRow: View
    private lateinit var minutesEdit: EditText
    private lateinit var hoursEdit: EditText
    private lateinit var minsEdit: EditText
    private lateinit var secsEdit: EditText
    private lateinit var intervalSummary: TextView
    private lateinit var playFullSwitch: MaterialSwitch
    private lateinit var backgroundSwitch: MaterialSwitch
    private lateinit var limitGroup: View
    private lateinit var limitSwitch: MaterialSwitch
    private lateinit var limitEdit: EditText
    private lateinit var policyGroup: RadioGroup
    private lateinit var rulesSummary: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val pl = Store.state.playlist(intent.getStringExtra(EXTRA_ID))
        if (pl == null) { finish(); return }
        p = pl
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_playlist_settings)
        findViewById<android.view.View>(R.id.root).padForSystemBars()
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            title = "${p.name} settings"
            setNavigationOnClickListener { finish() }
        }
        enabledSwitch = findViewById(R.id.enabledSwitch)
        orderGroup = findViewById(R.id.orderGroup)
        intervalGroup = findViewById(R.id.intervalGroup)
        minutesRow = findViewById(R.id.minutesRow)
        exactRow = findViewById(R.id.exactRow)
        minutesEdit = findViewById(R.id.minutesEdit)
        hoursEdit = findViewById(R.id.hoursEdit)
        minsEdit = findViewById(R.id.minsEdit)
        secsEdit = findViewById(R.id.secsEdit)
        intervalSummary = findViewById(R.id.intervalSummary)
        playFullSwitch = findViewById(R.id.playFullSwitch)
        backgroundSwitch = findViewById(R.id.backgroundSwitch)
        limitGroup = findViewById(R.id.limitGroup)
        limitSwitch = findViewById(R.id.limitSwitch)
        limitEdit = findViewById(R.id.limitEdit)
        policyGroup = findViewById(R.id.policyGroup)
        rulesSummary = findViewById(R.id.rulesSummary)
        loadIntoViews()
        wireListeners()
        findViewById<View>(R.id.deletePlaylistBtn).setOnClickListener { confirmDelete() }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete “${p.name}”?")
            .setMessage("Only the playlist is deleted. Its videos and images stay in the app and on your device.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                val s = Store.state
                s.playlists.removeAll { it.id == p.id }
                if (s.activePlaylistId == p.id) s.activePlaylistId = null
                Store.save()
                finish()
            }
            .show()
    }

    private fun save() {
        Store.save()
        updateDerived()
    }

    // ---- settings ---------------------------------------------------------------

    private fun loadIntoViews() {
        loading = true
        enabledSwitch.isChecked = Store.state.activePlaylistId == p.id
        orderGroup.check(
            when (p.order) {
                PlayOrder.SORTED -> R.id.orderSorted
                PlayOrder.RANDOM -> R.id.orderRandom
                PlayOrder.TIME_OF_DAY -> R.id.orderTime
            },
        )
        intervalGroup.check(if (p.intervalInput == IntervalInput.MINUTES) R.id.intervalMinutes else R.id.intervalExact)
        val totalSec = p.intervalMs / 1000
        minutesEdit.setText(trimNum(p.intervalMs / 60_000.0))
        hoursEdit.setText((totalSec / 3600).toString())
        minsEdit.setText(((totalSec % 3600) / 60).toString())
        secsEdit.setText((totalSec % 60).toString())
        playFullSwitch.isChecked = p.playFull
        backgroundSwitch.isChecked = p.background
        limitSwitch.isChecked = p.limitEnabled
        limitEdit.setText(trimNum(p.limitMs / 60_000.0))
        policyGroup.check(if (p.policy == LongVideoPolicy.SKIP) R.id.policySkip else R.id.policyCut)
        loading = false
        updateDerived()
    }

    private fun trimNum(d: Double): String =
        if (d == Math.floor(d)) d.toLong().toString() else "%.2f".format(d).trimEnd('0').trimEnd('.', ',')

    private fun wireListeners() {
        enabledSwitch.setOnCheckedChangeListener { _, c ->
            if (loading) return@setOnCheckedChangeListener
            if (c) {
                if (p.entries.isEmpty()) Toast.makeText(this, "Add videos to this playlist first", Toast.LENGTH_SHORT).show()
                Controller.playPlaylist(this, p)
            } else if (Store.state.activePlaylistId == p.id) {
                Store.state.activePlaylistId = null
            }
            save()
        }
        orderGroup.setOnCheckedChangeListener { _, id ->
            if (loading) return@setOnCheckedChangeListener
            p.order = when (id) {
                R.id.orderRandom -> PlayOrder.RANDOM
                R.id.orderTime -> PlayOrder.TIME_OF_DAY
                else -> PlayOrder.SORTED
            }
            save()
        }
        intervalGroup.setOnCheckedChangeListener { _, id ->
            if (loading) return@setOnCheckedChangeListener
            p.intervalInput = if (id == R.id.intervalMinutes) IntervalInput.MINUTES else IntervalInput.EXACT
            // Show the current value in the newly selected input.
            loadIntoViews()
            save()
        }
        minutesEdit.doAfterTextChanged {
            if (loading) return@doAfterTextChanged
            val m = it.toString().replace(',', '.').toDoubleOrNull() ?: return@doAfterTextChanged
            setInterval((m * 60_000).toLong())
        }
        val exactWatcher = {
            if (!loading) {
                val h = hoursEdit.text.toString().toLongOrNull() ?: 0
                val m = minsEdit.text.toString().toLongOrNull() ?: 0
                val s = secsEdit.text.toString().toLongOrNull() ?: 0
                setInterval((h * 3600 + m * 60 + s) * 1000)
            }
        }
        hoursEdit.doAfterTextChanged { exactWatcher() }
        minsEdit.doAfterTextChanged { exactWatcher() }
        secsEdit.doAfterTextChanged { exactWatcher() }
        backgroundSwitch.setOnCheckedChangeListener { _, c ->
            if (loading) return@setOnCheckedChangeListener
            p.background = c; save()
        }
        playFullSwitch.setOnCheckedChangeListener { _, c ->
            if (loading) return@setOnCheckedChangeListener
            p.playFull = c; save()
        }
        limitSwitch.setOnCheckedChangeListener { _, c ->
            if (loading) return@setOnCheckedChangeListener
            p.limitEnabled = c; save()
        }
        limitEdit.doAfterTextChanged {
            if (loading) return@doAfterTextChanged
            val m = it.toString().replace(',', '.').toDoubleOrNull() ?: return@doAfterTextChanged
            p.limitMs = (m * 60_000).toLong().coerceAtLeast(1000)
            save()
        }
        policyGroup.setOnCheckedChangeListener { _, id ->
            if (loading) return@setOnCheckedChangeListener
            p.policy = if (id == R.id.policySkip) LongVideoPolicy.SKIP else LongVideoPolicy.CUT
            save()
        }
    }

    private fun setInterval(ms: Long) {
        p.intervalMs = ms.coerceAtLeast(PlaylistSettings.MIN_INTERVAL_MS)
        save()
    }

    private fun updateDerived() {
        val minutesMode = p.intervalInput == IntervalInput.MINUTES
        minutesRow.visibility = if (minutesMode) View.VISIBLE else View.GONE
        exactRow.visibility = if (minutesMode) View.GONE else View.VISIBLE
        intervalSummary.text = "The wallpaper changes every ${formatSpan(p.intervalMs)}" +
            if (p.intervalMs == PlaylistSettings.MIN_INTERVAL_MS) " (minimum)" else ""
        limitGroup.visibility = if (p.playFull) View.VISIBLE else View.GONE
        limitEdit.isEnabled = p.limitEnabled
        for (i in 0 until policyGroup.childCount) policyGroup.getChildAt(i).isEnabled = p.limitEnabled
        val iv = formatSpan(p.intervalMs)
        rulesSummary.text = when {
            !p.playFull -> "Every video is switched after $iv, even mid-video."
            !p.limitEnabled -> "Videos longer than $iv always play to the end, then the next one starts."
            p.policy == LongVideoPolicy.SKIP ->
                "Videos longer than $iv play to the end if they are at most ${formatSpan(p.limitMs)} long. " +
                    "Longer videos are skipped."
            else ->
                "Videos longer than $iv play to the end if they are at most ${formatSpan(p.limitMs)} long. " +
                    "Longer videos play for $iv and are then switched."
        }
    }
}
