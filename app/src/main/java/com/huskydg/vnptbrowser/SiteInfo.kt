package com.huskydg.vnptbrowser

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bottom sheet opened by the padlock in the address bar: connection, cookies / site data, last visit. */
class SiteInfoSheet(
    private val ui: Ui, private val store: Store, private val url: String, private val status: Int,
    private val web: WebView, private val cookies: CookieManager, private val storage: WebStorage, private val onEngineInfo: () -> Unit, private val onReload: () -> Unit
) {
    private val ctx = ui.ctx
    private val pal = ui.pal
    private val host = hostName(url)
    private val dialog = BottomSheetDialog(ctx)
    private val holder = FrameLayout(ctx)

    fun show() {
        showMain()
        dialog.setContentView(ScrollView(ctx).apply { addView(holder) })
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.background = GradientDrawable().apply {
                    setColor(pal.surfaceContainer); val r = ui.dp(28).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
                com.google.android.material.bottomsheet.BottomSheetBehavior.from(sheet).state =
                    com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.show()
    }

    private fun swap(v: View) { holder.removeAllViews(); holder.addView(v, FrameLayout.LayoutParams(-1, -2)) }

    private fun cookieNames(): List<String> =
        cookies.getCookie(url)?.split(";")?.map { it.trim().substringBefore('=') }?.filter { it.isNotEmpty() } ?: emptyList()

    private fun deleteSiteData() {
        val cm = cookies
        val labels = host.split('.')
        val domains = mutableListOf(host, ".$host")
        for (i in 1 until labels.size - 1) domains += "." + labels.drop(i).joinToString(".")
        for (n in cookieNames()) {
            cm.setCookie(url, "$n=; Max-Age=0; Path=/")
            for (d in domains) cm.setCookie(url, "$n=; Max-Age=0; Path=/; Domain=$d")
        }
        cm.flush()
        try {
            val u = Uri.parse(url)
            storage.deleteOrigin(u.scheme + "://" + u.authority)
        } catch (e: Exception) { /* best effort */ }
    }

    private fun lastVisit(): Long? =
        store.history().filter { hostName(it.url) == host && it.url != url && it.ts > 0 }.maxOfOrNull { it.ts }

    // ---- views ----
    private fun icon(res: Int, tint: Int = pal.onSurface) = ImageView(ctx).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(ui.dp(24), ui.dp(24))
    }

    private fun line(res: Int, title: String, sub: String?, tint: Int = pal.onSurface, trailing: View? = null, onClick: (() -> Unit)? = null): View =
        LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(64)
            setPadding(ui.dp(24), ui.dp(12), ui.dp(16), ui.dp(12))
            if (onClick != null) { background = ui.ripple(false); isClickable = true; setOnClickListener { onClick() } }
            addView(icon(res, tint))
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(ui.tv(title, 18f, pal.onSurface))
            if (sub != null && sub.isNotEmpty()) col.addView(ui.tv(sub, 14f, pal.onSurfaceVariant))
            addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(24) })
            if (trailing != null) addView(trailing)
        }

    private fun sheetDivider(): View = ui.divider()

    private fun showMain() {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(24), 0, ui.dp(16)) }
        // site header: favicon + host
        root.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(24), 0, ui.dp(24), ui.dp(16))
            val fav = Fav.get(ctx, host)
            addView(if (fav != null) ImageView(ctx).apply { setImageBitmap(fav) } else icon(R.drawable.ic_search, pal.onSurfaceVariant),
                LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
            addView(ui.tv(host, 20f, pal.onSurface).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.dp(12) })
        })
        root.addView(sheetDivider())
        val (res, title, sub, tint) = when (status) {
            1 -> Quad(R.drawable.ic_lock, R.string.sheet_secure, R.string.sheet_secure_sub, pal.onSurface)
            3 -> Quad(R.drawable.ic_lock_alert, R.string.sheet_noech, R.string.sheet_noech_sub, Color.rgb(0xF9, 0xA8, 0x25))
            4 -> Quad(R.drawable.ic_lock_broken, R.string.sheet_unprotected, R.string.sheet_unprotected_sub, pal.error)
            2 -> Quad(R.drawable.ic_warning, R.string.sheet_error, R.string.sheet_noech_sub, pal.error)
            else -> Quad(R.drawable.ic_search, R.string.sheet_starting, 0, pal.onSurface)
        }
        root.addView(line(res, ctx.getString(title), if (sub != 0) ctx.getString(sub) else null, tint) { dialog.dismiss(); onEngineInfo() })
        root.addView(sheetDivider())
        root.addView(line(R.drawable.ic_cookie, ctx.getString(R.string.site_cookies),
            ctx.getString(if (store.thirdPartyCookies) R.string.cookies_3p_allowed else R.string.cookies_3p_blocked)) { showCookies() })
        // web notifications: the site's decision; tapping flips Allowed -> Blocked -> Ask again
        val nh = host.removePrefix("www.")
        if (url.startsWith("http")) {
            val ns = store.notifState(nh)
            root.addView(sheetDivider())
            root.addView(line(R.drawable.ic_notifications, ctx.getString(R.string.site_notifications),
                ctx.getString(when (ns) { "granted" -> R.string.notif_allowed; "denied" -> R.string.notif_blocked; else -> R.string.notif_ask })) {
                store.setNotif(nh, when (ns) { "granted" -> false; "denied" -> null; else -> true })
                showMain()
            })
        }
        lastVisit()?.let { ts ->
            root.addView(sheetDivider())
            root.addView(line(R.drawable.ic_history,
                ctx.getString(R.string.last_visit, SimpleDateFormat("d MMM, yyyy", Locale.getDefault()).format(Date(ts))), null))
        }
        swap(root)
    }

    private data class Quad(val icon: Int, val title: Int, val sub: Int, val tint: Int)

    private fun showCookies() {
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(24), 0, ui.dp(16)) }
        root.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(24), 0, ui.dp(24), ui.dp(8))
            addView(icon(R.drawable.ic_arrow_back).apply { setOnClickListener { showMain() } })
            addView(ui.tv(ctx.getString(R.string.site_cookies), 18f, pal.onSurface), LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.dp(24) })
        })
        root.addView(ui.tv(ctx.getString(R.string.cookies_desc), 16f, pal.onSurfaceVariant).apply { setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(16)) })

        val count = ui.tv(ctx.getString(R.string.cookies_stored, cookieNames().size), 18f, pal.onSurface)
        val trash = ui.iconBtn(R.drawable.ic_delete, ctx.getString(R.string.delete_site_data)) {
            deleteSiteData(); count.text = ctx.getString(R.string.cookies_stored, cookieNames().size)
            android.widget.Toast.makeText(ctx, R.string.site_data_deleted, android.widget.Toast.LENGTH_SHORT).show(); onReload()
        }
        root.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(64); setPadding(ui.dp(24), 0, ui.dp(12), 0)
            addView(icon(R.drawable.ic_database))
            addView(count, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(24) })
            addView(trash)
        })
        root.addView(sheetDivider())
        root.addView(ui.tv(ctx.getString(R.string.site_broken), 20f, pal.onSurface).apply { setPadding(ui.dp(24), ui.dp(20), ui.dp(24), ui.dp(4)) })
        root.addView(ui.tv(ctx.getString(R.string.site_broken_msg), 16f, pal.onSurfaceVariant).apply { setPadding(ui.dp(24), 0, ui.dp(24), ui.dp(12)) })

        val sub = ui.tv("", 14f, pal.onSurfaceVariant)
        fun label(on: Boolean) { sub.text = ctx.getString(if (on) R.string.allowed else R.string.blocked) }
        label(store.thirdPartyCookies)
        val sw = MaterialSwitch(ctx).apply {
            isChecked = store.thirdPartyCookies
            setOnCheckedChangeListener { _, on ->
                store.thirdPartyCookies = on; label(on)
                cookies.setAcceptThirdPartyCookies(web, on); onReload()
            }
        }
        root.addView(LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(72); setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8))
            addView(icon(R.drawable.ic_visibility_off))
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(ui.tv(ctx.getString(R.string.cookies_3p), 18f, pal.onSurface)); col.addView(sub)
            addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(24) })
            addView(sw)
        })
        swap(root)
    }
}
