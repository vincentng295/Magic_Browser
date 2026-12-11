package com.huskydg.vnptbrowser

import android.content.Context
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger

/**
 * uBlock Origin's static network filtering engine (GPLv3, see /ubo) running in QuickJS.
 * WebView can't run extensions, so MainActivity asks [shouldBlock] from shouldInterceptRequest.
 * One engine per process (lists are shared by every profile); each profile only switches it on or off.
 */
object AdBlock {
    /** Bump when assets/ubo/ubo.js changes: compiled list caches from older bundles are dropped. */
    private const val VERSION = "2"
    private const val UPDATE_EVERY_MS = 3L * 24 * 3600 * 1000

    class ListDef(val id: String, val name: String, val url: String)

    // The default lists of uBlock Origin (same sources as its assets.json)
    val LISTS = listOf(
        ListDef("ublock-filters", "uBlock filters", "https://ublockorigin.github.io/uAssets/filters/filters.txt"),
        ListDef("ublock-badware", "uBlock filters - Badware risks", "https://ublockorigin.github.io/uAssets/filters/badware.txt"),
        ListDef("ublock-privacy", "uBlock filters - Privacy", "https://ublockorigin.github.io/uAssets/filters/privacy.txt"),
        ListDef("ublock-quick-fixes", "uBlock filters - Quick fixes", "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt"),
        ListDef("ublock-unbreak", "uBlock filters - Unbreak", "https://ublockorigin.github.io/uAssets/filters/unbreak.txt"),
        ListDef("easylist", "EasyList", "https://ublockorigin.github.io/uAssets/thirdparties/easylist.txt"),
        ListDef("easyprivacy", "EasyPrivacy", "https://ublockorigin.github.io/uAssets/thirdparties/easyprivacy.txt"),
        ListDef("plowe-0", "Peter Lowe's Ad and tracking server list",
            "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=1&mimetype=plaintext"),
    )

    /** 0 = not started, 1 = loading lists, 2 = ready, 3 = updating lists (still ready with the old ones), 4 = failed */
    @Volatile var state = 0; private set
    @Volatile var filters = 0; private set
    @Volatile var cosmeticFilters = 0; private set
    @Volatile var scriptletFilters = 0; private set

    /** Name of the JavascriptInterface object pages call (random per process, so pages can't look for a fixed name). */
    val bridgeName = "__ubo" + java.lang.Long.toHexString(java.util.Random().nextLong() and 0xffffffffffL)
    /** Document-start script (cosmetic filters + scriptlets) for WebViews; empty until the lists are loaded. */
    @Volatile var contentScript = ""; private set
    /** Called (on a background thread) when [contentScript] changes, so tabs can re-register it. */
    @Volatile var onContentScript: (() -> Unit)? = null
    val blocked = AtomicInteger(0)

    /** Progress of a running download, "3/8"; empty when idle. */
    @Volatile var progress = ""; private set

    val ready get() = qjs != null && (state == 2 || state == 3)

    class Hit(val url: String, val site: String, val type: String, val time: Long)
    private val hits = ArrayDeque<Hit>()
    /** The latest blocked requests, newest first. Kept in memory only. */
    fun log(): List<Hit> = synchronized(hits) { hits.toList() }
    fun clearLog() = synchronized(hits) { hits.clear() }

    // ---- shared by every profile, like the lists themselves ----
    private val prefs get() = app.getSharedPreferences("adblock", Context.MODE_PRIVATE)
    private val userFile get() = File(dir, "user-filters")
    fun listEnabled(id: String) = id !in prefs.getStringSet("disabled", emptySet())!!
    fun setListEnabled(id: String, on: Boolean) {
        val off = HashSet(prefs.getStringSet("disabled", emptySet())!!)
        if (on) off.remove(id) else off.add(id)
        prefs.edit().putStringSet("disabled", off).apply()
        reload()
    }
    fun listDownloaded(id: String) = File(dir, "$id.txt").exists()
    fun lastUpdate() = prefs.getLong("last_update", 0L)
    fun userFilters(): String = if (userFile.exists()) userFile.readText() else ""
    fun setUserFilters(text: String) { userFile.writeText(text); reload() }
    private fun reload() { scope.launch { mutex.withLock { load() } } }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    @Volatile private var qjs: QuickJs? = null
    private var started = false
    private lateinit var app: Context
    private val dir by lazy { File(app.filesDir, "ubo").apply { mkdirs() } }

