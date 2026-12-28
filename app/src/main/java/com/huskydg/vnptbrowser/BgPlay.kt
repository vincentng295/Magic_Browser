package com.huskydg.vnptbrowser

import android.view.MotionEvent
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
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
  var B = window.$bridgeName, last = '', H = {};
  // remember the site's own media-session handlers (YouTube: next/previous video)
  try {
    var ms = navigator.mediaSession, orig = ms.setActionHandler.bind(ms);
    ms.setActionHandler = function(a, h){ H[a] = h; try { orig(a, h); } catch(e) {} };
  } catch(e) {}
  function media(){
    var m = document.querySelectorAll('video,audio'), best = null;
    for (var i = 0; i < m.length; i++) {
      if (!m[i].paused && !m[i].ended) return m[i];
      if (m[i].currentSrc && (!best || (m[i].duration || 0) > (best.duration || 0))) best = m[i];
    }
    return best;
  }
  function report(){
    if (!B) return;
    var el = media(), p = !!(el && !el.paused && !el.ended && el.readyState > 2);
    var md = null; try { md = navigator.mediaSession && navigator.mediaSession.metadata; } catch(e) {}
    var title = (md && md.title) || document.title || location.hostname;
    var artist = (md && md.artist) || location.hostname;
    var art = '';
    if (md && md.artwork && md.artwork.length) art = md.artwork[md.artwork.length - 1].src || '';
    if (!art) { var og = document.querySelector('meta[property="og:image"]'); if (og) art = og.content || ''; }
    if (art) try { art = new URL(art, location.href).href; } catch(e) {}
    var dur = el && isFinite(el.duration) ? Math.round(el.duration * 1000) : -1;
    var pos = el ? Math.round(el.currentTime * 1000) : 0;
    var key = [p, title, artist, art, dur, Math.round(pos / 5000)].join('|');
    if (key === last) return; last = key;
    try { B.state(p, title, artist, art, dur, pos, !!H.nexttrack, !!H.previoustrack); } catch(e) {}
  }
  ['play','playing','pause','ended','emptied','loadedmetadata','seeked','ratechange'].forEach(function(t){ document.addEventListener(t, function(){ setTimeout(report, 50); }, true); });
  setInterval(report, 1500); // titles/artwork change after navigation inside the SPA
  window.__mbBgPlayCmd = function(c, arg){
    if ((c === 'next' || c === 'prev') && H[c === 'next' ? 'nexttrack' : 'previoustrack']) { H[c === 'next' ? 'nexttrack' : 'previoustrack']({action: c}); return; }
    var el = media(); if (!el) return;
    // the site's own handlers keep its player UI in sync (YouTube); el.play() is the fallback
    if (c === 'pause') { if (H.pause) H.pause({action: 'pause'}); else el.pause(); }
    else if (c === 'play') { if (H.play) H.play({action: 'play'}); else { var r = el.play(); if (r && r.catch) r.catch(function(){}); } }
    else if (c === 'seek') el.currentTime = arg / 1000;
    else if (c === 'next') el.currentTime = Math.min(el.duration || 0, el.currentTime + 10);
    else if (c === 'prev') el.currentTime = Math.max(0, el.currentTime - 10);
    setTimeout(report, 100);
  };
})();
""".trimIndent()

    /** Set by the Activity: runs a command ("play"/"pause"/"next"/"prev"/"seek") in the tab that is playing. */
    /** Mirrors Store.bgPlay (BgWebView reads it on every window visibility change). */
    @Volatile var enabled = true

    @Volatile var onCommand: ((String, Long) -> Unit)? = null
    /** Set by the Activity: downloads artwork through the engine (so it uses the same proxy as the page). */
    @Volatile var loadArt: ((String) -> android.graphics.Bitmap?)? = null

    class State(val playing: Boolean, val title: String, val artist: String, val art: String,
                val duration: Long, val position: Long, val hasNext: Boolean, val hasPrev: Boolean)
    @Volatile var state = State(false, "", "", "", -1, 0, false, false)
    val playing get() = state.playing

    fun update(ctx: Context, s: State) {
        state = s
        val i = Intent(ctx, BgPlayService::class.java)
        if (s.playing || BgPlayService.running) {
            try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) } catch (_: Exception) {}
        }
    }

    fun stop(ctx: Context) { state = State(false, "", "", "", -1, 0, false, false); ctx.stopService(Intent(ctx, BgPlayService::class.java)) }
}

/**
 * When the app goes to the background the window turns GONE/INVISIBLE and WebView tells Chromium the page is hidden:
 * Chromium then pauses video (whatever the page's own JS thinks). While background playback is on, keep it "visible".
 */
class BgWebView(ctx: Context) : android.webkit.WebView(ctx) {
    /** Set to add "Search in new tab" to the text selection toolbar. */
    var onSearch: ((String) -> Unit)? = null

    override fun startActionMode(callback: android.view.ActionMode.Callback, type: Int): android.view.ActionMode? {
        val search = onSearch
        return super.startActionMode(if (search == null) callback else SelectionMenu(this, callback, search), type)
    }

    // ---- pull-to-refresh guard (see PullGuard) ----
    private enum class Pull { IDLE, PENDING, ALLOW, BLOCK }
    @Volatile private var pull = Pull.IDLE
    private var guardPull = false

    /** True while the current gesture must not start a refresh (also until the page has answered). */
    val pullBlocked: Boolean get() = pull == Pull.PENDING || pull == Pull.BLOCK

    /** Call before the first load. */
    fun installPullGuard() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun touch(block: Boolean) { if (pull == Pull.PENDING) pull = if (block) Pull.BLOCK else Pull.ALLOW }
        }, PullGuard.BRIDGE)
        WebViewCompat.addDocumentStartJavaScript(this, PullGuard.script, setOf("*"))
        guardPull = true
    }

    // Stays IDLE at ACTION_DOWN when SwipeRefreshLayout looks at it (parents go first), or it would drop the gesture
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            // Only web pages: elsewhere the script may not run and no answer would ever come
            MotionEvent.ACTION_DOWN -> pull = if (guardPull && url?.startsWith("http") == true) Pull.PENDING else Pull.IDLE
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pull = Pull.IDLE
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (BgPlay.enabled) android.view.View.VISIBLE else visibility)
    }
}

class BgPlayBridge(private val ctx: Context, private val tab: Tab, private val onPlaying: (Tab) -> Unit) {
    private val h = Handler(Looper.getMainLooper())
    @android.webkit.JavascriptInterface
    fun state(playing: Boolean, title: String, artist: String, art: String, duration: Long, position: Long, hasNext: Boolean, hasPrev: Boolean) {
        h.post {
            if (playing) onPlaying(tab)
            BgPlay.update(ctx.applicationContext, BgPlay.State(playing, title, artist, art, duration, position, hasNext, hasPrev))
        }
    }
}

/** Foreground media notification (MediaStyle + MediaSession: lock screen, quick settings player, headset buttons). */
class BgPlayService : Service() {
    private var session: android.media.session.MediaSession? = null
    private val io = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val h = Handler(Looper.getMainLooper())
    private var artUrl = ""
    private var artBmp: android.graphics.Bitmap? = null

    override fun onBind(i: Intent?): IBinder? = null

    private fun cmd(c: String, arg: Long = 0) { BgPlay.onCommand?.invoke(c, arg) }

    private fun ensureSession(): android.media.session.MediaSession {
        session?.let { return it }
        val ms = android.media.session.MediaSession(this, "MagicBrowserBgPlay")
        ms.setCallback(object : android.media.session.MediaSession.Callback() {
            override fun onPlay() = cmd("play")
            override fun onPause() = cmd("pause")
            override fun onSkipToNext() = cmd("next")
            override fun onSkipToPrevious() = cmd("prev")
            override fun onSeekTo(pos: Long) = cmd("seek", pos)
            override fun onStop() = close()
        })
        ms.setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        ms.isActive = true
        session = ms
        return ms
    }

    private fun close() {
        cmd("pause")
        BgPlay.state = BgPlay.State(false, "", "", "", -1, 0, false, false)
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        when (i?.action) {
            ACTION_TOGGLE -> cmd(if (BgPlay.playing) "pause" else "play")
            ACTION_NEXT -> cmd("next")
            ACTION_PREV -> cmd("prev")
            ACTION_CLOSE -> { close(); return START_NOT_STICKY }
        }
        val st = BgPlay.state
        val ms = ensureSession()
        ms.setPlaybackState(android.media.session.PlaybackState.Builder()
            .setActions(android.media.session.PlaybackState.ACTION_PLAY or android.media.session.PlaybackState.ACTION_PAUSE or
                android.media.session.PlaybackState.ACTION_PLAY_PAUSE or android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT or
                android.media.session.PlaybackState.ACTION_SKIP_TO_PREVIOUS or android.media.session.PlaybackState.ACTION_STOP or
                (if (st.duration > 0) android.media.session.PlaybackState.ACTION_SEEK_TO else 0L))
            .setState(if (st.playing) android.media.session.PlaybackState.STATE_PLAYING else android.media.session.PlaybackState.STATE_PAUSED,
                st.position, if (st.playing) 1f else 0f)
            .build())
        val meta = android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, st.title)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, st.artist)
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, st.duration)
        if (st.art == artUrl) artBmp?.let { meta.putBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART, it) }
        ms.setMetadata(meta.build())
        if (st.art.isNotEmpty() && st.art != artUrl) { // fetch artwork once per URL, then refresh the notification
            artUrl = st.art; artBmp = null
            val u = st.art
            io.execute {
                val b = try { BgPlay.loadArt?.invoke(u) } catch (_: Throwable) { null }
                h.post { if (u == artUrl && b != null) { artBmp = b; if (running) startService(Intent(this, BgPlayService::class.java)) } }
            }
        }

        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.bgplay_channel), NotificationManager.IMPORTANCE_LOW))
        val flag = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun svc(code: Int, act: String) = PendingIntent.getService(this, code, Intent(this, BgPlayService::class.java).setAction(act), flag)
        fun action(icon: Int, text: Int, pi: PendingIntent) =
            Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), getString(text), pi).build()
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(R.drawable.ic_play_circle)
            .setContentTitle(st.title.ifEmpty { getString(R.string.bgplay_channel) })
            .setContentText(st.artist.ifEmpty { getString(if (st.playing) R.string.bgplay_playing else R.string.bgplay_paused) })
            .setSubText(getString(if (st.playing) R.string.bgplay_playing else R.string.bgplay_paused))
            .setContentIntent(ms.controller.sessionActivity)
            .setDeleteIntent(svc(2, ACTION_CLOSE))
            .setOngoing(st.playing).setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(R.drawable.ic_skip_previous, R.string.bgplay_prev, svc(3, ACTION_PREV)))
            .addAction(if (st.playing) action(R.drawable.ic_pause, R.string.bgplay_pause, svc(1, ACTION_TOGGLE))
                       else action(R.drawable.ic_play, R.string.bgplay_play, svc(1, ACTION_TOGGLE)))
            .addAction(action(R.drawable.ic_skip_next, R.string.bgplay_next, svc(4, ACTION_NEXT)))
            .addAction(action(R.drawable.ic_close_media, R.string.bgplay_close, svc(2, ACTION_CLOSE)))
            .setStyle(Notification.MediaStyle().setMediaSession(ms.sessionToken).setShowActionsInCompactView(0, 1, 2))
        if (st.art == artUrl) artBmp?.let { b.setLargeIcon(it) }
        val n = b.build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
        } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        running = true
        // paused: keep the notification (so Play works) but let the system reclaim the process if it needs to
        if (!st.playing) stopForeground(STOP_FOREGROUND_DETACH)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        h.removeCallbacksAndMessages(null)
        io.shutdown()
        session?.run { isActive = false; release() }; session = null
        getSystemService(NotificationManager::class.java).cancel(ID)
        super.onDestroy()
    }

    companion object {
        const val ACTION_TOGGLE = "com.huskydg.vnptbrowser.action.BGPLAY_TOGGLE"
        const val ACTION_NEXT = "com.huskydg.vnptbrowser.action.BGPLAY_NEXT"
        const val ACTION_PREV = "com.huskydg.vnptbrowser.action.BGPLAY_PREV"
        const val ACTION_CLOSE = "com.huskydg.vnptbrowser.action.BGPLAY_CLOSE"
        private const val CH = "bg_play"
        private const val ID = 8
        @Volatile var running = false
    }
}
