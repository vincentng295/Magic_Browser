package com.huskydg.vnptbrowser

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*

/**
 * Background playback: keeps YouTube & co. playing when the browser goes to the background or the screen turns off.
 *  - a document-start script tells pages they are always visible (sites pause on visibilitychange) and reports
 *    whether any <video>/<audio> is playing;
 *  - while something plays, [BgPlayService] (foreground, mediaPlayback) keeps the process alive and shows
 *    a notification with Play/Pause.
 */
object BgPlay {
    const val bridgeName = "__mbBgPlay"

    val script = """
(function(){
  if (window.__mbBgPlayOn) return; window.__mbBgPlayOn = true;
  try {
    var D = Document.prototype;
    Object.defineProperty(D, 'hidden', {get: function(){ return false; }, configurable: true});
    Object.defineProperty(D, 'visibilityState', {get: function(){ return 'visible'; }, configurable: true});
    Object.defineProperty(D, 'webkitHidden', {get: function(){ return false; }, configurable: true});
    Object.defineProperty(D, 'webkitVisibilityState', {get: function(){ return 'visible'; }, configurable: true});
    D.hasFocus = function(){ return true; };
    var stop = function(e){ e.stopImmediatePropagation(); };
    ['visibilitychange','webkitvisibilitychange','pagehide','freeze'].forEach(function(t){ window.addEventListener(t, stop, true); document.addEventListener(t, stop, true); });
    window.addEventListener('blur', stop, true);
  } catch(e) {}
  if (window.top !== window) return;
  var B = window.$bridgeName, last = null;
  function playing(){
    var m = document.querySelectorAll('video,audio');
    for (var i = 0; i < m.length; i++) if (!m[i].paused && !m[i].ended && m[i].readyState > 2) return true;
    return false;
  }
  function report(){
    var p = playing(); if (p === last || !B) return; last = p;
    try { B.state(p, document.title || location.hostname); } catch(e) {}
  }
  ['play','playing','pause','ended','emptied'].forEach(function(t){ document.addEventListener(t, function(){ setTimeout(report, 50); }, true); });
  window.__mbBgPlayCmd = function(c){
    var m = document.querySelectorAll('video,audio'), best = null;
    for (var i = 0; i < m.length; i++) if (m[i].currentSrc && (!best || m[i].duration > best.duration)) best = m[i];
    if (!best) return;
    if (c === 'pause') best.pause(); else if (c === 'play') best.play(); else best.paused ? best.play() : best.pause();
  };
})();
""".trimIndent()

    /** Set by the Activity: runs a command ("play"/"pause") in the tab that is playing. */
    @Volatile var onCommand: ((String) -> Unit)? = null
    @Volatile var playingTitle = ""
    @Volatile var playing = false

    fun update(ctx: Context, isPlaying: Boolean, title: String) {
        playing = isPlaying; playingTitle = title
        val i = Intent(ctx, BgPlayService::class.java)
        if (isPlaying || BgPlayService.running) {
            try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) } catch (_: Exception) {}
        }
    }

    fun stop(ctx: Context) { playing = false; ctx.stopService(Intent(ctx, BgPlayService::class.java)) }
}

class BgPlayBridge(private val ctx: Context, private val tab: Tab, private val onPlaying: (Tab) -> Unit) {
    private val h = Handler(Looper.getMainLooper())
    @android.webkit.JavascriptInterface
    fun state(playing: Boolean, title: String) {
        h.post { if (playing) onPlaying(tab); BgPlay.update(ctx.applicationContext, playing, title) }
    }
}

class BgPlayService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_TOGGLE -> BgPlay.onCommand?.invoke(if (BgPlay.playing) "pause" else "play")
            ACTION_CLOSE -> { BgPlay.onCommand?.invoke("pause"); BgPlay.playing = false; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.bgplay_channel), NotificationManager.IMPORTANCE_LOW))
        val flag = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flag)
        val toggle = PendingIntent.getService(this, 1, Intent(this, BgPlayService::class.java).setAction(ACTION_TOGGLE), flag)
        val close = PendingIntent.getService(this, 2, Intent(this, BgPlayService::class.java).setAction(ACTION_CLOSE), flag)
        val n = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_play_circle)
            .setContentTitle(BgPlay.playingTitle.ifEmpty { getString(R.string.bgplay_channel) })
            .setContentText(getString(if (BgPlay.playing) R.string.bgplay_playing else R.string.bgplay_paused))
            .setContentIntent(open).setOngoing(BgPlay.playing).setDeleteIntent(close)
            .addAction(Notification.Action.Builder(null, getString(if (BgPlay.playing) R.string.bgplay_pause else R.string.bgplay_play), toggle).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.bgplay_close), close).build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        running = true
        // paused: keep the notification (so Play works) but let the system reclaim the process if it needs to
        if (!BgPlay.playing && Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_DETACH)
        return START_NOT_STICKY
    }

    override fun onDestroy() { running = false; super.onDestroy() }

    companion object {
        const val ACTION_TOGGLE = "com.huskydg.vnptbrowser.action.BGPLAY_TOGGLE"
        const val ACTION_CLOSE = "com.huskydg.vnptbrowser.action.BGPLAY_CLOSE"
        private const val CH = "bg_play"
        private const val ID = 8
        @Volatile var running = false
    }
}
