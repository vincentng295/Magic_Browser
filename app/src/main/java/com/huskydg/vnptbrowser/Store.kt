package com.huskydg.vnptbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** ts = creation/visit time (ms, 0 = unknown/legacy), size = bytes (downloads), folder = bookmark folder key, src = source host (downloads). */
data class Entry(
    val title: String, val url: String,
    val ts: Long = 0L, val size: Long = 0L, val folder: String = "", val src: String = ""
)

/** Stores settings, bookmarks and history in the app's SharedPreferences. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("vnpt", Context.MODE_PRIVATE)

    var workerHost: String
        get() = sp.getString("worker", "http-proxy.thevi917.workers.dev")!!
        set(v) = sp.edit().putString("worker", v).apply()
    var forcedIp: String
        get() = sp.getString("ip", OUTBOUND_DEFAULT)!!
        set(v) = sp.edit().putString("ip", v).apply()
    /** What the engine actually connects to: the Outbound domain, or the Worker's own host when that field is left empty. */
    val outboundHost: String
        get() = forcedIp.trim().ifEmpty { workerHost.trim() }
    /** 0 = Compat (MITM rewrite), 1 = Blind (end-to-end TLS through a TCP-relay Worker) */
    var mode: Int
        get() = sp.getInt("mode", 0)
        set(v) = sp.edit().putInt("mode", v).apply()
    /** Upstream proxy for HTTP / SOCKS5 modes (no Worker, no engine). */
    var proxyHost: String
        get() = sp.getString("pxhost", "") ?: ""
        set(v) = sp.edit().putString("pxhost", v).apply()
    var proxyPort: Int
        get() = sp.getInt("pxport", 0)
        set(v) = sp.edit().putInt("pxport", v).apply()
    var proxyUser: String
        get() = sp.getString("pxuser", "") ?: ""
        set(v) = sp.edit().putString("pxuser", v).apply()
    var proxyPass: String
        get() = sp.getString("pxpass", "") ?: ""
        set(v) = sp.edit().putString("pxpass", v).apply()
    /** Optional shared secret for Blind mode (must match SECRET in worker.js) */
    var workerSecret: String
        get() = sp.getString("secret", "")!!
        set(v) = sp.edit().putString("secret", v).apply()
    var home: String
        get() = sp.getString("home", HOME_DEFAULT)!!.let { if (it == "https://example.com") HOME_DEFAULT else it }
        set(v) = sp.edit().putString("home", v).apply()
    /** True once the first-run "host your own server" notice has been shown. */
    var welcomed: Boolean
        get() = sp.getBoolean("welcomed", false)
        set(v) = sp.edit().putBoolean("welcomed", v).apply()
    var desktop: Boolean
        get() = sp.getBoolean("desktop", false)
        set(v) = sp.edit().putBoolean("desktop", v).apply()

    /** Hide the real IPs from WebRTC (see WebRtcGuard). Real WebRTC connections don't work while on. */
    var webrtcGuard: Boolean
        get() = sp.getBoolean("rtcguard", true)
        set(v) = sp.edit().putBoolean("rtcguard", v).apply()

    /** CthulhuJs fingerprint spoofing (see Cthulhu). Off by default: it can break picky sites. */
    var cthulhu: Boolean
        get() = sp.getBoolean("cthulhu", false)
        set(v) = sp.edit().putBoolean("cthulhu", v).apply()
    /** Stable per-install seed so the spoofed fingerprint doesn't change on every page load. */
    val cthulhuSeed: Int
        get() = sp.getInt("cthseed", 0).let { s ->
            if (s != 0) s else (1..Int.MAX_VALUE).random().also { sp.edit().putInt("cthseed", it).apply() }
        }
    /** Safe mode: keeps real values where possible (UA, WebGL renderer) and only adds small noise. */
    var cthulhuSafe: Boolean
        get() = sp.getBoolean("cthsafe", true)
        set(v) = sp.edit().putBoolean("cthsafe", v).apply()
    /** CthulhuJs cheaters turned off by the user (names like "canvas"). */
    var cthulhuOff: Set<String>
        get() = sp.getString("cthoff", null)?.split(",")?.filter { it.isNotBlank() }?.toSet() ?: Cthulhu.DEFAULT_OFF
        set(v) = sp.edit().putString("cthoff", v.joinToString(",")).apply()
    fun newCthulhuSeed() { sp.edit().putInt("cthseed", (1..Int.MAX_VALUE).random()).apply() }

    /** Third-party cookies in WebView (off by default, like Chrome's "blocked"). */
    var thirdPartyCookies: Boolean
        get() = sp.getBoolean("cookies3p", false)
        set(v) = sp.edit().putBoolean("cookies3p", v).apply()

    var searchEngine: Int
        get() = sp.getInt("search", 0)
        set(v) = sp.edit().putInt("search", v).apply()
    /** 0 = follow system, 1 = light, 2 = dark */
    var darkMode: Int
        get() = sp.getInt("dark", 0)
        set(v) = sp.edit().putInt("dark", v).apply()
    var textZoom: Int
        get() = sp.getInt("zoom", 100)
        set(v) = sp.edit().putInt("zoom", v).apply()

    fun downloads() = load("downloads")
    fun addDownload(name: String, uri: String, size: Long = 0L, src: String = "") {
        val l = downloads(); l.add(0, Entry(name, uri, System.currentTimeMillis(), size, "", src)); save("downloads", l.take(200))
    }
    fun removeDownload(uri: String) { save("downloads", downloads().filter { it.url != uri }) }
    fun clearDownloads() { sp.edit().remove("downloads").apply() }

    companion object {
        const val OUTBOUND_DEFAULT = "alpha-rigel-core.huskydg.dpdns.org"
        const val REPO_URL = "https://github.com/vincentng295/Magic_Browser"
        const val HOME_DEFAULT = "https://duckduckgo.com/"
        const val F_MOBILE = "mobile"
        const val F_BAR = "bar"
        const val F_OTHER = "other"
        val DEFAULT_FOLDERS = listOf(F_MOBILE, F_BAR, F_OTHER)
        const val CUSTOM_PREFIX = "c:"
        const val MODE_DIRECT = 2
        const val MODE_HTTP = 3
        const val MODE_SOCKS = 4
        val MODE_NAMES = listOf("Compat", "Blind", "Direct", "HTTP", "SOCKS5")
        val SEARCH_NAMES = listOf("DuckDuckGo", "Google", "Bing")
        val SEARCH_ACTIONS = listOf("https://duckduckgo.com/", "https://www.google.com/search", "https://www.bing.com/search")
    }

    fun bookmarks() = load("bookmarks")
    fun history() = load("history")

    fun isBookmarked(url: String) = bookmarks().any { it.url == url }

    /** @return true if just added, false if just removed. */
    fun toggleBookmark(title: String, url: String): Boolean {
        val l = bookmarks()
        val i = l.indexOfFirst { it.url == url }
        if (i >= 0) { l.removeAt(i); save("bookmarks", l); return false }
        l.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis(), 0L, F_MOBILE)); save("bookmarks", l); return true
    }

    // ---- bookmark folders: 3 built-in keys + user folders stored as "c:<name>" ----
    fun folderOf(e: Entry) = e.folder.ifBlank { F_MOBILE }
    fun customFolders(): List<String> {
        val a = JSONArray(sp.getString("bfolders", "[]"))
        return List(a.length()) { a.getString(it) }
    }
    fun allFolders() = DEFAULT_FOLDERS + customFolders()
    fun bookmarksIn(key: String) = bookmarks().filter { folderOf(it) == key }
    private fun saveFolders(l: List<String>) { sp.edit().putString("bfolders", JSONArray(l).toString()).apply() }
    /** @return the new folder key, or null if the name is blank or already used */
    fun addFolder(name: String): String? {
        val n = name.trim(); if (n.isEmpty()) return null
        val key = CUSTOM_PREFIX + n
        val l = customFolders(); if (key in l) return null
        saveFolders(l + key); return key
    }
    fun renameFolder(key: String, name: String): Boolean {
        val n = name.trim(); val nk = CUSTOM_PREFIX + n
        val l = customFolders()
        if (n.isEmpty() || key !in l || (nk != key && nk in l)) return false
        saveFolders(l.map { if (it == key) nk else it })
        save("bookmarks", bookmarks().map { if (folderOf(it) == key) it.copy(folder = nk) else it })
        return true
    }
    /** Deletes the folder together with the bookmarks inside it. */
    fun deleteFolder(key: String) {
        saveFolders(customFolders().filter { it != key })
        save("bookmarks", bookmarks().filter { folderOf(it) != key })
    }
    fun moveBookmark(url: String, key: String) {
        save("bookmarks", bookmarks().map { if (it.url == url) it.copy(folder = key) else it })
    }

    fun removeBookmark(url: String) { save("bookmarks", bookmarks().filter { it.url != url }) }
    fun removeHistory(url: String) { save("history", history().filter { it.url != url }) }
    fun clearHistory() { sp.edit().remove("history").apply() }

    fun addHistory(title: String, url: String) {
        if (!url.startsWith("http")) return
        val l = history()
        l.removeAll { it.url == url }
        l.add(0, Entry(title.ifBlank { url }, url, System.currentTimeMillis()))
        while (l.size > 500) l.removeAt(l.lastIndex)
        save("history", l)
    }

    private fun load(k: String): MutableList<Entry> {
        val a = JSONArray(sp.getString(k, "[]"))
        return MutableList(a.length()) {
            val o = a.getJSONObject(it)
            Entry(o.getString("t"), o.getString("u"), o.optLong("d", 0L), o.optLong("s", 0L), o.optString("f", ""), o.optString("h", ""))
        }
    }

    private fun save(k: String, l: List<Entry>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url).put("d", it.ts).put("s", it.size).put("f", it.folder).put("h", it.src)) }
        sp.edit().putString(k, a.toString()).apply()
    }
}
