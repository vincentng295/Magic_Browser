package com.huskydg.vnptbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val title: String, val url: String)

/** Stores settings, bookmarks and history in the app's SharedPreferences. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("vnpt", Context.MODE_PRIVATE)

    var workerHost: String
        get() = sp.getString("worker", "http-proxy.thevi917.workers.dev")!!
        set(v) = sp.edit().putString("worker", v).apply()
    var forcedIp: String
        get() = sp.getString("ip", "172.67.168.158")!!
        set(v) = sp.edit().putString("ip", v).apply()
    /** 0 = Compat (MITM rewrite), 1 = Blind (end-to-end TLS through a TCP-relay Worker) */
    var mode: Int
        get() = sp.getInt("mode", 0)
        set(v) = sp.edit().putInt("mode", v).apply()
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
    fun addDownload(name: String, uri: String) {
        val l = downloads(); l.add(0, Entry(name, uri)); save("downloads", l.take(200))
    }
    fun removeDownload(uri: String) { save("downloads", downloads().filter { it.url != uri }) }

    companion object {
        const val REPO_URL = "https://github.com/vincentng295/Magic_Browser"
        const val HOME_DEFAULT = "https://duckduckgo.com/"
        val MODE_NAMES = listOf("Compat", "Blind")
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
        l.add(0, Entry(title.ifBlank { url }, url)); save("bookmarks", l); return true
    }

    fun removeBookmark(url: String) { save("bookmarks", bookmarks().filter { it.url != url }) }
    fun removeHistory(url: String) { save("history", history().filter { it.url != url }) }
    fun clearHistory() { sp.edit().remove("history").apply() }

    fun addHistory(title: String, url: String) {
        if (!url.startsWith("http")) return
        val l = history()
        l.removeAll { it.url == url }
        l.add(0, Entry(title.ifBlank { url }, url))
        while (l.size > 500) l.removeAt(l.lastIndex)
        save("history", l)
    }

    private fun load(k: String): MutableList<Entry> {
        val a = JSONArray(sp.getString(k, "[]"))
        return MutableList(a.length()) { val o = a.getJSONObject(it); Entry(o.getString("t"), o.getString("u")) }
    }

    private fun save(k: String, l: List<Entry>) {
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("t", it.title).put("u", it.url)) }
        sp.edit().putString(k, a.toString()).apply()
    }
}
