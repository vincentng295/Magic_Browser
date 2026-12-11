package com.huskydg.vnptbrowser

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock

/**
 * A second browser window in its own process (":w2"), so two profiles can run at the same time, each with its own
 * engine and proxy. WebView needs a separate data directory per process, so a profile belongs to one window only.
 *
 * SharedPreferences aren't multi-process safe: this process never writes the main settings file, and it is restarted
 * whenever the first window opens a profile in it, so it reads fresh values.
 */
object SecondWindow {
    const val SUFFIX = "w2"
    const val EXTRA_ID = "w2_profile"
    private const val EXTRA_UNLOCKED_AT = "w2_unlocked_at"

    /** True inside the second process. */
    var active = false
    /** Inside the second process: the profile it runs. */
    var profileId: String? = null
    /** Inside the first process: the profile last opened in the second window. */
    var lastOpened: String? = null

    val supported get() = Build.VERSION.SDK_INT >= 28

    private fun pid(ctx: Context): Int? =
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses
            ?.firstOrNull { it.processName == ctx.packageName + ":" + SUFFIX }?.pid

    /** Closes the second window's process (its tabs were saved when it went to the background). */
    fun kill(ctx: Context) { pid(ctx)?.let { Process.killProcess(it) } }

    /** From the first window. [unlocked]: the password has just been entered. */
    fun open(ctx: Context, id: String, unlocked: Boolean) {
        val keep = lastOpened == id && pid(ctx) != null
        val i = Intent(ctx, Window2Activity::class.java).putExtra(EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (unlocked) i.putExtra(EXTRA_UNLOCKED_AT, SystemClock.elapsedRealtime())
        if (!keep) { kill(ctx); i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
        lastOpened = id
        ctx.startActivity(i)
    }

    /** Inside the second process: honours a password just entered in the first window (not a stale, replayed intent). */
    fun accept(i: Intent) {
        val at = i.getLongExtra(EXTRA_UNLOCKED_AT, 0L)
        if (at != 0L && SystemClock.elapsedRealtime() - at in 0..10_000) profileId?.let { ProfileLock.opened(it) }
    }
}

class Window2Activity : MainActivity() {
    override fun onCreate(s: Bundle?) {
        val id = intent?.getStringExtra(SecondWindow.EXTRA_ID)
        SecondWindow.profileId = id?.takeIf { wanted -> Store.profiles(this).any { it.id == wanted && it.window == 2 } }
        SecondWindow.accept(intent)
        super.onCreate(s)
    }
}
