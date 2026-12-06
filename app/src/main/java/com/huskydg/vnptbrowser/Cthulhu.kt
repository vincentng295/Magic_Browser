package com.huskydg.vnptbrowser

import android.content.Context

/**
 * CthulhuJs (MIT, by zh.shawnli) bundled as assets/cthulhu.js (built from /cthulhu by webpack).
 * Spoofs canvas / audio / WebGL / fonts / client-rects / navigator... fingerprints inside every page and iframe.
 * Injected at document start, like WebRtcGuard. If the asset is missing the feature quietly stays off.
 */
object Cthulhu {
    private const val ASSET = "cthulhu.js"
    @Volatile private var cached: String? = null

    fun available(ctx: Context): Boolean = bundle(ctx) != null

    private fun bundle(ctx: Context): String? {
        cached?.let { return it }
        return try { ctx.assets.open(ASSET).bufferedReader().use { it.readText() }.also { cached = it } }
        catch (e: Exception) { null }
    }

    /** @return the script to inject, or null when the bundle isn't in the APK. */
    fun script(ctx: Context, seed: Int, desktop: Boolean, safe: Boolean): String? {
        val js = bundle(ctx) ?: return null
        val cfg = "{\"seed\":$seed,\"desktop\":$desktop,\"safe\":$safe}"
        return "(function(MV_CFG){$js\n})($cfg);"
    }
}
