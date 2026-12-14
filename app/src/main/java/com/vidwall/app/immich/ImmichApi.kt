package com.vidwall.app.immich

import android.annotation.SuppressLint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class ImmichError(message: String) : Exception(message)

/** One photo or video from Immich, as shown in the library grid. */
data class ImmichAsset(
    val id: String,
    val name: String,
    /** Display size, EXIF rotation applied. */
    val width: Int,
    val height: Int,
    var favorite: Boolean,
    /** "" (photo), "video" or "gif" */
    val kind: String,
    val durationMs: Long,
    val mime: String,
    /** Average colour from the thumbhash (ARGB), 0 when unknown. */
    val color: Int,
    val colorName: String,
    val hue: Float,
    val lum: Float,
) {
    val isVideo get() = kind == "video"
    val ratio get() = if (width > 0 && height > 0) width.toFloat() / height else 0f
    val pixels get() = width.toLong() * height
}

/** Client-side filters: Immich's search API has none of these (same rules as the desktop plugin). */
data class ImmichFilters(
    val favoritesOnly: Boolean = false,
    /** all | images | videos */
    val media: String = "images",
    val color: String = "",
    val resW: Int = 0,
    val resH: Int = 0,
    /** min | exact | max */
    val resMode: String = "min",
    val aspect: Float = 0f,
    val aspectTol: Float = 0.04f,
    /** any | landscape | portrait (from settings) */
    val orientation: String = "any",
    val minWidth: Int = 0,
) {
    val selective get() = color.isNotEmpty() || aspect > 0 || resW > 0 || resH > 0
    fun active(excluded: Set<String>) =
        selective || orientation != "any" || minWidth > 0 || excluded.isNotEmpty()

    fun accepts(a: ImmichAsset, excluded: Set<String>): Boolean {
        if (a.id in excluded) return false
        val w = a.width
        val h = a.height
        // An explicit aspect ratio (which may be portrait or landscape) wins over the orientation setting.
        if (aspect <= 0 && w > 0 && h > 0) {
            if (orientation == "landscape" && w < h) return false
            if (orientation == "portrait" && w > h) return false
        }
        if (minWidth > 0 && w > 0 && w < minWidth) return false
        if (resW > 0 || resH > 0) {
            if (w <= 0 || h <= 0) return false
            // Compared side by side regardless of orientation: a phone shows portrait and landscape
            // photos alike (Cover crops), so 3000×4000 counts as at least 4000×3000.
            val long = max(w, h); val short = min(w, h)
            val rl = max(resW, resH); val rs = min(resW, resH)
            when (resMode) {
                "exact" -> if (long != rl || short != rs) return false
                "max" -> if (long > rl || short > rs) return false
                else -> if (long < rl || short < rs) return false
            }
        }
        if (aspect > 0) {
            if (w <= 0 || h <= 0 || abs(w.toFloat() / h - aspect) > aspect * aspectTol) return false
        }
        if (color.isNotEmpty() && a.colorName != color) return false
        return true
    }
}

class SearchResult(val items: List<ImmichAsset>, val nextPage: Int?, val rawCount: Int, val scanned: Int)

class ImmichAlbum(val id: String, val name: String, val count: Int, val key: String)

/** Talks to the Immich REST API with the API key in the x-api-key header (never in a URL). */
class ImmichApi(val cfg: ImmichConfig) {

    // ---- HTTP ----------------------------------------------------------------------

