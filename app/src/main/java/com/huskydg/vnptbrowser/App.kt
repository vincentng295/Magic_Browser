package com.huskydg.vnptbrowser

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You / Monet: takes colors from the wallpaper (Android 12+); lower versions use the palette in themes.xml
        DynamicColors.applyToActivitiesIfAvailable(this)
        NetDns.init(this) // DNS servers of the real network, for a domain used as "Forced IP"
    }
}
