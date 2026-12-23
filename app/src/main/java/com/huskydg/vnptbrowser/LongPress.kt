package com.huskydg.vnptbrowser

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.webkit.WebView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Long press on a link or an image: Chrome-like options menu.
 * Plain text is left to the WebView (its own selection toolbar, see BgWebView.onSearch).
 */
class LongPress(private val act: Activity, private val tabsAllowed: Boolean, private val isolatedAllowed: Boolean, private val host: Host) {
    interface Host {
        fun openInNewTab(url: String, from: Tab, background: Boolean)
        fun openIsolated(url: String)
        fun downloadUrl(url: String, from: Tab)
    }

    fun install(tab: Tab) {
        tab.web.setOnLongClickListener {
            val hit = tab.web.hitTestResult
            val extra = hit.extra
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE,
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    // hitTestResult has no link text (and only the image's address for image links): ask the page
                    val msg = Handler(Looper.getMainLooper()) { m ->
                        val link = m.data.getString("url") ?: extra
                        val text = m.data.getString("title")?.trim().orEmpty()
                        val image = if (hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) m.data.getString("src") ?: extra else null
                        if (link != null) show(tab, link, text, image)
                        true
                    }.obtainMessage()
                    tab.web.requestFocusNodeHref(msg)
                    true
                }
                WebView.HitTestResult.IMAGE_TYPE -> {
                    if (extra != null) show(tab, null, "", extra)
                    extra != null
                }
                else -> false // text, input fields, ...: default behaviour
            }
        }
    }

    private fun isWeb(u: String) = u.startsWith("http://") || u.startsWith("https://")

    private fun show(tab: Tab, link: String?, text: String, image: String?) {
        // The page answers asynchronously: the tab or window may be gone by now
        if (act.isFinishing || act.isDestroyed || !tab.web.isAttachedToWindow) return
        val items = mutableListOf<Pair<Int, () -> Unit>>()
        fun add(label: Int, run: () -> Unit) { items += label to run }

        if (link != null) {
            if (isWeb(link)) {
                if (tabsAllowed) {
                    add(R.string.lp_new_tab) { host.openInNewTab(link, tab, false) }
                    add(R.string.lp_background_tab) { host.openInNewTab(link, tab, true) }
                    if (isolatedAllowed) add(R.string.lp_isolated_tab) { host.openIsolated(link) }
                }
                add(R.string.lp_external) { external(link) }
            }
            add(R.string.copy_link) { copy(link) }
            if (text.isNotEmpty()) add(R.string.lp_copy_text) { copy(text) }
            if (isWeb(link)) add(R.string.lp_download_link) { host.downloadUrl(link, tab) }
            add(R.string.lp_share_link) { share(link) }
        }
        if (image != null) {
            if (isWeb(image) && tabsAllowed) add(R.string.lp_open_image) { host.openInNewTab(image, tab, false) }
            add(R.string.lp_download_image) { host.downloadUrl(image, tab) }
            if (isWeb(image)) add(R.string.lp_copy_image) { copy(image) }
        }
        if (items.isEmpty()) return

        val url = link ?: image ?: return
        val pad = (20 * act.resources.displayMetrics.density).toInt()
        val header = TextView(act).apply {
            val shown = if (url.length > 300) url.take(300) + "\u2026" else url // data: URLs are huge
            this.text = if (text.isEmpty()) shown else text.take(100) + "\n" + shown
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            textSize = 14f
            setPadding(pad, pad, pad, pad / 2)
        }
        MaterialAlertDialogBuilder(act)
            .setCustomTitle(header)
            .setItems(items.map { act.getString(it.first) }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun copy(s: String) {
        (act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", s))
        // Android 13+ shows its own "copied" popup
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(act, R.string.lp_copied, Toast.LENGTH_SHORT).show()
    }

    private fun share(u: String) {
        act.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), act.getString(R.string.share)))
    }

    private fun external(u: String) {
        try {
            act.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, Uri.parse(u)), act.getString(R.string.lp_external)))
        } catch (e: Exception) { Toast.makeText(act, R.string.err_open_link, Toast.LENGTH_SHORT).show() }
    }
}
