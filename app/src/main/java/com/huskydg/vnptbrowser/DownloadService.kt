package com.huskydg.vnptbrowser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Foreground service while something downloads: keeps the process alive and shows one progress notification each. */
open class DownloadService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private val speeds = HashMap<Int, Pair<Long, Long>>() // id -> bytes, time of the previous tick
    private val tick = object : Runnable {
        override fun run() { if (update()) h.postDelayed(this, 1000) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        // must go to the foreground on every start, even if there is nothing left to do
        val n = summary(this, Downloads.list.count { it.state == 0 })
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(base(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(base(), n)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (i?.action == ACTION_CANCEL) {
            val id = i.getIntExtra(EXTRA_ID, 0)
            Downloads.list.firstOrNull { it.id == id }?.let { Downloads.cancel(this, it) }
        }
        h.removeCallbacks(tick); tick.run()
        return START_NOT_STICKY
    }

    private fun update(): Boolean {
        val running = Downloads.list.filter { it.state == 0 }
        if (running.isEmpty()) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return false }
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(base(), summary(this, running.size))
        val now = android.os.SystemClock.elapsedRealtime()
        for (d in running) {
            val done = d.done
            val prev = speeds.put(d.id, done to now)
            val speed = if (prev != null && now > prev.second) maxOf(0L, done - prev.first) * 1000 / (now - prev.second) else 0L
            val total = d.total
            val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
            var text = android.text.format.Formatter.formatShortFileSize(this, done)
            if (total > 0) text += " / " + android.text.format.Formatter.formatShortFileSize(this, total) + " • $percent%"
            if (speed > 0) text += " • " + android.text.format.Formatter.formatShortFileSize(this, speed) + "/s"
            if (d.parts > 1) text += " • " + getString(R.string.dl_parts, d.parts)
            val cancel = PendingIntent.getService(this, d.id, Intent(this, javaClass).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, d.id), FLAGS)
            nm.notify(base() + d.id, builder(this).setSmallIcon(R.drawable.ic_download).setContentTitle(d.name).setContentText(text)
                .setProgress(100, percent, total <= 0).setOngoing(true).setOnlyAlertOnce(true).setGroup(GROUP)
                .setContentIntent(downloadsPage(this))
                .addAction(Notification.Action.Builder(null, getString(R.string.cancel), cancel).build()).build())
        }
        return true
    }

    /** Android 15 limits dataSync services to 6 h a day: leave the foreground, the download threads go on. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }

    override fun onDestroy() { h.removeCallbacksAndMessages(null); super.onDestroy() }

    companion object {
        private const val ACTION_CANCEL = "com.huskydg.vnptbrowser.action.CANCEL_DOWNLOAD"
        private const val EXTRA_ID = "id"
        private const val CH = "downloads"
        private const val GROUP = "downloads"
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        // The second window is another process with its own ids: keep their notifications apart
        private fun base() = if (SecondWindow.active) 200000 else 100000
        private fun cls(): Class<*> = if (SecondWindow.active) DownloadServiceW2::class.java else DownloadService::class.java

        fun start(ctx: Context) {
            try {
                val i = Intent(ctx, cls())
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) { /* started from the background: download without a progress notification */ }
        }

        private fun builder(ctx: Context): Notification.Builder {
            if (Build.VERSION.SDK_INT < 26) {
                @Suppress("DEPRECATION")
                return Notification.Builder(ctx)
            }
            ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CH, ctx.getString(R.string.page_downloads), NotificationManager.IMPORTANCE_LOW))
            return Notification.Builder(ctx, CH)
        }

        private fun summary(ctx: Context, count: Int) = builder(ctx).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(ctx.getString(R.string.dl_notif_summary, count)).setOngoing(true).setOnlyAlertOnce(true)
            .setGroup(GROUP).setGroupSummary(true).setContentIntent(downloadsPage(ctx)).build()

        private fun downloadsPage(ctx: Context): PendingIntent {
            val window = if (SecondWindow.active) Window2Activity::class.java else MainActivity::class.java
            return PendingIntent.getActivity(ctx, base(), Intent(ctx, window).setAction(MainActivity.ACTION_SHOW_DOWNLOADS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FLAGS)
        }

        fun clear(ctx: Context, d: Dl) = ctx.getSystemService(NotificationManager::class.java).cancel(base() + d.id)

        /** Replaces the progress notification with "done" (tap: open the file) or "failed". */
        fun result(ctx: Context, d: Dl, error: String?, saved: String?, mime: String?) {
            var tap = downloadsPage(ctx)
            val uri = saved?.let { Uri.parse(it) }
            if (uri != null && uri.scheme == "content") {
                val view = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, ctx.contentResolver.getType(uri) ?: mime?.ifEmpty { null } ?: "*/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                tap = PendingIntent.getActivity(ctx, base() + d.id, view, FLAGS)
            }
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.cancel(base() + d.id)
            nm.notify(base() + 50000 + d.id, builder(ctx).setSmallIcon(R.drawable.ic_download).setContentTitle(d.name)
                .setContentText(if (error == null) ctx.getString(R.string.dl_notif_done) else ctx.getString(R.string.dl_failed, error))
                .setContentIntent(tap).setAutoCancel(true).build())
        }
    }
}

/** The same service in the second window's process (see AndroidManifest). */
class DownloadServiceW2 : DownloadService()