    fun open(
        method: String, path: String, params: Map<String, String> = emptyMap(),
        body: JSONObject? = null, headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 30_000,
    ): HttpURLConnection {
        if (!cfg.configured) throw ImmichError("Set the Immich server and API key first")
        val q = if (params.isEmpty()) "" else "?" + params.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        val url = URL(cfg.base + "/api" + path + q)
        val c = url.openConnection() as HttpURLConnection
        if (c is HttpsURLConnection && cfg.insecureTls) {
            c.sslSocketFactory = trustAll
            c.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = readTimeoutMs
        c.setRequestProperty("x-api-key", cfg.apiKey.trim())
        c.setRequestProperty("Accept", "application/json")
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val msg = runCatching {
                    val t = c.errorStream?.bufferedReader()?.readText().orEmpty()
                    JSONObject(t).optString("message")
                }.getOrDefault("")
                c.disconnect()
                throw ImmichError(
                    when (code) {
                        401 -> "The API key was not accepted (401)"
                        403 -> "Forbidden: the API key lacks a permission" + if (msg.isNotEmpty()) " ($msg)" else ""
                        404 -> "Not found (404). Check the server URL"
                        else -> "Server error $code" + if (msg.isNotEmpty()) ": $msg" else ""
                    },
                )
            }
            return c
        } catch (e: ImmichError) {
            throw e
        } catch (e: UnknownHostException) {
            throw ImmichError("Server not found: ${url.host}")
        } catch (e: SSLHandshakeException) {
            throw ImmichError("TLS certificate not trusted. Turn on “Allow self-signed certificates” if your server uses one")
        } catch (e: SocketTimeoutException) {
            throw ImmichError("The server did not answer in time")
        } catch (e: IOException) {
            throw ImmichError("Cannot reach the server: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun json(method: String, path: String, body: JSONObject? = null, params: Map<String, String> = emptyMap()): Any? {
        val c = open(method, path, params, body)
        val text = try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
        if (text.isBlank()) return null
        return if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
    }

    // ---- account -------------------------------------------------------------------

    /** Checks the connection: (user name, server version). */
    fun ping(): Pair<String, String> {
        val user = try {
            val me = json("GET", "/users/me") as JSONObject
            me.optString("name").ifEmpty { me.optString("email") }
        } catch (e: ImmichError) {
            if (!e.message.orEmpty().startsWith("Forbidden")) throw e
            // Key without user.read: check that it can at least search.
            json("POST", "/search/metadata", JSONObject().put("page", 1).put("size", 1).put("type", "IMAGE"))
            ""
        }
        return user to serverVersion()
    }

    fun serverVersion(): String = runCatching {
        val v = json("GET", "/server/version") as JSONObject
        "${v.optInt("major")}.${v.optInt("minor")}.${v.optInt("patch")}"
    }.getOrDefault("")

    // ---- albums --------------------------------------------------------------------

    fun albums(): List<ImmichAlbum> {
        val all = mutableListOf<JSONObject>()
        (json("GET", "/albums") as? JSONArray)?.let { a -> for (i in 0 until a.length()) all += a.getJSONObject(i) }
        runCatching { json("GET", "/albums", params = mapOf("shared" to "true")) as? JSONArray }.getOrNull()
            ?.let { a -> for (i in 0 until a.length()) all += a.getJSONObject(i) }
        return all.associateBy { it.getString("id") }.values.map {
            ImmichAlbum(
                it.getString("id"), it.optString("albumName").ifEmpty { "(untitled)" }, it.optInt("assetCount"),
                listOf("assetCount", "updatedAt", "lastModifiedAssetTimestamp").joinToString("|") { k -> it.optString(k) },
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun albumAssetIds(albumId: String): List<String> {
        val ids = mutableListOf<String>()
        var page: Int? = 1
        while (page != null) {
            val res = json("POST", "/search/metadata", JSONObject()
                .put("albumIds", JSONArray().put(albumId)).put("page", page).put("size", 1000).put("withExif", false)) as? JSONObject
            val block = res?.optJSONObject("assets") ?: break
            val items = block.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) ids += items.getJSONObject(i).getString("id")
            page = nextPage(block.opt("nextPage"))
        }
        return ids
    }

    /** Asset ids of the hidden albums, cached per album until it changes. */
    fun hiddenAssetIds(albumIds: Collection<String>): Set<String> {
        if (albumIds.isEmpty()) return emptySet()
        val index = albums().associateBy { it.id }
        val out = HashSet<String>()
        for (id in albumIds) {
            val album = index[id] ?: continue // deleted or no longer shared
            val cached = hiddenCache[id]
            val ids = if (cached != null && cached.first == album.key) cached.second
            else albumAssetIds(id).toSet().also { hiddenCache[id] = album.key to it }
            out += ids
        }
        return out
    }

    // ---- search --------------------------------------------------------------------

    /**
     * One page of results for [mode] (smart, filename, album, recent, random). With filters on, keeps
     * pulling server pages (up to [MAX_SCAN_PAGES]) until a page's worth of matches is found.
     */
    fun search(mode: String, query: String, albumId: String, page: Int, f: ImmichFilters): SearchResult {
        val size = cfg.pageSize.coerceIn(8, 200)
        val hidden = cfg.hiddenAlbums.filter { !(mode == "album" && it == albumId) } // browsing a hidden album still shows it
        val excluded = hiddenAssetIds(hidden)
        val active = f.active(excluded)
        val requestSize = when {
            mode == "random" && active -> min(250, size * RANDOM_OVERSAMPLE)
            f.selective || excluded.isNotEmpty() -> max(size, SCAN_PAGE_SIZE)
            else -> size
        }
        val type = when (f.media) { "videos" -> "VIDEO"; "all" -> null; else -> "IMAGE" }
        val items = mutableListOf<ImmichAsset>()
        var raw = 0
        var scanned = 0
        var current = page
        var next: Int?
        while (true) {
            val (assets, nxt) = fetch(mode, query, albumId, current, requestSize, type, f.favoritesOnly)
            next = nxt
            scanned++
            raw += assets.size
            for (a in assets) {
                val t = a.optString("type")
                if (type != null && t.isNotEmpty() && t != type) continue
                if (type == null && t.isNotEmpty() && t != "IMAGE" && t != "VIDEO") continue
                if (a.optBoolean("isTrashed")) continue
                val item = toAsset(a)
                if (f.accepts(item, excluded)) items += item
            }
            if (items.size >= size || next == null || !active || scanned >= MAX_SCAN_PAGES) break
            current = next
        }
        return SearchResult(if (mode == "random") items.take(size) else items, next, raw, scanned)
    }

    private fun fetch(
        mode: String, query: String, albumId: String, page: Int, size: Int, type: String?, favorites: Boolean,
    ): Pair<List<JSONObject>, Int?> {
        fun body() = JSONObject().put("page", page).put("size", size).put("withExif", true).apply {
            if (type != null) put("type", type)
            if (favorites) put("isFavorite", true)
        }
        fun block(res: Any?): Pair<List<JSONObject>, Int?> {
            val b = (res as? JSONObject)?.optJSONObject("assets") ?: return emptyList<JSONObject>() to null
            val arr = b.optJSONArray("items") ?: JSONArray()
            return List(arr.length()) { arr.getJSONObject(it) } to nextPage(b.opt("nextPage"))
        }
        return when (mode) {
            "smart" -> {
                if (query.isBlank()) throw ImmichError("Type something to search for")
                block(json("POST", "/search/smart", body().put("query", query.trim())))
            }
            "filename" -> {
                if (query.isBlank()) throw ImmichError("Type a file name to search for")
                block(json("POST", "/search/metadata", body().put("order", "desc").put("originalFileName", query.trim())))
            }
            "album" -> {
                if (albumId.isEmpty()) throw ImmichError("Choose an album")
                block(json("POST", "/search/metadata", body().put("order", "desc").put("albumIds", JSONArray().put(albumId))))
            }
            "random" -> {
                val b = JSONObject().put("size", size).put("withExif", true).apply {
                    if (type != null) put("type", type)
                    if (favorites) put("isFavorite", true)
                }
                val arr = try {
                    json("POST", "/search/random", b) as? JSONArray
                } catch (e: ImmichError) {
                    // Older servers: no favorites filter there, filter here instead.
                    json("GET", "/assets/random", params = mapOf("count" to size.toString())) as? JSONArray
                } ?: JSONArray()
                List(arr.length()) { arr.getJSONObject(it) }
                    .filter { !favorites || it.optBoolean("isFavorite") } to null
            }
            else -> block(json("POST", "/search/metadata", body().put("order", "desc"))) // recent
        }
    }

    // ---- assets --------------------------------------------------------------------

    fun setFavorite(id: String, favorite: Boolean) {
        json("PUT", "/assets/$id", JSONObject().put("isFavorite", favorite))
    }

    fun assetInfo(id: String): JSONObject = json("GET", "/assets/$id") as? JSONObject ?: JSONObject()

    companion object {
        const val MAX_SCAN_PAGES = 8
        const val RANDOM_OVERSAMPLE = 5
        const val SCAN_PAGE_SIZE = 200

        private val hiddenCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Set<String>>>()

        /** Only used when the user turns on "Allow self-signed certificates". */
        val trustAll: SSLSocketFactory by lazy {
            val tm = @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager") object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }.socketFactory
        }

        fun nextPage(v: Any?): Int? = when (v) {
            null, JSONObject.NULL -> null
            is Number -> v.toInt()
            is String -> v.toIntOrNull()
            else -> null
        }

        fun toAsset(a: JSONObject): ImmichAsset {
            var w = a.optInt("width", 0)
            var h = a.optInt("height", 0)
            val exif = a.optJSONObject("exifInfo")
            if ((w <= 0 || h <= 0) && exif != null) {
                w = exif.optInt("exifImageWidth", 0)
                h = exif.optInt("exifImageHeight", 0)
                val o = exif.optString("orientation")
                if (o in setOf("5", "6", "7", "8") || "90" in o || "270" in o) { val t = w; w = h; h = t }
            }
            val mime = a.optString("originalMimeType").lowercase()
            val name = a.optString("originalFileName").ifEmpty { a.getString("id") }
            val kind = when {
                a.optString("type") == "VIDEO" -> "video"
                mime == "image/gif" || name.lowercase().endsWith(".gif") -> "gif"
                else -> ""
            }
            val rgb = a.optString("thumbhash").takeIf { it.isNotEmpty() }?.let { thumbhashColor(it) }
            val hls = rgb?.let { rgbToHls(it) }
            return ImmichAsset(
                a.getString("id"), name, w, h, a.optBoolean("isFavorite"), kind,
                if (kind == "video") durationMs(a.opt("duration")) else 0L, mime,
                rgb?.let { 0xFF shl 24 or ((it[0] * 255).toInt() shl 16) or ((it[1] * 255).toInt() shl 8) or (it[2] * 255).toInt() } ?: 0,
                rgb?.let { colorName(it) } ?: "",
                hls?.get(0)?.times(360f) ?: -1f, hls?.get(1) ?: 0f,
            )
        }

        /** Immich 3 sends milliseconds, older servers "H:MM:SS.ffffff". */
        fun durationMs(v: Any?): Long = when (v) {
            is Number -> v.toLong()
            is String -> if (":" in v) runCatching {
                val (hh, mm, ss) = v.split(":")
                ((hh.toInt() * 3600 + mm.toInt() * 60 + ss.toDouble()) * 1000).toLong()
            }.getOrDefault(0L) else v.toDoubleOrNull()?.toLong() ?: 0L
            else -> 0L
        }

        /** Average colour from the first three bytes of a ThumbHash (its L/P/Q DC terms). */
        fun thumbhashColor(value: String): FloatArray? {
            val b = runCatching { Base64.decode(value, Base64.DEFAULT) }.getOrNull() ?: return null
            if (b.size < 3) return null
            val header = (b[0].toInt() and 0xFF) or ((b[1].toInt() and 0xFF) shl 8) or ((b[2].toInt() and 0xFF) shl 16)
            val lum = (header and 63) / 63f
            val p = ((header shr 6) and 63) / 31.5f - 1
            val q = ((header shr 12) and 63) / 31.5f - 1
            val bl = lum - 2f / 3f * p
            val r = (3 * lum - bl + q) / 2
            val g = r - q
            return floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), bl.coerceIn(0f, 1f))
        }

        /** Python colorsys.rgb_to_hls: [h 0..1, l, s]. */
        private fun rgbToHls(c: FloatArray): FloatArray {
            val mx = maxOf(c[0], c[1], c[2]); val mn = minOf(c[0], c[1], c[2])
            val l = (mx + mn) / 2
            if (mx == mn) return floatArrayOf(0f, l, 0f)
            val d = mx - mn
            val s = if (l <= 0.5f) d / (mx + mn) else d / (2 - mx - mn)
            val rc = (mx - c[0]) / d; val gc = (mx - c[1]) / d; val bc = (mx - c[2]) / d
            var h = when (mx) { c[0] -> bc - gc; c[1] -> 2 + rc - bc; else -> 4 + gc - rc }
            h = ((h / 6) % 1 + 1) % 1
            return floatArrayOf(h, l, s)
        }

        /** Same buckets as the desktop plugin (tuned on a real library). */
        fun colorName(rgb: FloatArray): String {
            val (hue, lum, _) = rgbToHls(rgb).let { Triple(it[0], it[1], it[2]) }
            if (maxOf(rgb[0], rgb[1], rgb[2]) - minOf(rgb[0], rgb[1], rgb[2]) < 0.05f) {
                return when { lum < 0.18f -> "black"; lum > 0.8f -> "white"; else -> "grey" }
            }
            val h = hue * 360
            var name = when {
                h >= 345 || h < 15 -> "red"
                h < 45 -> "orange"
                h < 70 -> "yellow"
                h < 160 -> "green"
                h < 200 -> "teal"
                h < 255 -> "blue"
                h < 290 -> "purple"
                else -> "pink"
            }
            if (name == "orange" && lum < 0.35f) name = "brown"
            return name
        }

        val COLORS = listOf(
            "red" to 0xFFE53935.toInt(), "orange" to 0xFFFB8C00.toInt(), "yellow" to 0xFFFDD835.toInt(),
            "green" to 0xFF43A047.toInt(), "teal" to 0xFF00ACC1.toInt(), "blue" to 0xFF1E88E5.toInt(),
            "purple" to 0xFF8E24AA.toInt(), "pink" to 0xFFEC407A.toInt(), "brown" to 0xFF795548.toInt(),
            "white" to 0xFFF5F5F5.toInt(), "grey" to 0xFF9E9E9E.toInt(), "black" to 0xFF212121.toInt(),
        )
    }
}
