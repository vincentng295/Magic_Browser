package com.huskydg.vnptbrowser

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/** "Install / Add to Home screen": a launcher shortcut that opens the page in Magic Browser. */
object WebShortcut {
    const val EXTRA_NAME = "webapp_name"

    /** Finds the page's best icon (manifest > apple-touch-icon > largest <link rel=icon>), as an absolute URL or "". */
    const val ICON_JS = """(function(){
  var best = '', size = 0;
  function sz(s){ var m = /(\d+)x(\d+)/.exec(s || ''); return m ? +m[1] : 0; }
  document.querySelectorAll('link[rel~="icon"],link[rel~="apple-touch-icon"],link[rel~="apple-touch-icon-precomposed"]').forEach(function(l){
    var s = sz(l.getAttribute('sizes')) || (/apple-touch/.test(l.rel) ? 180 : 16);
    if (s > size && l.href) { size = s; best = l.href; }
  });
  return best;
})()"""

    fun supported(ctx: Context) = ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)

    /** Square launcher icon: the site's icon centered on a rounded white tile, or the first letter if there is none. */
    fun icon(src: Bitmap?, title: String, host: String): Bitmap {
        val n = 192
        val out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (src != null && src.width >= 96) { // big enough: fill the tile
            p.color = Color.WHITE; c.drawRoundRect(RectF(0f, 0f, n.toFloat(), n.toFloat()), 40f, 40f, p)
            val m = 20f
            c.drawBitmap(src, null, RectF(m, m, n - m, n - m), p)
        } else if (src != null) {
            p.color = Color.WHITE; c.drawRoundRect(RectF(0f, 0f, n.toFloat(), n.toFloat()), 40f, 40f, p)
            val m = 52f
            c.drawBitmap(src, null, RectF(m, m, n - m, n - m), p)
        } else {
            val hues = intArrayOf(0xFF1E88E5.toInt(), 0xFF43A047.toInt(), 0xFFE53935.toInt(), 0xFF8E24AA.toInt(), 0xFFFB8C00.toInt(), 0xFF00897B.toInt())
            p.color = hues[Math.floorMod(host.hashCode(), hues.size)]
            c.drawRoundRect(RectF(0f, 0f, n.toFloat(), n.toFloat()), 40f, 40f, p)
            p.color = Color.WHITE; p.textSize = 96f; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD
            val ch = (title.trim().ifEmpty { host.removePrefix("www.") }).take(1).uppercase()
            c.drawText(ch, n / 2f, n / 2f - (p.descent() + p.ascent()) / 2, p)
        }
        return out
    }

    /** Asks the launcher to pin it (the launcher shows its own confirm dialog). */
    /** [app]: open full screen in its own window (WebAppActivity) instead of a browser tab. */
    fun pin(ctx: Context, url: String, title: String, icon: Bitmap, app: Boolean): Boolean {
        val intent = if (app)
            Intent(Intent.ACTION_VIEW, Uri.parse(url), ctx, WebAppActivity::class.java).putExtra(EXTRA_NAME, title)
                // one task per site (matched by its URL), apart from the browser in Recents
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
        else Intent(Intent.ACTION_VIEW, Uri.parse(url), ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val info = ShortcutInfoCompat.Builder(ctx, (if (app) "app_" else "web_") + Integer.toHexString(url.hashCode()))
            .setShortLabel(title.take(24).ifEmpty { url })
            .setLongLabel(title.ifEmpty { url })
            .setIcon(IconCompat.createWithBitmap(icon))
            .setIntent(intent)
            .build()
        return ShortcutManagerCompat.requestPinShortcut(ctx, info, null)
    }
}

/** A site opened from a "web app" shortcut: full screen, own task in Recents; shares the browser's engine and cookies. */
class WebAppActivity : MainActivity() {
    override val webApp = true
}
