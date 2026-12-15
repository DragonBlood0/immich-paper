package com.vidwall.app.model

import org.json.JSONArray
import org.json.JSONObject

/** How a video is fitted onto the screen. */
enum class ScaleMode(val label: String) {
    /** Stretch to exactly fill the screen (aspect ratio ignored). */
    FILL("Fill"),
    /** Whole video visible, letterboxed. */
    FIT("Fit"),
    /** Video covers the whole screen, cropped; can be panned and zoomed in. */
    COVER("Cover"),
    /** Free position and size, anything goes. */
    FREE("Free"),
}

enum class PlayOrder { SORTED, RANDOM, TIME_OF_DAY }

/** What to do with a video longer than the "play full" limit. */
enum class LongVideoPolicy { SKIP, CUT }

/** How the user entered the change interval (only affects the UI). */
enum class IntervalInput { MINUTES, EXACT }

private inline fun <reified T : Enum<T>> enumOr(name: String?, def: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: def

data class Placement(
    var mode: ScaleMode = ScaleMode.COVER,
    /** Cover mode: pan within the cropped overflow, -1..1 on each axis. */
    var coverX: Float = 0f,
    var coverY: Float = 0f,
    /** Cover mode: extra zoom, >= 1. */
    var coverZoom: Float = 1f,
    /** Free mode: center offset as a fraction of the screen size. */
    var freeX: Float = 0f,
    var freeY: Float = 0f,
    /** Free mode: scale relative to "fit". */
    var freeScale: Float = 1f,
    /** Clockwise rotation in degrees (0..360), any angle. */
    var rotation: Float = 0f,
    /** Mirrored left to right. */
    var mirror: Boolean = false,
) {
    fun setFrom(o: Placement) {
        mode = o.mode; coverX = o.coverX; coverY = o.coverY; coverZoom = o.coverZoom
        freeX = o.freeX; freeY = o.freeY; freeScale = o.freeScale
        rotation = o.rotation; mirror = o.mirror
    }

    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.name)
        .put("cx", coverX.toDouble()).put("cy", coverY.toDouble()).put("cz", coverZoom.toDouble())
        .put("fx", freeX.toDouble()).put("fy", freeY.toDouble()).put("fs", freeScale.toDouble())
        .put("rot", rotation.toDouble()).put("mir", mirror)

    companion object {
        fun fromJson(o: JSONObject?): Placement {
            if (o == null) return Placement()
            return Placement(
                enumOr(o.optString("mode"), ScaleMode.COVER),
                o.optDouble("cx", 0.0).toFloat(), o.optDouble("cy", 0.0).toFloat(),
                o.optDouble("cz", 1.0).toFloat(),
                o.optDouble("fx", 0.0).toFloat(), o.optDouble("fy", 0.0).toFloat(),
                o.optDouble("fs", 1.0).toFloat(),
                o.optDouble("rot", 0.0).toFloat(), o.optBoolean("mir"),
            )
        }
    }
}

data class VideoItem(
    val id: String,
    val uri: String,
    var name: String,
    var durationMs: Long,
    /** Display size, rotation already applied. */
    var width: Int,
    var height: Int,
    val placement: Placement = Placement(),
    /** Per-video wallpaper volume, 0 = muted (default). */
    var volume: Float = 0f,
    /** A still image instead of a video (no duration, no sound). */
    val image: Boolean = false,
    /** Set when this is a downloaded copy of an Immich asset (the file belongs to the app). */
    val immichId: String? = null,
    /** Play only a section of the video: start, and end (0 = to the end). */
    var trimStartMs: Long = 0L,
    var trimEndMs: Long = 0L,
    /** Average colour of the thumbnail (0 = not measured yet), for sorting and filtering by colour. */
    var color: Int = 0,
) {
    /** Start of the part that plays. */
    fun sectionStart(): Long = if (image || durationMs <= 0) 0L else trimStartMs.coerceIn(0L, durationMs)

    /** End of the part that plays. */
    fun sectionEnd(): Long = if (trimEndMs in 1..durationMs) trimEndMs else durationMs

    /** Only a section plays (not the whole video). */
    val trimmed: Boolean get() = !image && durationMs > 0 && (sectionStart() > 0 || sectionEnd() < durationMs)

    /** How long it plays: the section's length (the whole video when not trimmed). */
    val playLengthMs: Long get() = if (image) 0L else if (trimmed) (sectionEnd() - sectionStart()).coerceAtLeast(0L) else durationMs

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("uri", uri).put("name", name).put("dur", durationMs)
        .put("w", width).put("h", height).put("placement", placement.toJson())
        .put("vol", volume.toDouble())
        .put("img", image)
        .apply { if (immichId != null) put("imm", immichId) }
        .apply { if (trimStartMs > 0) put("ts", trimStartMs); if (trimEndMs > 0) put("te", trimEndMs) }
        .apply { if (color != 0) put("col", color) }

    companion object {
        fun fromJson(o: JSONObject) = VideoItem(
            o.getString("id"), o.getString("uri"), o.optString("name", "Video"),
            o.optLong("dur", 0), o.optInt("w", 0), o.optInt("h", 0),
            Placement.fromJson(o.optJSONObject("placement")),
            o.optDouble("vol", 0.0).toFloat().coerceIn(0f, 1f),
            o.optBoolean("img", false),
            o.optString("imm", "").ifEmpty { null },
            o.optLong("ts", 0L), o.optLong("te", 0L),
            o.optInt("col", 0),
        )
    }
}

