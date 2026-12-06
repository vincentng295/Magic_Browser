package com.huskydg.vnptbrowser

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Entry(val title: String, val url: String)

/** Lưu cài đặt, bookmark, lịch sử trong SharedPreferences của app. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("vnpt", Context.MODE_PRIVATE)

    var workerHost: String
        get() = sp.getString("worker", "http-proxy.thevi917.workers.dev")!!
        set(v) = sp.edit().putString("worker", v).apply()
    var forcedIp: String
        get() = sp.getString("ip", "172.67.168.158")!!
        set(v) = sp.edit().putString("ip", v).apply()
    var home: String
        get() = sp.getString("home", "https://example.com")!!
        set(v) = sp.edit().putString("home", v).apply()
    var desktop: Boolean
        get() = sp.getBoolean("desktop", false)
        set(v) = sp.edit().putBoolean("desktop", v).apply()

    fun bookmarks() = load("bookmarks")
    fun history() = load("history")

    fun isBookmarked(url: String) = bookmarks().any { it.url == url }

    /** @return true nếu vừa thêm, false nếu vừa bỏ. */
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
