package com.vidwall.app

import android.app.Application
import com.google.android.material.color.DynamicColors
import com.vidwall.app.data.Store

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