    /** Idempotent: loads the engine and the lists saved on disk in the background. */
    fun init(ctx: Context) {
        synchronized(this) { if (started) return; started = true }
        app = ctx.applicationContext
        scope.launch { mutex.withLock { load() } }
    }

    private fun q(s: String) = JSONObject.quote(s)
    private fun rawFile(d: ListDef) = File(dir, d.id + ".txt")
    private fun cmpFile(d: ListDef) = File(dir, d.id + ".cmp")

    private suspend fun js(code: String): Any? = qjs!!.evaluate<Any?>(code)

    /** Creates the QuickJS engine (once), then compiles/loads whatever lists are on disk. Call with [mutex] held. */
    private suspend fun load() {
        try {
            state = 1
            if (qjs == null) {
                val e = QuickJs.create(Dispatchers.Default)
                e.function("__readFile") { args -> File(args[0] as String).readText() }
                e.function("__readAsset") { args -> app.assets.open(args[0] as String).bufferedReader().use { it.readText() } }
                e.evaluate<Any?>(app.assets.open("ubo/ubo.js").bufferedReader().use { it.readText() })
                e.evaluate<Any?>("UBO.initPSL(__readAsset('ubo/psl.dat'))")
                e.evaluate<Any?>("UBO.initResources(__readAsset('ubo/scriptlets.json'))")
                e.evaluate<Any?>("globalThis.__c = {}; 0") // never return JS objects to Kotlin
                qjs = e
            }
            val verFile = File(dir, "version")
            if (!verFile.exists() || verFile.readText() != VERSION) { // new bundle: cached compiled lists no longer apply
                dir.listFiles { f -> f.name.endsWith(".cmp") }?.forEach { it.delete() }
                verFile.writeText(VERSION)
            }
            js("globalThis.__c = {}; 0") // drop lists that have been switched off
            var any = false
            for (d in LISTS) {
                if (rawFile(d).exists()) any = true
                if (!listEnabled(d.id)) continue
                val raw = rawFile(d); if (!raw.exists()) continue
                val cmp = cmpFile(d)
                if (cmp.exists() && cmp.lastModified() >= raw.lastModified()) {
                    js("globalThis.__c[${q(d.id)}] = __readFile(${q(cmp.absolutePath)}); 0")
                } else {
                    val compiled = js("globalThis.__c[${q(d.id)}] = UBO.compile(${q(d.name)}, __readFile(${q(raw.absolutePath)}), ${d.id.startsWith("ublock-")})") as? String ?: continue
                    cmp.writeText(compiled)
                }
            }
            if (userFilters().isNotBlank()) {
                js("globalThis.__c['user'] = UBO.compile('My filters', __readFile(${q(userFile.absolutePath)}), false); 0")
                any = true
            }
            if (any) {
                js("UBO.useCompiled(Object.values(globalThis.__c))")
                filters = (js("UBO.filterCount()") as? Number)?.toInt() ?: 0
                cosmeticFilters = (js("UBO.cosmeticCount()") as? Number)?.toInt() ?: 0
                scriptletFilters = (js("UBO.scriptletCount()") as? Number)?.toInt() ?: 0
                contentScript = js("UBO.contentScript(${q(bridgeName)})") as? String ?: ""
                state = 2
                onContentScript?.invoke()
            } else state = 0 // nothing downloaded yet: update() will fill it
        } catch (e: Throwable) { state = 4 }
    }

    /** True when the lists were never fetched or are older than a few days. */
    fun updateDue(): Boolean {
        val last = app.getSharedPreferences("adblock", Context.MODE_PRIVATE).getLong("last_update", 0L)
        return System.currentTimeMillis() - last > UPDATE_EVERY_MS || LISTS.any { listEnabled(it.id) && !rawFile(it).exists() }
    }

