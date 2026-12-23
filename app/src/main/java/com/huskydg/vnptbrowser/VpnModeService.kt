package com.huskydg.vnptbrowser

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import engine.Engine
import java.util.concurrent.Executors

/**
 * Keeps the process (and so the Go engine and its SOCKS5 inbound) alive while VPN Mode is on, even when the browser
 * is in the background. It ends VPN Mode when Magic V2Ray disconnects, or when the user never confirmed the session.
 */
class VpnModeService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var rx: BroadcastReceiver? = null
    private val io = Executors.newSingleThreadExecutor()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.vpn_notif_title), NotificationManager.IMPORTANCE_LOW))
        val flag = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flag)
        val stop = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_STOP_VPN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flag)
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_lock).setContentTitle(getString(R.string.vpn_notif_title))
            .setContentText(getString(R.string.vpn_notif_text)).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.vpn_notif_stop), stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n)
        running = true
        if (rx == null) rx = MagicV2Ray.listen(this) { connected, _ -> if (!connected) h.postDelayed({ checkSession() }, 3000) }
        h.postDelayed({ checkSession() }, 90_000) // the user never confirmed in Magic V2Ray?
        return START_NOT_STICKY
    }

    /** Magic V2Ray may restart the engine on the way to our session: look again before giving up. */
    private fun checkSession() {
        io.execute {
            val info = MagicV2Ray.info(this)
            if (info != null && !(info.connected && info.sessionActive)) h.post { shutdown() }
        }
    }

    private fun shutdown() {
        try { Engine.stopVPN() } catch (_: Throwable) {}
        if (!MainActivity.alive && !Downloads.active()) try { Engine.stop() } catch (_: Throwable) {} // nothing else uses the engine now
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        rx?.let { try { unregisterReceiver(it) } catch (_: Exception) {} }
        io.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.huskydg.vnptbrowser.action.STOP_VPN_SERVICE"
        private const val CH = "vpn_mode"
        private const val ID = 7
        @Volatile var running = false
    }
}
