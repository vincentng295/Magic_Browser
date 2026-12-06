package com.huskydg.vnptbrowser

/** Trang "Tab mới" cục bộ: ô tìm kiếm + lối tắt (bookmark rồi tới trang gần đây). */
object NewTabPage {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    fun html(store: Store): String {
        val seen = HashSet<String>()
        val tiles = (store.bookmarks() + store.history()).filter { seen.add(hostOf(it.url)) }.take(8)
        val sb = StringBuilder()
        for (e in tiles) {
            val label = e.title.ifBlank { hostOf(e.url) }
            sb.append("<a class=tile href=\"").append(esc(e.url)).append("\"><div class=ico>")
                .append(esc(label.take(1).uppercase())).append("</div><div class=t>")
                .append(esc(label)).append("</div></a>")
        }
        val action = Store.SEARCH_ACTIONS[store.searchEngine.coerceIn(0, 2)]
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><style>
:root{--bg:#fff;--fg:#1b1b1b;--card:#eef3fa;--blue:#0055A5}
@media(prefers-color-scheme:dark){:root{--bg:#121820;--fg:#e8eef6;--card:#1d2733}}
body{margin:0;background:var(--bg);color:var(--fg);font-family:sans-serif;text-align:center}
.logo{width:72px;height:72px;border-radius:50%;background:var(--blue);margin:48px auto 8px}
h1{font-size:20px;color:var(--blue);margin:0}
form{margin:20px 16px}
input{width:100%;box-sizing:border-box;padding:12px 18px;border-radius:24px;border:1px solid #8aa;font-size:16px;background:var(--card);color:var(--fg)}
.grid{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;padding:8px 16px}
a{text-decoration:none;color:var(--fg)}
.tile{display:block;background:var(--card);border-radius:12px;padding:10px 4px;min-width:0}
.ico{width:36px;height:36px;border-radius:50%;background:var(--blue);color:#fff;line-height:36px;margin:0 auto 6px;font-weight:bold}
.t{font-size:12px;overflow:hidden;white-space:nowrap;text-overflow:ellipsis;padding:0 4px}
</style></head><body>
<div class="logo"></div><h1>VNPT Serverless Browser</h1>
<form action="$action" method="get"><input name="q" placeholder="Tìm kiếm hoặc nhập địa chỉ" autocomplete="off"></form>
<div class="grid">$sb</div></body></html>"""
    }

    private fun hostOf(u: String) = try { java.net.URI(u).host ?: u } catch (e: Exception) { u }
}