/** A playlist slot. startMin/endMin are minutes of the day; -1 means "any time". */
data class PlaylistEntry(
    val videoId: String,
    var startMin: Int = -1,
    var endMin: Int = -1,
) {
    val hasWindow get() = startMin >= 0 && endMin >= 0

    fun toJson(): JSONObject = JSONObject().put("v", videoId).put("s", startMin).put("e", endMin)

    companion object {
        fun fromJson(o: JSONObject) = PlaylistEntry(o.getString("v"), o.optInt("s", -1), o.optInt("e", -1))
    }
}

class PlaylistSettings(
    val id: String = java.util.UUID.randomUUID().toString(),
    var name: String = "My playlist",
) {
    var order = PlayOrder.SORTED
    var intervalInput = IntervalInput.MINUTES
    var intervalMs: Long = 5 * 60_000L
    /** Let a video longer than the interval finish before switching. */
    var playFull = false
    /** Keep playing (muted) and changing on time while the wallpaper is hidden behind apps. */
    var background = false
    /** Only play full when the video is not longer than [limitMs]. */
    var limitEnabled = false
    var limitMs: Long = 15 * 60_000L
    var policy = LongVideoPolicy.CUT
    val entries = mutableListOf<PlaylistEntry>()
    /** The playlist video currently on screen (persisted so it resumes). */
    var currentId: String? = null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("order", order.name).put("input", intervalInput.name)
        .put("interval", intervalMs).put("full", playFull).put("limitOn", limitEnabled)
        .put("limit", limitMs).put("policy", policy.name).put("bg", background)
        .put("entries", JSONArray().apply { entries.forEach { put(it.toJson()) } })
        .put("current", currentId ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject?): PlaylistSettings {
            if (o == null) return PlaylistSettings()
            val p = PlaylistSettings(
                o.optString("id").ifEmpty { java.util.UUID.randomUUID().toString() },
                o.optString("name").ifEmpty { "My playlist" },
            )
            p.order = enumOr(o.optString("order"), PlayOrder.SORTED)
            p.intervalInput = enumOr(o.optString("input"), IntervalInput.MINUTES)
            p.intervalMs = o.optLong("interval", p.intervalMs).coerceAtLeast(MIN_INTERVAL_MS)
            p.playFull = o.optBoolean("full")
            p.background = o.optBoolean("bg")
            p.limitEnabled = o.optBoolean("limitOn")
            p.limitMs = o.optLong("limit", p.limitMs)
            p.policy = LongVideoPolicy.CUT // "skip long videos" was removed: always cut at the interval
            o.optJSONArray("entries")?.let { a ->
                for (i in 0 until a.length()) p.entries.add(PlaylistEntry.fromJson(a.getJSONObject(i)))
            }
            p.currentId = if (o.isNull("current")) null else o.optString("current")
            return p
        }

        const val MIN_INTERVAL_MS = 5_000L
    }
}

