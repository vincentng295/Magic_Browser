package com.huskydg.vnptbrowser

import android.app.Application
import com.google.android.material.color.DynamicColors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Material You / Monet: lấy màu từ hình nền (Android 12+); thấp hơn dùng bảng màu trong themes.xml
        DynamicColors.applyToActivitiesIfAvailable(this)
    }
}
