package com.vidwall.app.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.vidwall.app.R
import com.vidwall.app.immich.ImmichApi
import com.vidwall.app.immich.ImmichConfig
import com.vidwall.app.immich.ImmichDownloads
import java.util.concurrent.Executors

/** Immich connection, download and library settings, and the album visibility list. */
class ImmichSettingsActivity : AppCompatActivity() {

    private lateinit var cfg: ImmichConfig
    private lateinit var url: TextInputEditText
    private lateinit var key: TextInputEditText
    private lateinit var insecure: MaterialSwitch
    private lateinit var status: TextView
    private lateinit var albumsList: LinearLayout
    private lateinit var albumsStatus: TextView
    private lateinit var about: TextView
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var testedWith = ""
    private var serverVersion = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_immich_settings)
        findViewById<android.view.View>(R.id.root).padForSystemBars()
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }
        cfg = ImmichConfig.load(this)

        url = findViewById(R.id.urlInput)
        key = findViewById(R.id.keyInput)
        insecure = findViewById(R.id.insecureSwitch)
        status = findViewById(R.id.testStatus)
        albumsList = findViewById(R.id.albumsList)
        albumsStatus = findViewById(R.id.albumsStatus)
        about = findViewById(R.id.aboutText)
        url.setText(cfg.serverUrl)
        key.setText(cfg.apiKey)
        insecure.isChecked = cfg.insecureTls
        testedWith = connectionKey()
        findViewById<android.view.View>(R.id.testBtn).setOnClickListener { readForm(); test(true) }

        val quality = findViewById<RadioGroup>(R.id.qualityGroup)
        quality.check(when (cfg.quality) { "fullsize" -> R.id.qFullsize; "preview" -> R.id.qPreview; else -> R.id.qOriginal })
        quality.setOnCheckedChangeListener { _, id ->
            cfg.quality = when (id) { R.id.qFullsize -> "fullsize"; R.id.qPreview -> "preview"; else -> "original" }
        }
        val orient = findViewById<RadioGroup>(R.id.orientGroup)
        orient.check(when (cfg.orientation) { "landscape" -> R.id.oLandscape; "portrait" -> R.id.oPortrait; else -> R.id.oAny })
        orient.setOnCheckedChangeListener { _, id ->
            cfg.orientation = when (id) { R.id.oLandscape -> "landscape"; R.id.oPortrait -> "portrait"; else -> "any" }
        }
        findViewById<TextInputEditText>(R.id.minWidthInput).setText(cfg.minWidth.toString())
        val pageLabel = findViewById<TextView>(R.id.pageSizeLabel)
        val pageSlider = findViewById<Slider>(R.id.pageSizeSlider)
        pageSlider.value = (cfg.pageSize.coerceIn(8, 200) / 8 * 8).toFloat()
        pageLabel.text = "Results per page: ${pageSlider.value.toInt()}"
        pageSlider.addOnChangeListener { _, v, _ ->
            cfg.pageSize = v.toInt()
            pageLabel.text = "Results per page: ${v.toInt()}"
        }

        updateStorage()
        updateAbout()
        if (cfg.configured) { test(false); loadAlbums() } else albumsStatus.text = "Connect to your server to list albums."
    }

    private fun connectionKey() = "${url.text}|${key.text}|${insecure.isChecked}".hashCode().toString()

    private fun readForm() {
        cfg.serverUrl = url.text?.toString()?.trim().orEmpty()
        cfg.apiKey = key.text?.toString()?.trim().orEmpty()
        cfg.insecureTls = insecure.isChecked
        cfg.minWidth = findViewById<TextInputEditText>(R.id.minWidthInput).text?.toString()?.toIntOrNull()?.coerceIn(0, 16000) ?: 0
        cfg.save(this)
    }

    /** Test the connection: ✓ with your name and the server version, or what went wrong. */
    private fun test(toast: Boolean) {
        if (!cfg.configured) { status.text = "✗ Enter the server URL and API key"; return }
        status.text = "Testing…"
        val c = cfg.copy()
        io.execute {
            val r = runCatching { ImmichApi(c).ping() }
            main.post {
                // The result is also shown when the test ran on leaving this screen.
                if (toast) Toast.makeText(applicationContext, r.fold({ (user, version) -> connected(user, version) }, { "Immich: ${it.message}" }), Toast.LENGTH_LONG).show()
                if (isDestroyed) return@post
                r.onSuccess { (user, version) ->
                    serverVersion = version
                    status.text = "✓ ${connected(user, version)}"
                    updateAbout()
                    if (albumsList.childCount == 0) loadAlbums()
                }.onFailure { status.text = "✗ ${it.message}" }
            }
        }
    }

    private fun connected(user: String, version: String) = listOfNotNull(
        if (user.isNotEmpty()) "Connected as $user" else "Connected",
        if (version.isNotEmpty()) "Immich $version" else null,
    ).joinToString(" · ")

    private fun loadAlbums() {
        albumsStatus.text = "Loading albums…"
        val c = cfg.copy()
        io.execute {
            val r = runCatching { ImmichApi(c).albums() }
            main.post {
                if (isDestroyed) return@post
                albumsList.removeAllViews()
                r.onSuccess { albums ->
                    albumsStatus.text = if (albums.isEmpty()) "No albums." else "${albums.size} albums · ${cfg.hiddenAlbums.count { id -> albums.any { it.id == id } }} hidden"
                    for (a in albums) {
                        val sw = MaterialSwitch(this)
                        sw.text = "${a.name}  (${a.count})"
                        sw.isChecked = a.id !in cfg.hiddenAlbums
                        sw.setOnCheckedChangeListener { _, on ->
                            if (on) cfg.hiddenAlbums.remove(a.id) else cfg.hiddenAlbums.add(a.id)
                            albumsStatus.text = "${albums.size} albums · ${cfg.hiddenAlbums.count { id -> albums.any { it.id == id } }} hidden"
                        }
                        albumsList.addView(sw, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                    }
                }.onFailure { albumsStatus.text = "Albums: ${it.message}" }
            }
        }
    }

    private fun updateStorage() {
        val files = ImmichDownloads.dir(this).listFiles()?.filter { it.name.startsWith("immich_") && !it.name.endsWith(".part") }.orEmpty()
        val mb = files.sumOf { it.length() } / 1_048_576.0
        findViewById<TextView>(R.id.storageText).text =
            "${files.size} downloaded · %.1f MB. Downloads appear in the Images and Videos tabs; removing one there deletes the copy on this phone (never the photo in Immich).".format(mb)
    }

    private fun updateAbout() {
        about.text = "Video Wallpaper ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()}" +
            if (serverVersion.isNotEmpty()) "\nImmich server $serverVersion" else ""
    }

    override fun onPause() {
        super.onPause()
        val changed = connectionKey() != testedWith
        readForm()
        if (changed && cfg.configured) { testedWith = connectionKey(); test(true) }
    }
}
