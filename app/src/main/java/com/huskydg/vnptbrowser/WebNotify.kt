package com.huskydg.vnptbrowser

import android.app.*
import android.content.*
import android.os.*
import android.webkit.JavascriptInterface
import java.util.concurrent.Executors

/**
 * Web notifications (Notification API). Android WebView has no Notification API and no Push API, so:
 *  - a document-start script (top frame only) defines window.Notification, Notification.requestPermission,
 *    ServiceWorkerRegistration.showNotification / getNotifications and patches permissions.query({name:'notifications'});
 *  - [WebNotifyBridge] asks the user once per site (stored in Store) and posts a real Android notification;
 *  - tapping it brings the tab back and fires the page's onclick.
 * Only pages that are alive can notify: there is no Web Push (no FCM / UnifiedPush) behind this.
 */
object WebNotify {
    const val bridgeName = "__mbNotify"
    const val ACTION = "com.huskydg.vnptbrowser.action.WEB_NOTIFY"
    const val EXTRA_ID = "mbn_id"
    private const val CH = "web_notify"

    val script = """
(function(){
  if (window.top !== window || window.__mbNotifyOn) return; window.__mbNotifyOn = true;
  var B = window.$bridgeName; if (!B) return;
  var seq = 0, live = {}, reqs = {};
  function perm(){ try { return String(B.permission()); } catch(e) { return 'default'; } }
  function abs(u){ try { return u ? new URL(u, location.href).href : ''; } catch(e) { return ''; } }
  function fire(n, type){
    var ev; try { ev = new Event(type); } catch(e) { return; }
    try { n.dispatchEvent(ev); } catch(e) {}
    var h = n['on' + type]; if (typeof h === 'function') { try { h.call(n, ev); } catch(e) { setTimeout(function(){ throw e; }); } }
  }
  function define(n, k, v){ Object.defineProperty(n, k, {value: v, enumerable: true, configurable: true}); }
  function create(n, id, title, o){
    define(n, 'title', String(title)); define(n, 'body', o.body == null ? '' : String(o.body));
    define(n, 'tag', o.tag == null ? '' : String(o.tag)); define(n, 'icon', abs(o.icon));
    define(n, 'image', abs(o.image)); define(n, 'data', o.data === undefined ? null : o.data);
    define(n, 'dir', o.dir || 'auto'); define(n, 'lang', o.lang || '');
    define(n, 'silent', o.silent == null ? null : !!o.silent); define(n, 'requireInteraction', !!o.requireInteraction);
    define(n, 'timestamp', o.timestamp || Date.now());
    n.onclick = n.onshow = n.onclose = n.onerror = null;
    n.__id = id;
  }
  class MbNotification extends EventTarget {
    constructor(title, o){
      super();
      if (arguments.length < 1) throw new TypeError("Failed to construct 'Notification': 1 argument required, but only 0 present.");
      o = o || {}; var id = ++seq, self = this;
      create(self, id, title, o);
      define(self, 'close', function(){ if (!live[id]) return; delete live[id]; try { B.close(id); } catch(e) {} setTimeout(function(){ fire(self, 'close'); }); });
      if (perm() === 'granted') {
        live[id] = self;
        try { B.show(id, self.title, self.body, self.icon, self.tag, !!o.silent); } catch(e) {}
        setTimeout(function(){ fire(self, 'show'); });
      } else setTimeout(function(){ fire(self, 'error'); });
    }
    static get permission(){ return perm(); }
    static get maxActions(){ return 0; }
    static requestPermission(cb){
      return new Promise(function(res){
        var p = perm();
        function done(s){ if (typeof cb === 'function') { try { cb(s); } catch(e) {} } res(s); }
        if (p !== 'default') return done(p);
        var id = ++seq; reqs[id] = done; try { B.request(id); } catch(e) { delete reqs[id]; done('denied'); }
      });
    }
  }
  window.Notification = MbNotification;
  // the app calls these
  window.__mbNotifyRes = function(id, s){ var f = reqs[id]; delete reqs[id]; if (f) f(s); };
  window.__mbNotifyEvent = function(id, type){
    var n = live[id]; if (!n) return;
    if (type === 'close') delete live[id];
    else if (type === 'click') { try { window.focus(); } catch(e) {} }
    fire(n, type);
  };
  // Service Worker registrations: showNotification works like the constructor (no 'notificationclick' in the worker)
  try {
    var R = window.ServiceWorkerRegistration && ServiceWorkerRegistration.prototype;
    if (R) {
      R.showNotification = function(title, o){
        return new Promise(function(res, rej){
          if (perm() !== 'granted') return rej(new TypeError('No notification permission has been granted for this origin.'));
          res(void new MbNotification(title, o));
        });
      };
      R.getNotifications = function(f){
        var t = f && f.tag, out = [];
        for (var k in live) if (!t || live[k].tag === t) out.push(live[k]);
        return Promise.resolve(out);
      };
    }
  } catch(e) {}
  try {
    var P = navigator.permissions, q = P && P.query && P.query.bind(P);
    if (q) P.query = function(d){
      if (d && d.name === 'notifications') {
        var s = perm(), st = s === 'default' ? 'prompt' : s, et = new EventTarget();
        var r = {name: 'notifications', onchange: null, addEventListener: et.addEventListener.bind(et), removeEventListener: et.removeEventListener.bind(et), dispatchEvent: et.dispatchEvent.bind(et)};
        Object.defineProperty(r, 'state', {get: function(){ var p = perm(); return p === 'default' ? 'prompt' : p; }});
        return Promise.resolve(r);
      }
      return q(d);
    };
  } catch(e) {}
})();
""".trimIndent()

