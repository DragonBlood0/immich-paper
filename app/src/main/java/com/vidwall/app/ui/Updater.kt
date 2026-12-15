package com.vidwall.app.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.vidwall.app.data.Store
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * "Check for updates": asks GitHub for the latest release of the (public) immich-paper repo. If it is newer:
 * - by default, shows what's new and opens the release page in the browser (the user downloads and installs);
 * - with "Install updates inside the app" on (opt-in, with a warning), downloads the APK, checks that it is
 *   the same app signed with the same key as the installed one, and hands it to Android's installer
 *   (which asks the user to confirm).
 */
object Updater {
    private const val REPO = "DragonBlood0/immich-paper"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases"

    /** The warning dialog: title and the risks in red, the safeguards in normal text. */
    fun showRiskDialog(act: AppCompatActivity, onCancel: () -> Unit, onAccept: () -> Unit) {
        val red = com.google.android.material.color.MaterialColors.getColor(act, androidx.appcompat.R.attr.colorError, 0xFFB3261E.toInt())
        fun redText(s: String) = android.text.SpannableString(s).apply {
            setSpan(android.text.style.ForegroundColorSpan(red), 0, s.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val split = RISK_TEXT.indexOf("To limit this")
        val msg = android.text.SpannableStringBuilder()
            .append(redText(RISK_TEXT.substring(0, split)))
            .append(RISK_TEXT.substring(split))
        val d = MaterialAlertDialogBuilder(act)
            .setTitle(redText("⚠ Caution: install updates inside the app?"))
            .setMessage(msg)
            .setCancelable(false)
            .setNegativeButton("Keep it off") { _, _ -> onCancel() }
            .setPositiveButton("I understand, turn on") { _, _ -> onAccept() }
            .show()
        d.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(red)
    }

    /** Open Android's "Install unknown apps" screen for this app (only Android can change it). */
    fun openInstallPermission(act: AppCompatActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        revoking = true
        act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
    }

    /** Shown before turning on in-app updates. */
    const val RISK_TEXT =
        "Installing updates from inside the app is convenient, but it has risks:\n\n" +
            "• If the GitHub account or repository were ever taken over, a harmful version could be published " +
            "and offered to you as an update.\n" +
            "• Android asks you to allow Immich Paper to “install unknown apps”. That permission stays on until " +
            "you turn it off in Android's settings.\n\n" +
            "To limit this, the app only downloads from this project's GitHub releases, refuses any file that " +
            "isn't Immich Paper signed with the same key as the version you have now, and Android still asks " +
            "you to confirm every install.\n\n" +
            "If you'd rather be safe, leave this off: the update check then only opens the download page in " +
            "your browser and you install the APK yourself."

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** The downloaded APK waiting for "allow installs from this app" to be granted. */
    private var pending: File? = null

    class Release(val tag: String, val notes: String, val apkUrl: String?, val apkSize: Long, val page: String)

    fun installedVersion(act: AppCompatActivity): String =
        runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull() ?: "?"

    /** "v1.10" > "v1.9"; numbers compared part by part. */
    fun isNewer(tag: String, current: String): Boolean {
        fun parts(v: String) = v.trimStart('v', 'V').split('.', '-').map { it.toIntOrNull() ?: 0 }
        val a = parts(tag); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun check(act: AppCompatActivity, done: () -> Unit = {}) {
        val current = installedVersion(act)
        io.execute {
            val r = runCatching { fetchLatest() }
            main.post {
                done()
                if (act.isDestroyed) return@post
                r.onFailure {
                    Toast.makeText(act, "Couldn't check for updates: ${it.message}", Toast.LENGTH_LONG).show()
                }.onSuccess { rel ->
                    if (!isNewer(rel.tag, current)) {
                        MaterialAlertDialogBuilder(act)
                            .setTitle("You're up to date")
                            .setMessage("Immich Paper $current is the latest version.")
                            .setPositiveButton("OK", null)
                            .show()
                    } else offer(act, rel, current)
                }
            }
        }
    }

    private fun fetchLatest(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "ImmichPaper-Android")
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try {
            if (c.responseCode == 404) throw Exception("no releases found")
            if (c.responseCode != 200) throw Exception("GitHub answered ${c.responseCode}")
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = o.optJSONArray("assets")
            var url: String? = null; var size = 0L
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val u = a.optString("browser_download_url")
                // Only this repo's own release files.
                if (a.optString("name").endsWith(".apk", true) && u.startsWith("https://github.com/$REPO/releases/download/")) {
                    url = u; size = a.optLong("size"); break
                }
            }
            return Release(o.optString("tag_name"), o.optString("body"), url, size, o.optString("html_url", RELEASES_PAGE))
        } finally {
            c.disconnect()
        }
    }

    private fun offer(act: AppCompatActivity, rel: Release, current: String) {
        val notes = rel.notes.lines().joinToString("\n") { it.replace(Regex("^#+\\s*"), "").replace("**", "") }.trim()
        val page = rel.page.takeIf { it.startsWith("https://github.com/$REPO/") } ?: RELEASES_PAGE
        val inApp = Store.state.inAppUpdates && rel.apkUrl != null
        val size = if (rel.apkSize > 0) " (%.1f MB)".format(rel.apkSize / 1_048_576.0) else ""
        val how = if (inApp) "" else "\n\nThe download page opens in your browser: download the APK there and open it to update."
        val b = MaterialAlertDialogBuilder(act)
            .setTitle("${rel.tag} is available")
            .setMessage(("You have $current.\n\n$notes").take(3200) + how)
            .setNegativeButton("Not now", null)
        if (inApp) {
            b.setPositiveButton("Update$size") { _, _ -> download(act, rel) }
        } else {
            b.setPositiveButton("Open download page") { _, _ -> openPage(act, page) }
        }
        b.show()
    }

    private fun openPage(act: AppCompatActivity, page: String) {
        runCatching { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
            .onFailure { Toast.makeText(act, "No browser found", Toast.LENGTH_SHORT).show() }
    }

    // ---- in-app install (opt-in) -------------------------------------------------------

    private fun download(act: AppCompatActivity, rel: Release) {
        val dp = act.resources.displayMetrics.density
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = rel.apkSize <= 0 }
        val text = TextView(act)
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (8 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(bar); addView(text)
        }
        val cancelled = AtomicBoolean(false)
        val dialog = MaterialAlertDialogBuilder(act)
            .setTitle("Downloading ${rel.tag}…")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .show()
        val dir = File(act.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val out = File(dir, "ImmichPaper-${rel.tag}.apk")
        io.execute {
            val r = runCatching {
                var url = URL(rel.apkUrl)
                var c: HttpURLConnection
                var hops = 0
                while (true) { // GitHub redirects to its file storage (https only)
                    c = url.openConnection() as HttpURLConnection
                    c.instanceFollowRedirects = false
                    c.setRequestProperty("User-Agent", "ImmichPaper-Android")
                    c.connectTimeout = 15_000; c.readTimeout = 30_000
                    val code = c.responseCode
                    if (code in 300..399 && hops++ < 5) {
                        url = URL(url, c.getHeaderField("Location"))
                        c.disconnect()
                        if (url.protocol != "https") throw Exception("insecure download link")
                        continue
                    }
                    if (code != 200) throw Exception("download failed ($code)")
                    break
                }
                val total = c.contentLengthLong.takeIf { it > 0 } ?: rel.apkSize
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        var got = 0L
                        var last = 0L
                        while (true) {
                            if (cancelled.get()) throw Exception("Cancelled")
                            val n = inp.read(buf); if (n < 0) break
                            o.write(buf, 0, n); got += n
                            if (got - last > 64 * 1024 || got == total) {
                                last = got
                                val g = got
                                main.post {
                                    if (total > 0) bar.progress = (g * 100 / total).toInt()
                                    text.text = "%.1f / %.1f MB".format(g / 1_048_576.0, total / 1_048_576.0)
                                }
                            }
                        }
                    }
                }
                c.disconnect()
                if (total > 0 && out.length() != total) throw Exception("download incomplete")
                verify(act, out)
            }
            main.post {
                runCatching { dialog.dismiss() }
                if (act.isDestroyed) return@post
                r.onSuccess { install(act, out) }.onFailure {
                    out.delete()
                    if (it.message != "Cancelled") {
                        MaterialAlertDialogBuilder(act)
                            .setTitle("Update not installed")
                            .setMessage(it.message ?: "Unknown error")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }
    }

    /** Refuse anything that isn't this app, signed with the same key as the installed version. */
    private fun verify(act: AppCompatActivity, apk: File) {
        val pm = act.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(apk.path, flags) ?: throw Exception("The download is not a valid app.")
        if (info.packageName != act.packageName) throw Exception("The download is a different app (${info.packageName}); it was not installed.")
        fun certs(p: android.content.pm.PackageInfo): Set<String> {
            val sigs = if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners?.toList().orEmpty()
            else @Suppress("DEPRECATION") p.signatures?.toList().orEmpty()
            return sigs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        }
        val mine = certs(pm.getPackageInfo(act.packageName, flags))
        val theirs = certs(info)
        if (mine.isEmpty() || theirs != mine) throw Exception("The download is not signed by the same developer key as your installed app, so it was not installed.")
    }

    private fun install(act: AppCompatActivity, apk: File) {
        // Android 8+: the user must allow this app to install apps (once).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !act.packageManager.canRequestPackageInstalls()) {
            pending = apk
            MaterialAlertDialogBuilder(act)
                .setTitle("Allow updates")
                .setMessage("To install the update, allow Immich Paper to install apps on the next screen, then come back. You can turn this off again in Android's settings at any time.")
                .setNegativeButton("Cancel") { _, _ -> pending = null }
                .setPositiveButton("Continue") { _, _ ->
                    act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
                }
                .show()
            return
        }
        pending = null
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.updates", apk)
        act.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** True if Android currently lets this app install apps ("Install unknown apps" is allowed). */
    fun canInstall(act: AppCompatActivity): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || act.packageManager.canRequestPackageInstalls()

    /** Waiting to see whether the user turned the permission off in Android's settings. */
    private var revoking = false

    /**
     * After turning in-app updates off: if the install permission is still allowed, offer to open Android's
     * screen for it (apps can't remove it themselves).
     */
    fun offerRevoke(act: AppCompatActivity) {
        pending = null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !canInstall(act)) return
        MaterialAlertDialogBuilder(act)
            .setTitle("Also remove the install permission?")
            .setMessage("Immich Paper is still allowed to “install unknown apps”. Apps can't remove this themselves: on the next screen, turn off “Allow from this source”, then come back.")
            .setNegativeButton("Leave it", null)
            .setPositiveButton("Open Android settings") { _, _ -> openInstallPermission(act) }
            .show()
    }

    /** Call from onResume: continue an install that was waiting for the permission. */
    fun resume(act: AppCompatActivity) {
        if (revoking) {
            revoking = false
            Toast.makeText(
                act,
                if (canInstall(act)) "Immich Paper can still install apps (permission not removed)" else "Install permission removed",
                Toast.LENGTH_LONG,
            ).show()
        }
        val apk = pending ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !act.packageManager.canRequestPackageInstalls()) return
        if (apk.exists() && Store.state.inAppUpdates) install(act, apk) else pending = null
    }
}
