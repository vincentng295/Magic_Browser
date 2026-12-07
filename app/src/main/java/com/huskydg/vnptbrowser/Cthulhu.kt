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

    /** One switch in the popup; [keys] are CthulhuJs cheater names (see cheaterRun.js). */
    class Module(val label: String, val keys: List<String>, val experimental: Boolean = false)

    val MODULES = listOf(
        Module("Canvas", listOf("canvas")),
        Module("Audio", listOf("audio")),
        Module("WebGL", listOf("webglParams", "webglRender")),
        Module("WebGPU", listOf("webgpu")),
        Module("Fonts", listOf("fonts")),
        Module("Client rects", listOf("clientRect")),
        Module("Navigator (UA, languages, CPU, RAM)", listOf("navigator")),
        Module("Screen & window", listOf("screen")),
        Module("Plugins / MIME types", listOf("plugin")),
        Module("Media devices", listOf("media")),
        Module("Voices (SpeechSynthesis)", listOf("voice")),
        Module("Date & timezone", listOf("date")),
        Module("Geolocation", listOf("location")),
        Module("Human-like (isTrusted, webdriver)", listOf("humanLike")),
        Module("Driver traces", listOf("driver"), experimental = true),
        Module("Feature alignment", listOf("feature"), experimental = true),
    )
    val DEFAULT_OFF = setOf("driver", "feature") // experimental upstream, may cause instability

    fun available(ctx: Context): Boolean = bundle(ctx) != null

    private fun bundle(ctx: Context): String? {
        cached?.let { return it }
        return try { ctx.assets.open(ASSET).bufferedReader().use { it.readText() }.also { cached = it } }
        catch (e: Exception) { null }
    }

    /** @return the script to inject, or null when the bundle isn't in the APK. */
    fun script(ctx: Context, seed: Int, desktop: Boolean, safe: Boolean, off: Collection<String>): String? {
        val js = bundle(ctx) ?: return null
        val offJson = off.joinToString(",", "[", "]") { "\"" + it.filter { c -> c.isLetterOrDigit() } + "\"" }
        val cfg = "{\"seed\":$seed,\"desktop\":$desktop,\"safe\":$safe,\"off\":$offJson}"
        return "(function(MV_CFG){$js\n})($cfg);"
    }
}
