package com.huskydg.vnptbrowser

/**
 * Local "New Tab" page in Material You style: colors come from Palette (Monet), search box of the selected engine
 * (DuckDuckGo by default) + shortcuts (bookmarks first, then recent pages).
 */
object NewTabPage {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    private val DEFAULTS = listOf(
        Entry("DuckDuckGo", "https://duckduckgo.com/"),
        Entry("Wikipedia", "https://www.wikipedia.org/"),
        Entry("GitHub", "https://github.com/"),
    )

    fun html(store: Store, p: Palette, searchHint: String): String {
        val seen = HashSet<String>()
        var tiles = (store.bookmarks() + store.history()).filter { seen.add(hostOf(it.url)) }.take(8)
        if (tiles.isEmpty()) tiles = DEFAULTS
        val pairs = listOf(
            p.primaryContainer to p.onPrimaryContainer,
            p.secondaryContainer to p.onSecondaryContainer,
            p.tertiaryContainer to p.onTertiaryContainer,
        )
        val sb = StringBuilder()
        for (e in tiles) {
            val label = e.title.ifBlank { hostOf(e.url) }
            val (bg, fg) = pairs[(hostOf(e.url).hashCode() and 0x7fffffff) % pairs.size]
            sb.append("<a class=tile href=\"").append(esc(e.url)).append("\"><div class=ico style=\"background:")
                .append(Palette.hex(bg)).append(";color:").append(Palette.hex(fg)).append("\">")
                .append(esc(label.trim().take(1).uppercase())).append("</div><div class=t>")
                .append(esc(label)).append("</div></a>")
        }
        val idx = store.searchEngine.coerceIn(0, 2)
        val action = Store.SEARCH_ACTIONS[idx]
        val name = Store.SEARCH_NAMES[idx]
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="light dark"><style>
:root{--surface:${Palette.hex(p.surface)};--on:${Palette.hex(p.onSurface)};--var:${Palette.hex(p.onSurfaceVariant)};
--sc:${Palette.hex(p.surfaceContainer)};--sch:${Palette.hex(p.surfaceContainerHigh)};--primary:${Palette.hex(p.primary)}}
*{-webkit-tap-highlight-color:transparent}
body{margin:0;background:var(--surface);color:var(--on);font-family:"Google Sans",Roboto,system-ui,sans-serif;text-align:center}
.top{padding-top:72px}
h1{font-size:34px;font-weight:500;letter-spacing:-.5px;color:var(--primary);margin:0}
.sub{font-size:13px;color:var(--var);margin-top:6px}
form{margin:36px 16px 24px;position:relative}
form svg{position:absolute;left:20px;top:50%;margin-top:-12px;width:24px;height:24px;fill:var(--var)}
input{width:100%;box-sizing:border-box;height:56px;padding:0 20px 0 56px;border-radius:28px;border:0;outline:0;
font-size:16px;background:var(--sch);color:var(--on);font-family:inherit}
input::placeholder{color:var(--var)}
input:focus{box-shadow:0 0 0 2px var(--primary)}
.card{margin:0 12px;background:var(--sc);border-radius:28px;padding:16px 4px 8px}
.grid{display:grid;grid-template-columns:repeat(4,1fr);gap:4px 0}
a{text-decoration:none;color:var(--on)}
.tile{display:block;padding:4px 0 10px;min-width:0}
.ico{width:48px;height:48px;border-radius:50%;line-height:48px;margin:0 auto 8px;font-size:20px;font-weight:500}
.t{font-size:12px;color:var(--on);overflow:hidden;white-space:nowrap;text-overflow:ellipsis;padding:0 6px}
</style></head><body>
<div class="top"><h1>$name</h1><div class="sub">Magic Browser</div></div>
<form action="$action" method="get">
<svg viewBox="0 0 24 24"><path d="M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z"/></svg>
<input name="q" placeholder="${esc(searchHint)}" autocomplete="off"></form>
<div class="card"><div class="grid">$sb</div></div></body></html>"""
    }

    /** Black new-tab page of an isolated tab: big mask, short explanation, search box. */
    fun isolatedHtml(store: Store, title: String, desc: String, searchHint: String): String {
        val idx = store.searchEngine.coerceIn(0, 2)
        val action = Store.SEARCH_ACTIONS[idx]
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="dark"><style>
*{-webkit-tap-highlight-color:transparent}
body{margin:0;background:#000;color:#ededed;font-family:"Google Sans",Roboto,system-ui,sans-serif;text-align:center}
.top{padding-top:88px}
svg.m{width:96px;height:96px;fill:#ededed}
h1{font-size:28px;font-weight:500;margin:16px 0 0}
.sub{font-size:14px;color:#9a9a9a;margin:10px 28px 0;line-height:1.45}
form{margin:36px 16px 0}
input{width:100%;box-sizing:border-box;height:56px;padding:0 24px;border-radius:28px;border:0;outline:0;
font-size:16px;background:#1e1e1e;color:#ededed;font-family:inherit}
input::placeholder{color:#9a9a9a}
</style></head><body><div class="top">
<svg class="m" viewBox="0 0 24 24"><path fill-rule="evenodd" d="M2,8.5C5,6 8.5,6 12,7.5C15.5,6 19,6 22,8.5C22,14 19.5,18 16,18C14,18 12.8,17 12,15.8C11.2,17 10,18 8,18C4.5,18 2,14 2,8.5ZM6.2,11C6.2,12.1 7.1,12.8 8.2,12.8C9.3,12.8 10.2,12.1 10.2,11C10.2,9.9 9.3,9.2 8.2,9.2C7.1,9.2 6.2,9.9 6.2,11ZM13.8,11C13.8,12.1 14.7,12.8 15.8,12.8C16.9,12.8 17.8,12.1 17.8,11C17.8,9.9 16.9,9.2 15.8,9.2C14.7,9.2 13.8,9.9 13.8,11Z"/></svg>
<h1>${esc(title)}</h1><div class="sub">${esc(desc)}</div></div>
<form action="$action" method="get"><input name="q" placeholder="${esc(searchHint)}" autocomplete="off"></form>
</body></html>"""
    }

    private fun hostOf(u: String) = try { java.net.URI(u).host ?: u } catch (e: Exception) { u }
}