const val PICK_ASK = 0
const val PICK_GALLERY = 1
const val PICK_FILES = 2
val PICKER_NAMES = listOf("Ask every time", "Gallery", "Files")

/** A user album: a named, ordered group of videos and images. The first item is its cover. */
class Album(
    val id: String = java.util.UUID.randomUUID().toString(),
    var name: String = "Album",
) {
    val items = mutableListOf<String>()
    var created: Long = System.currentTimeMillis()
    /** Last time items were added (for the "Recents" sort). */
    var updated: Long = created

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("created", created).put("updated", updated)
        .put("items", JSONArray().apply { items.forEach { put(it) } })

    companion object {
        fun fromJson(o: JSONObject): Album {
            val a = Album(o.optString("id").ifEmpty { java.util.UUID.randomUUID().toString() }, o.optString("name", "Album"))
            a.created = o.optLong("created", System.currentTimeMillis())
            a.updated = o.optLong("updated", a.created)
            o.optJSONArray("items")?.let { arr -> for (i in 0 until arr.length()) a.items.add(arr.getString(i)) }
            return a
        }
    }
}

class AppState {
    val videos = mutableListOf<VideoItem>()
    val albums = mutableListOf<Album>()
    /** Thumbnails at the picture's full resolution (sharper, more memory) instead of tile size. */
    var fullThumbs = false
    /** "Install updates inside the app" (off: the update check only opens the download page). */
    var inAppUpdates = false
    /** Video used when the playlist is off. */
    var activeVideoId: String? = null
    /** 0 = muted (default). */
    var doubleTapNext = false
    /** How "Add videos / images" picks files: [PICK_ASK], [PICK_GALLERY] or [PICK_FILES]. */
    var picker = PICK_ASK
    val playlists = mutableListOf<PlaylistSettings>()
    /** The playlist driving the wallpaper; null = single video ([activeVideoId]). */
    var activePlaylistId: String? = null

    fun playlist(id: String?): PlaylistSettings? = if (id == null) null else playlists.firstOrNull { it.id == id }
    fun activePlaylist(): PlaylistSettings? = playlist(activePlaylistId)

    fun toJson(): JSONObject = JSONObject()
        .put("videos", JSONArray().apply { videos.forEach { put(it.toJson()) } })
        .put("active", activeVideoId ?: JSONObject.NULL)
        .put("doubleTap", doubleTapNext)
        .put("picker", picker)
        .put("playlists", JSONArray().apply { playlists.forEach { put(it.toJson()) } })
        .put("activePlaylist", activePlaylistId ?: JSONObject.NULL)
        .put("albums", JSONArray().apply { albums.forEach { put(it.toJson()) } })
        .put("fullThumbs", fullThumbs)
        .put("inAppUpdates", inAppUpdates)

    companion object {
        fun fromJson(o: JSONObject): AppState {
            val s = AppState()
            o.optJSONArray("videos")?.let { a ->
                for (i in 0 until a.length()) s.videos.add(VideoItem.fromJson(a.getJSONObject(i)))
            }
            s.activeVideoId = if (o.isNull("active")) null else o.optString("active")
            s.doubleTapNext = o.optBoolean("doubleTap")
            s.picker = o.optInt("picker", PICK_ASK).coerceIn(PICK_ASK, PICK_FILES)
            o.optJSONArray("albums")?.let { a -> for (i in 0 until a.length()) s.albums.add(Album.fromJson(a.getJSONObject(i))) }
            s.fullThumbs = o.optBoolean("fullThumbs")
            s.inAppUpdates = o.optBoolean("inAppUpdates")
            val arr = o.optJSONArray("playlists")
            if (arr != null) {
                for (i in 0 until arr.length()) s.playlists.add(PlaylistSettings.fromJson(arr.getJSONObject(i)))
                s.activePlaylistId = if (o.isNull("activePlaylist")) null else o.optString("activePlaylist")
            } else {
                // Migrate the old single playlist.
                o.optJSONObject("playlist")?.let { old ->
                    val p = PlaylistSettings.fromJson(old)
                    if (p.entries.isNotEmpty() || old.optBoolean("enabled")) {
                        s.playlists.add(p)
                        if (old.optBoolean("enabled")) s.activePlaylistId = p.id
                    }
                }
            }
            return s
        }
    }
}
