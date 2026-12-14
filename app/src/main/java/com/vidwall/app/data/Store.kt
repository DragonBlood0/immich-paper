package com.vidwall.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vidwall.app.model.AppState
import com.vidwall.app.model.VideoItem
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Single source of truth, shared by the app screens and the wallpaper engine
 * (they run in the same process). Access from the main thread only.
 */
object Store {
    private var file: File? = null
    private var app: Context? = null
    var state = AppState()
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun init(ctx: Context) {
        if (file != null) return
        app = ctx.applicationContext
        val f = File(ctx.applicationContext.filesDir, "state.json")
        file = f
        state = runCatching { AppState.fromJson(JSONObject(f.readText())) }.getOrElse { AppState() }
    }

    fun video(id: String?): VideoItem? = if (id == null) null else state.videos.firstOrNull { it.id == id }

    /** Persist and notify listeners (asynchronously, on the main thread). */
    fun save() {
        val f = file ?: return
        runCatching {
            val tmp = File(f.path + ".tmp")
            tmp.writeText(state.toJson().toString())
            if (!tmp.renameTo(f)) f.writeText(tmp.readText())
        }
        main.post {
            listeners.forEach { it() }
            app?.let { com.vidwall.app.widget.NowPlayingWidget.updateAll(it) }
        }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
}
