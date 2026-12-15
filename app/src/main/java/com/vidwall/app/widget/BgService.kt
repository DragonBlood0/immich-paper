package com.vidwall.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.vidwall.app.R

/**
 * Feeds the widget's live background (blur / liquid glass), and its seek strip, as one-item lists. A list can be refreshed
 * on its own (notifyAppWidgetViewDataChanged), so the many background updates a second never re-send
 * the rest of the widget — re-sending it restarted the scrolling title every time.
 */
class BgService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(
            applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0),
            intent.getBooleanExtra(EXTRA_SEEK, false),
        )

    companion object {
        /** true: this list is the seek strip, not the background. */
        const val EXTRA_SEEK = "seek"
    }

    private class Factory(private val ctx: Context, private val id: Int, private val seek: Boolean) : RemoteViewsFactory {
        override fun onCreate() {}
        override fun onDataSetChanged() {}
        override fun onDestroy() {}
        override fun getCount() =
            if (if (seek) NowPlayingWidget.seekState(id) != null else NowPlayingWidget.liveBackground(id) != null) 1 else 0
        override fun getViewAt(position: Int): RemoteViews = item()
        // Shown while a new item loads: the latest background too, so it never flashes.
        override fun getLoadingView(): RemoteViews = item()
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = 1L
        override fun hasStableIds() = true

        private fun item(): RemoteViews {
            if (seek) return RemoteViews(ctx.packageName, R.layout.widget_seek_item).apply {
                val s = NowPlayingWidget.seekState(id) ?: return@apply
                setProgressBar(R.id.wSeekItem, 1000, s[0], false)
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    setColorStateList(R.id.wSeekItem, "setProgressTintList", android.content.res.ColorStateList.valueOf(s[1]))
                    setColorStateList(R.id.wSeekItem, "setProgressBackgroundTintList", android.content.res.ColorStateList.valueOf(s[2]))
                }
            }
            return RemoteViews(ctx.packageName, R.layout.widget_bg_item).apply {
                NowPlayingWidget.liveBackground(id)?.let { setImageViewBitmap(R.id.wBgItem, it) }
            }
        }
    }
}
