package com.vidwall.app.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.model.PlaylistEntry
import com.vidwall.app.model.PlaylistSettings

/** Fill a cover_grid view: one thumbnail when the playlist has < 4 videos, else a 2×2 collage. */
fun bindCover(cover: View, p: PlaylistSettings) {
    val vids = p.entries.mapNotNull { Store.video(it.videoId) }.distinctBy { it.id }
    val cells = listOf(R.id.c1, R.id.c2, R.id.c3, R.id.c4).map { cover.findViewById<ImageView>(it) }
    val row2 = cover.findViewById<View>(R.id.cRow2)
    val grid = vids.size >= 4
    row2.visibility = if (grid) View.VISIBLE else View.GONE
    cells[1].visibility = if (grid) View.VISIBLE else View.GONE
    cells.forEachIndexed { i, iv ->
        val v = vids.getOrNull(i)
        if (v != null && (grid || i == 0)) Thumbs.load(iv, v) else { iv.tag = null; iv.setImageDrawable(null) }
    }
}

fun playlistInfo(p: PlaylistSettings): String {
    val vids = p.entries.mapNotNull { Store.video(it.videoId) }
    val total = vids.sumOf { it.playLengthMs }
    val n = vids.size
    val imgs = vids.count { it.image }
    val label = when {
        imgs == 0 -> "$n video${if (n == 1) "" else "s"}"
        imgs == n -> "$n image${if (n == 1) "" else "s"}"
        else -> "$n items"
    }
    return label + if (total > 0) "  ·  ${formatSpan(total)}" else ""
}

fun openPlaylist(ctx: Context, p: PlaylistSettings) {
    ctx.startActivity(Intent(ctx, PlaylistDetailActivity::class.java).putExtra(PlaylistDetailActivity.EXTRA_ID, p.id))
}

/** Ask for a name. [initial] given = rename. */
fun askPlaylistName(act: Activity, title: String, initial: String, hint: String = "Playlist name", done: (String) -> Unit) {
    val box = TextInputLayout(act).apply { this.hint = hint }
    val edit = TextInputEditText(box.context).apply { setText(initial); setSelection(initial.length); setSingleLine() }
    box.addView(edit)
    val pad = (20 * act.resources.displayMetrics.density).toInt()
    val wrap = FrameLayout(act).apply { setPadding(pad, pad / 2, pad, 0); addView(box) }
    MaterialAlertDialogBuilder(act)
        .setTitle(title)
        .setView(wrap)
        .setNegativeButton("Cancel", null)
        .setPositiveButton("OK") { _, _ ->
            val name = edit.text?.toString()?.trim().orEmpty()
            if (name.isNotEmpty()) done(name)
        }
        .show()
    edit.requestFocus()
}

fun newPlaylistName(): String {
    val names = Store.state.playlists.map { it.name }.toSet()
    var i = Store.state.playlists.size + 1
    while ("Playlist $i" in names) i++
    return "Playlist $i"
}

fun createPlaylist(act: Activity, videoIds: List<String> = emptyList(), done: (PlaylistSettings) -> Unit = {}) {
    askPlaylistName(act, "New playlist", newPlaylistName()) { name ->
        val p = PlaylistSettings(name = name)
        videoIds.forEach { p.entries.add(PlaylistEntry(it)) }
        Store.state.playlists.add(p)
        Store.save()
        done(p)
    }
}

/**
 * Choose which playlists contain [videoIds]. A playlist is pre-checked when it already has all of them;
 * checking adds the missing ones, unchecking removes them.
 */
fun choosePlaylists(act: Activity, videoIds: List<String>, done: () -> Unit = {}) {
    val pls = Store.state.playlists
    if (pls.isEmpty()) {
        createPlaylist(act, videoIds) {
            Toast.makeText(act, "Added to “${it.name}”", Toast.LENGTH_SHORT).show()
            done()
        }
        return
    }
    val before = BooleanArray(pls.size) { i -> videoIds.all { id -> pls[i].entries.any { it.videoId == id } } }
    val now = before.copyOf()
    MaterialAlertDialogBuilder(act)
        .setTitle(if (videoIds.size == 1) "Add to playlists" else "Add ${videoIds.size} items to playlists")
        .setMultiChoiceItems(pls.map { "${it.name}  (${it.entries.size})" }.toTypedArray(), now) { _, i, c -> now[i] = c }
        .setNeutralButton("New playlist…") { _, _ ->
            createPlaylist(act, videoIds) {
                Toast.makeText(act, "Added to “${it.name}”", Toast.LENGTH_SHORT).show()
                done()
            }
        }
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Done") { _, _ ->
            pls.forEachIndexed { i, p ->
                if (now[i] && !before[i]) videoIds.filter { id -> p.entries.none { it.videoId == id } }.forEach { p.entries.add(PlaylistEntry(it)) }
                if (!now[i] && before[i]) p.entries.removeAll { it.videoId in videoIds }
            }
            Store.save()
            done()
        }
        .show()
}
