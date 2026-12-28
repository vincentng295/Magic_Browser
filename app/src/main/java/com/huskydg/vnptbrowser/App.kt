package com.huskydg.vnptbrowser

import android.app.Application
import android.os.Build
import android.webkit.WebView
import com.google.android.material.color.DynamicColors
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Must run before anything touches WebView in this process
        if (Build.VERSION.SDK_INT >= 28 && Application.getProcessName().endsWith(":" + SecondWindow.SUFFIX)) {
            SecondWindow.active = true
            WebView.setDataDirectorySuffix(SecondWindow.SUFFIX)
        }
        // Material You / Monet: takes colors from the wallpaper (Android 12+); lower versions use the palette in themes.xml
        DynamicColors.applyToActivitiesIfAvailable(this)
        NetDns.init(this) // DNS servers of the real network, for the "Outbound domain"
        installCrashLog()
    }

    /**
     * WebView sends X-Requested-With: <package name> on every request, and in Blind mode TLS is end-to-end, so nothing
     * on the way can strip it. Answer Chromium's own package name lookup with Chrome's instead (as Mihon does).
     */
    override fun getPackageName(): String {
        if (Build.VERSION.SDK_INT >= 26 && Thread.currentThread().stackTrace.any { it.className in CHROMIUM_INFO }) {
            for (name in listOf("com.android.chrome", "com.android.settings")) {
                if (runCatching { packageManager.getPackageInfo(name, 0) }.isSuccess) return name
            }
        }
        return super.getPackageName()
    }

    /** Saves the stack trace of an uncaught crash; MainActivity offers to show/copy it at the next launch. */
    private fun installCrashLog() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, CRASH_FILE).writeText("thread: ${t.name}\n" + android.util.Log.getStackTraceString(e))
            } catch (x: Throwable) { /* nothing more we can do */ }
            prev?.uncaughtException(t, e)
        }
    }

    companion object {
        const val CRASH_FILE = "last_crash.txt"
        private val CHROMIUM_INFO = setOf("org.chromium.base.BuildInfo", "org.chromium.base.ApkInfo")
    }
}
