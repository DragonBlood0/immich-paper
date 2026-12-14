package com.vidwall.app.immich

import android.content.Context

/** Immich connection and library settings (private app preferences, excluded from backups). */
class ImmichConfig(
    var serverUrl: String = "",
    var apiKey: String = "",
    var insecureTls: Boolean = false,
    /** original | fullsize | preview */
    var quality: String = "original",
    /** any | landscape | portrait */
    var orientation: String = "any",
    var minWidth: Int = 0,
    var pageSize: Int = 40,
    var hiddenAlbums: MutableSet<String> = mutableSetOf(),
) {
    val configured get() = serverUrl.isNotBlank() && apiKey.isNotBlank()

    /** Base URL without a trailing slash or /api. */
    val base: String
        get() {
            var u = serverUrl.trim().trimEnd('/')
            if (u.endsWith("/api")) u = u.removeSuffix("/api")
            if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
            return u
        }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("url", serverUrl.trim())
            .putString("key", apiKey.trim())
            .putBoolean("insecure", insecureTls)
            .putString("quality", quality)
            .putString("orientation", orientation)
            .putInt("minWidth", minWidth)
            .putInt("pageSize", pageSize)
            .putStringSet("hiddenAlbums", HashSet(hiddenAlbums))
            .apply()
        cached = null
    }

    companion object {
        const val PREFS = "immich"
        @Volatile private var cached: ImmichConfig? = null

        fun load(ctx: Context): ImmichConfig {
            cached?.let { return it.copy() }
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val c = ImmichConfig(
                p.getString("url", "") ?: "",
                p.getString("key", "") ?: "",
                p.getBoolean("insecure", false),
                p.getString("quality", "original") ?: "original",
                p.getString("orientation", "any") ?: "any",
                p.getInt("minWidth", 0),
                p.getInt("pageSize", 40),
                (p.getStringSet("hiddenAlbums", emptySet()) ?: emptySet()).toMutableSet(),
            )
            cached = c
            return c.copy()
        }
    }

    fun copy() = ImmichConfig(serverUrl, apiKey, insecureTls, quality, orientation, minWidth, pageSize, hiddenAlbums.toMutableSet())
}
