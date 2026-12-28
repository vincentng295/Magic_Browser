package com.huskydg.vnptbrowser

import android.webkit.WebView
import androidx.webkit.CustomHeader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Fake client-IP headers, one setting for both Worker modes.
 *
 * Compat: the Worker adds them; the engine tells it the IP or "off" ([workerChoice]).
 * Blind: TLS is end-to-end, so the WebView itself sends them. No CF-* headers there: Cloudflare refuses a client
 * request that already carries CF-Connecting-IP (error 1000).
 *
 * Only sites that trust these headers are fooled: the TCP source address is still the Worker / PROXYIP.
 */
object FakeIp {
    private val NAMES = listOf("X-Forwarded-For", "X-Real-IP", "True-Client-IP")
    private val IP = Regex("[0-9a-fA-F:.]{3,45}")

    /** Stable for the whole process, so a browsing session doesn't change IP on every request. */
    private val randomIp by lazy { "203.0.113.${(1..254).random()}" }

    /** Headers in effect now, for requests the app makes itself (downloads). Empty = off. */
    @Volatile var headers: Map<String, String> = emptyMap()
        private set

    /** For Engine.setFakeIP: the IP, "off", or "" without a Worker. */
    @Volatile var workerChoice = ""
        private set

    /** The WebView can add headers itself (needed in Blind mode only). */
    val supported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.CUSTOM_REQUEST_HEADERS)

    fun refresh(store: Store) {
        val ip = store.fakeIp.trim().takeIf { IP.matches(it) } ?: randomIp
        val on = store.fakeIpOn
        workerChoice = if (store.mode >= Store.MODE_DIRECT) "" else if (on) ip else "off"
        headers = if (on && store.mode == Store.MODE_BLIND) NAMES.associateWith { ip } else emptyMap()
    }

    /**
     * Sets (or removes) the headers on the WebView profile of [web]. WebView applies the change to documents that
     * start loading afterwards, and never to WebSocket requests.
     */
    fun apply(web: WebView) {
        if (!supported) return
        val profile = WebViewCompat.getProfile(web)
        NAMES.forEach { profile.clearCustomHeader(it) }
        headers.forEach { (name, value) -> profile.addCustomHeader(CustomHeader(name, value, setOf("*"))) }
    }
}