    /** Notification id -> the tab that owns it (to bring it back when tapped). */
    val owners = java.util.concurrent.ConcurrentHashMap<Int, Pair<Tab, Int>>() // notification id -> (tab, js id)

    private fun channel(ctx: Context, name: String) {
        if (Build.VERSION.SDK_INT < 26) return
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, name, NotificationManager.IMPORTANCE_DEFAULT))
    }

    /** nid is stable per (tab, tag): a second notification with the same tag replaces the first, like in browsers. */
    fun nid(tab: Tab, jsId: Int, tag: String) = if (tag.isEmpty()) (System.identityHashCode(tab) * 31 + jsId) else (System.identityHashCode(tab) * 31 + tag.hashCode())

    fun post(ctx: Context, activity: Class<*>, tab: Tab, jsId: Int, host: String, title: String, body: String, tag: String, silent: Boolean, icon: android.graphics.Bitmap?, channelName: String) {
        channel(ctx, channelName)
        val id = nid(tab, jsId, tag)
        owners[id] = tab to jsId
        val open = Intent(ctx, activity).setAction(ACTION).putExtra(EXTRA_ID, id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val del = PendingIntent.getBroadcast(ctx, id, Intent(ctx, WebNotifyDismiss::class.java).putExtra(EXTRA_ID, id).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CH) else @Suppress("DEPRECATION") Notification.Builder(ctx))
            .setSmallIcon(R.drawable.ic_notifications).setContentTitle(title).setSubText(host)
            .setContentIntent(pi).setDeleteIntent(del).setAutoCancel(true)
            .setStyle(Notification.BigTextStyle().bigText(body))
        if (body.isNotEmpty()) b.setContentText(body)
        if (icon != null) b.setLargeIcon(icon)
        if (silent) { if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") b.setDefaults(0) else b.setOnlyAlertOnce(true) }
        else if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") b.setDefaults(Notification.DEFAULT_ALL)
        try { ctx.getSystemService(NotificationManager::class.java).notify(id, b.build()) } catch (_: Exception) {}
    }

    fun cancel(ctx: Context, tab: Tab, jsId: Int, tag: String = "") {
        // a close() only knows the JS id; the tag, if any, was part of the notification id
        val ids = owners.filter { it.value.first === tab && it.value.second == jsId }.keys
        ids.forEach { owners.remove(it); ctx.getSystemService(NotificationManager::class.java).cancel(it) }
    }
}

/** The user swiped the notification away: tell the page ('close' event). */
class WebNotifyDismiss : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val (tab, js) = WebNotify.owners.remove(i.getIntExtra(WebNotify.EXTRA_ID, 0)) ?: return
        Handler(Looper.getMainLooper()).post { tab.web.evaluateJavascript("window.__mbNotifyEvent&&__mbNotifyEvent($js,'close')", null) }
    }
}

/**
 * JS side of [WebNotify]. Called on a WebView thread: the site is always taken from the tab (never from the page),
 * so a page cannot ask for, or use, another site's permission.
 */
class WebNotifyBridge(
    private val ctx: Context, private val activity: Class<*>, private val tab: Tab, private val store: () -> Store,
    private val ask: (host: String, cb: (Boolean) -> Unit) -> Unit, private val channelName: String
) {
    private val h = Handler(Looper.getMainLooper())
    private fun host() = hostName(tab.url).removePrefix("www.")
    private fun web() = tab.url.startsWith("http")

    @JavascriptInterface fun permission(): String = if (web()) store().notifState(host()) else "denied"

    @JavascriptInterface fun request(id: Int) {
        h.post {
            val host = host()
            fun reply(s: String) = tab.web.evaluateJavascript("window.__mbNotifyRes&&__mbNotifyRes($id,'$s')", null)
            if (!web()) { reply("denied"); return@post }
            when (store().notifState(host)) {
                "granted" -> reply("granted")
                "denied" -> reply("denied")
                else -> ask(host) { ok -> store().setNotif(host, ok); reply(if (ok) "granted" else "denied") }
            }
        }
    }

    @JavascriptInterface fun show(id: Int, title: String, body: String, icon: String, tag: String, silent: Boolean) {
        val host = host()
        if (!web() || store().notifState(host) != "granted") return
        Executors.newSingleThreadExecutor().execute {
            val bmp = try { if (icon.startsWith("http")) BgPlay.loadArt?.invoke(icon) else null } catch (_: Exception) { null }
            WebNotify.post(ctx, activity, tab, id, host, title.take(200), body.take(1000), tag.take(100), silent, bmp, channelName)
        }
    }

    @JavascriptInterface fun close(id: Int) { WebNotify.cancel(ctx, tab, id) }
}