    /**
     * Downloads the lists (only the ones that changed, via If-Modified-Since) and reloads the engine.
     * [connect] opens a connection through the browser's own proxy settings.
     * [force] downloads every enabled list again; [done] also gets how many lists succeeded out of how many.
     */
    fun update(connect: (String) -> HttpURLConnection, force: Boolean = false, done: (ok: Boolean, got: Int, total: Int) -> Unit) {
        scope.launch {
            mutex.withLock {
                val before = state
                if (before == 2) state = 3
                var ok = false
                val wanted = LISTS.filter { listEnabled(it.id) }
                var got = 0
                try {
                    var changed = false
                    for ((i, d) in wanted.withIndex()) {
                        progress = "${i + 1}/${wanted.size}"
                        val raw = rawFile(d)
                        try {
                            val c = connect(d.url)
                            if (!force && raw.exists()) c.ifModifiedSince = raw.lastModified()
                            when (c.responseCode) {
                                200 -> {
                                    val tmp = File(dir, d.id + ".tmp")
                                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                                    if (tmp.length() > 0L && tmp.renameTo(raw)) { changed = true; ok = true; got++ } else tmp.delete()
                                }
                                304 -> { ok = true; got++ }
                            }
                            c.disconnect()
                        } catch (e: Exception) { /* keep the copy we have */ }
                    }
                    if (ok) app.getSharedPreferences("adblock", Context.MODE_PRIVATE).edit().putLong("last_update", System.currentTimeMillis()).apply()
                    if (changed || before != 2) load()
                } catch (e: Throwable) { ok = false }
                if (state == 3) state = 2
                progress = ""
                done(ok, got, wanted.size)
            }
        }
    }

    /** @param type uBO request type: script, image, stylesheet, sub_frame, xmlhttprequest, font, media, other... */
    fun shouldBlock(url: String, origin: String, type: String, record: Boolean = true): Boolean {
        val e = qjs ?: return false
        if (state != 2 && state != 3) return false
        return try {
            val r = runBlocking { e.evaluate<Any?>("UBO.match(${q(url)},${q(origin)},${q(type)})") }
            if ((r as? Number)?.toInt() != 1) return false
            blocked.incrementAndGet()
            if (record) synchronized(hits) {
                hits.addFirst(Hit(url, hostName(origin), type, System.currentTimeMillis()))
                while (hits.size > 100) hits.removeLast()
            }
            true
        } catch (t: Throwable) { false }
    }

    /** Cosmetic filters + scriptlet calls for a page, as JSON (see ubo/src/entry.js). Called from WebView's JavaScript bridge thread. */
    fun pageData(url: String, topOrigin: String): String {
        val e = qjs ?: return "{}"
        if (state != 2 && state != 3) return "{}"
        return try { runBlocking { e.evaluate<Any?>("UBO.page(${q(url)},${q(topOrigin)})") } as? String ?: "{}" } catch (t: Throwable) { "{}" }
    }

    /** Generic cosmetic selectors for the classes/ids a page has (hashes as JSON array). */
    fun genericCss(hostname: String, hashesJson: String, exceptionsJson: String): String {
        val e = qjs ?: return ""
        if (state != 2 && state != 3) return ""
        return try {
            runBlocking { e.evaluate<Any?>("UBO.generic(${q(hostname)},${q(hashesJson)},${q(exceptionsJson)})") } as? String ?: ""
        } catch (t: Throwable) { "" }
    }
}

/** The object pages talk to (as `window[AdBlock.bridgeName]`) to get what the filters do on their site. */
class AdBlockBridge(private val enabled: (pageUrl: String) -> Boolean) {
    @android.webkit.JavascriptInterface
    fun page(url: String, topOrigin: String): String = if (enabled(topOrigin.takeIf { it.startsWith("http") } ?: url)) AdBlock.pageData(url, topOrigin) else "{}"

    @android.webkit.JavascriptInterface
    fun generic(hostname: String, hashesJson: String, exceptionsJson: String): String =
        AdBlock.genericCss(hostname, hashesJson, exceptionsJson)
}
