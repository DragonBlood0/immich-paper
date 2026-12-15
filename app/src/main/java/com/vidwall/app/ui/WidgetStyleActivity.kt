package com.vidwall.app.ui

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.vidwall.app.R
import com.vidwall.app.data.Store
import com.vidwall.app.playback.Controller
import com.vidwall.app.widget.NowPlayingWidget
import com.vidwall.app.widget.WidgetStyle
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Appearance of the "Now playing" widget: colour or blurred-video background, opacity, blur,
 * text colour. Also the widget's configuration screen (long-press the widget → settings).
 */
class WidgetStyleActivity : AppCompatActivity() {

    private var style = WidgetStyle()
    private var frame: Bitmap? = null
    private lateinit var previewHost: FrameLayout
    private lateinit var swatches: LinearLayout
    private lateinit var opacitySlider: Slider
    private lateinit var opacityLabel: TextView
    private lateinit var opacityTitle: TextView
    private lateinit var blurSlider: Slider
    private lateinit var blurLabel: TextView
    private lateinit var blurBox: View
    private lateinit var colorTitle: TextView
    private lateinit var modeHint: TextView
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var textGroup: MaterialButtonToggleGroup
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    /** Which style is edited: a widget's id, or 0 for the default of new widgets. */
    private var editId = 0
    private val main = Handler(Looper.getMainLooper())
    private var binding = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            // If the user backs out while adding the widget, the launcher cancels the add.
            setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        }
        // Opened from a widget's pencil (or while adding one): edit that widget. From Settings, the
        // caller passes the widget the user picked, or none for the default used by new widgets.
        editId = if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) widgetId else 0
        style = WidgetStyle.load(this, editId)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_widget_style)
        findViewById<View>(R.id.root).padForSystemBars()
        findViewById<MaterialToolbar>(R.id.toolbar).apply {
            setNavigationOnClickListener { finishDone() }
            subtitle = if (editId == 0) "Default for new widgets" else "This widget: ${NowPlayingWidget.describe(this@WidgetStyleActivity, editId)}"
        }
        findViewById<View>(R.id.applyAllStyle).apply {
            visibility = if (editId != 0 && NowPlayingWidget.ids(this@WidgetStyleActivity).size > 1) View.VISIBLE else View.GONE
            setOnClickListener {
                for (id in NowPlayingWidget.ids(this@WidgetStyleActivity)) style.save(this@WidgetStyleActivity, id)
                style.save(this@WidgetStyleActivity) // and new widgets
                NowPlayingWidget.updateAll(this@WidgetStyleActivity)
                android.widget.Toast.makeText(this@WidgetStyleActivity, "All widgets use this look", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.doneBtn).setOnClickListener { finishDone() }

        previewHost = findViewById(R.id.previewHost)
        swatches = findViewById(R.id.swatches)
        opacitySlider = findViewById(R.id.opacitySlider)
        opacityLabel = findViewById(R.id.opacityLabel)
        opacityTitle = findViewById(R.id.opacityTitle)
        blurSlider = findViewById(R.id.blurSlider)
        blurLabel = findViewById(R.id.blurLabel)
        blurBox = findViewById(R.id.blurBox)
        colorTitle = findViewById(R.id.colorTitle)
        modeHint = findViewById(R.id.modeHint)
        modeGroup = findViewById(R.id.modeGroup)
        textGroup = findViewById(R.id.textGroup)

        buildSwatches()
        // Click listeners (not "checked changed"): only real taps change the style, never a state restore.
        findViewById<View>(R.id.modeColor).setOnClickListener { update(style.copy(videoBackground = false, glass = false)) }
        findViewById<View>(R.id.modeVideo).setOnClickListener { update(style.copy(videoBackground = true, glass = false)) }
        // Glass wants only a light tint: lower a strong one when switching to it.
        findViewById<View>(R.id.modeGlass).setOnClickListener {
            update(style.copy(videoBackground = true, glass = true, opacity = if (style.glass) style.opacity else minOf(style.opacity, 15)))
        }
        findViewById<View>(R.id.textAuto).setOnClickListener { update(style.copy(text = "auto")) }
        findViewById<View>(R.id.textLight).setOnClickListener { update(style.copy(text = "light")) }
        findViewById<View>(R.id.textDark).setOnClickListener { update(style.copy(text = "dark")) }
        findViewById<View>(R.id.rateSmooth).setOnClickListener { update(style.copy(liveRate = "smooth")) }
        findViewById<View>(R.id.rateBalanced).setOnClickListener { update(style.copy(liveRate = "balanced")) }
        findViewById<View>(R.id.rateSaver).setOnClickListener { update(style.copy(liveRate = "saver")) }
        modeGroup.isSaveEnabled = false
        textGroup.isSaveEnabled = false
        opacitySlider.addOnChangeListener { _, v, fromUser -> if (fromUser) update(style.copy(opacity = v.roundToInt())) }
        blurSlider.addOnChangeListener { _, v, fromUser -> if (fromUser) update(style.copy(blur = v.roundToInt())) }
        findViewById<View>(R.id.resetStyle).setOnClickListener { update(WidgetStyle()) }
        showSwitch(R.id.showSeekSwitch) { s, on -> s.copy(showSeek = on) }
        showSwitch(R.id.showVideoNameSwitch) { s, on -> s.copy(showVideoName = on) }
        showSwitch(R.id.showImageNameSwitch) { s, on -> s.copy(showImageName = on) }

        bindControls()
        renderPreview()

        // The current video's frame: backdrop (stands in for the wallpaper) and blur source.
        val v = Controller.current()
        if (v != null) {
            Executors.newSingleThreadExecutor().execute {
                val f = Thumbs.bitmap(applicationContext, v)
                main.post {
                    if (isDestroyed) return@post
                    frame = f
                    findViewById<ImageView>(R.id.backdrop).setImageBitmap(f)
                    renderPreview()
                }
            }
        }
    }

    private fun showSwitch(id: Int, change: (WidgetStyle, Boolean) -> WidgetStyle) {
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(id).setOnCheckedChangeListener { _, on ->
            if (!binding) update(change(style, on))
        }
    }

    private fun update(s: WidgetStyle) {
        style = s
        style.save(this, editId)
        bindControls()
        renderPreview()
        NowPlayingWidget.updateAll(this)
    }

    private fun bindControls() {
        binding = true
        modeGroup.check(if (!style.videoBackground) R.id.modeColor else if (style.glass) R.id.modeGlass else R.id.modeVideo)
        textGroup.check(when (style.text) { "light" -> R.id.textLight; "dark" -> R.id.textDark; else -> R.id.textAuto })
        findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.rateGroup).check(
            when (style.liveRate) { "balanced" -> R.id.rateBalanced; "saver" -> R.id.rateSaver; else -> R.id.rateSmooth },
        )
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.showSeekSwitch).isChecked = style.showSeek
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.showVideoNameSwitch).isChecked = style.showVideoName
        findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.showImageNameSwitch).isChecked = style.showImageName
        opacitySlider.value = (style.opacity / 5 * 5).toFloat()
        opacityLabel.text = "${style.opacity}%"
        blurSlider.value = (style.blur / 5 * 5).toFloat()
        blurLabel.text = "${style.blur}%"
        blurBox.visibility = if (style.videoBackground) View.VISIBLE else View.GONE
        colorTitle.text = if (style.videoBackground) "Tint colour" else "Colour"
        opacityTitle.text = if (style.videoBackground) "Tint strength" else "Opacity"
        modeHint.text = if (style.videoBackground && style.glass) {
            "Liquid glass: the wallpaper behind the widget, seen through clear glass — bent at the edges, " +
                "with light catching the rim. Works with images and videos, and moves with a playing video."
        } else if (style.videoBackground) {
            "The wallpaper right behind the widget — image or video — blurred like frosted glass. " +
                "It moves with a playing video."
        } else {
            "A solid colour. Lower the opacity to let the wallpaper show through."
        }
        for (i in 0 until swatches.childCount) {
            val c = swatches.getChildAt(i)
            val tag = c.tag as? Int ?: continue
            (c as? TextView)?.text = if (tag == style.color) "✓" else ""
        }
        binding = false
    }

    private fun renderPreview() {
        runCatching {
            val rv = NowPlayingWidget.preview(this, style, frame)
            previewHost.removeAllViews()
            // Application context: plain views (the activity would inflate AppCompat ones, which RemoteViews rejects).
            previewHost.addView(rv.apply(applicationContext, previewHost))
        }.onFailure { android.util.Log.w("WidgetStyle", "preview failed", it) }
    }

    private fun buildSwatches() {
        val d = resources.displayMetrics.density
        val size = (40 * d).toInt()
        fun dot(color: Int, label: String = ""): TextView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = (10 * d).toInt() }
            gravity = Gravity.CENTER
            text = label
            textSize = 16f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color or (0xFF shl 24))
                setStroke((1 * d).toInt(), 0x40808080)
            }
            val lum = androidx.core.graphics.ColorUtils.calculateLuminance(color or (0xFF shl 24))
            setTextColor(if (lum > 0.5) Color.BLACK else Color.WHITE)
        }
        for (c in WidgetStyle.SWATCHES) {
            swatches.addView(dot(c).apply {
                tag = c
                contentDescription = String.format("Colour #%06X", c)
                setOnClickListener { update(style.copy(color = c)) }
            })
        }
        // Custom colour (hex).
        swatches.addView(TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, size)
            gravity = Gravity.CENTER
            setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
            text = "Custom…"
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            background = GradientDrawable().apply {
                cornerRadius = size / 2f
                setStroke((1 * d).toInt(), 0x80808080.toInt())
            }
            setOnClickListener { customColor() }
        })
    }

    private fun customColor() {
        val box = TextInputLayout(this).apply { hint = "Hex colour, e.g. 3A2B67"; prefixText = "#" }
        val edit = TextInputEditText(box.context).apply {
            setText(String.format("%06X", style.color and 0xFFFFFF))
            filters = arrayOf(InputFilter.LengthFilter(6), InputFilter.AllCaps())
            setSingleLine()
        }
        box.addView(edit)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val wrap = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(box) }
        MaterialAlertDialogBuilder(this)
            .setTitle("Custom colour")
            .setView(wrap)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ ->
                val hex = edit.text?.toString()?.trim().orEmpty()
                val c = hex.takeIf { it.length == 6 }?.toIntOrNull(16)
                if (c == null) Toast.makeText(this, "Use 6 hex digits, like 3A2B67", Toast.LENGTH_SHORT).show()
                else update(style.copy(color = c))
            }
            .show()
    }

    private fun finishDone() {
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            NowPlayingWidget.updateAll(this)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        }
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        finishDone()
    }
}
