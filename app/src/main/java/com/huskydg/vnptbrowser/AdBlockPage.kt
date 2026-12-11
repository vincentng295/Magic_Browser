package com.huskydg.vnptbrowser

import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.DateFormat
import java.util.Date

/** uBlock Origin dashboard: status, per-site switch, filter lists, "My filters" and the blocked request log. */
class AdBlockPage(
    ui: Ui, private val store: Store, private val host: PageHost, private val site: String?,
    private val reloadTab: () -> Unit, private val route: String,
    private val update: (manual: Boolean, force: Boolean) -> Unit,
) : BasePage(ui) {
    private val handler = Handler(Looper.getMainLooper())
    private var shown = ""
    private val tick = object : Runnable {
        override fun run() {
            if (snapshot() != shown) refresh()
            handler.postDelayed(this, 1500)
        }
    }

    init {
        setHeader(ui.header(ctx.getString(R.string.ubo_dashboard), null, listOf(
            ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.close)) { host.close() })))
        refresh()
        handler.postDelayed(tick, 1500)
    }

    override fun onBack() = false
    override fun dispose() { handler.removeCallbacks(tick); super.dispose() }

    /** Changes whenever the engine or the log does, so the page only redraws when needed. */
    private fun snapshot() = "${AdBlock.state} ${AdBlock.filters} ${AdBlock.blocked.get()} ${AdBlock.lastUpdate()} ${AdBlock.progress}"

    private fun refresh() {
        shown = snapshot()
        val out = mutableListOf<() -> View>()

        val status = when (AdBlock.state) {
            1 -> ctx.getString(R.string.adblock_loading)
            2 -> ctx.getString(R.string.adblock_sub, AdBlock.blocked.get(), AdBlock.filters, AdBlock.cosmeticFilters, AdBlock.scriptletFilters)
            3 -> ctx.getString(R.string.adblock_updating)
            4 -> ctx.getString(R.string.adblock_failed)
            else -> ctx.getString(R.string.adblock_no_lists)
        }
        out += { ui.tv(status, 14f, pal.onSurfaceVariant).apply { setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8)) } }
        out += { toggle(R.drawable.ic_block, ctx.getString(R.string.menu_adblock), null, store.adblock) { on ->
            store.adblock = on
            if (on && AdBlock.updateDue()) update(false, false)
            reloadTab(); refresh()
        } }
        if (site != null && store.adblock) out += {
            // a parent domain in the list also covers this site: switching on removes every entry that matches
            toggle(R.drawable.ic_shield, ctx.getString(R.string.ubo_this_site), site, !store.adAllowedSite(site)) { on ->
                store.adWhitelist = if (on) store.adWhitelist.filterNot { site == it || site.endsWith(".$it") }.toSet()
                    else store.adWhitelist + site
                reloadTab(); refresh()
            }
        }
        val white = store.adWhitelist.sorted()
        if (white.isNotEmpty()) {
            out += { ui.section(ctx.getString(R.string.ubo_trusted)) }
            for (h in white) out += { ui.row(ui.siteTile("https://$h"), h, null,
                ui.iconBtn(R.drawable.ic_cancel, ctx.getString(R.string.delete)) {
                    store.adWhitelist = store.adWhitelist - h; reloadTab(); refresh()
                }, onClick = {}) }
        }

        if (!SecondWindow.active) { // lists and "My filters" are edited in the first window only
        out += { ui.section(ctx.getString(R.string.ubo_lists)) }
        val progress = AdBlock.progress
        out += {
            LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(4))
                addView(MaterialButton(ctx).apply {
                    text = if (progress.isEmpty()) ctx.getString(R.string.ubo_download) else ctx.getString(R.string.ubo_downloading, progress)
                    isEnabled = progress.isEmpty(); setIconResource(R.drawable.ic_download)
                    setOnClickListener { update(true, true) }
                }, LinearLayout.LayoutParams(-1, -2))
                addView(ui.tv(route, 12f, pal.onSurfaceVariant))
            }
        }
        val last = AdBlock.lastUpdate()
        if (last > 0) out += { ui.tv(ctx.getString(R.string.ubo_last_update,
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last))), 12f, pal.onSurfaceVariant)
            .apply { setPadding(ui.dp(16), 0, ui.dp(16), ui.dp(4)) } }
        for (d in AdBlock.LISTS) out += {
            toggle(R.drawable.ic_file, d.name,
                if (AdBlock.listDownloaded(d.id)) null else ctx.getString(R.string.ubo_not_downloaded),
                AdBlock.listEnabled(d.id)) { on ->
                AdBlock.setListEnabled(d.id, on)
                if (on && !AdBlock.listDownloaded(d.id)) update(false, false)
            }
        }
        val mine = AdBlock.userFilters().lineSequence().count { it.isNotBlank() && !it.startsWith("!") }
        out += { ui.row(ui.glyphTile(R.drawable.ic_add), ctx.getString(R.string.ubo_my_filters),
            ctx.getString(R.string.ubo_my_filters_count, mine), null, onClick = { editFilters() }) }
        }

        out += { ui.section(ctx.getString(R.string.ubo_log)) }
        val log = AdBlock.log()
        if (log.isEmpty()) out += { ui.empty(ctx.getString(R.string.ubo_log_empty)) }
        for (e in log) out += { ui.row(ui.glyphTile(R.drawable.ic_block), e.url, "${e.type} · ${e.site}", null,
            midEllipsis = true, onClick = { ui.copy(e.url); host.toast(ctx.getString(R.string.link_copied)) }) }
        cells.set(out)
    }

    private fun toggle(icon: Int, title: String, sub: String?, on: Boolean, change: (Boolean) -> Unit): View {
        val sw = MaterialSwitch(ctx).apply { isChecked = on; setPadding(0, 0, ui.dp(12), 0) }
        sw.setOnCheckedChangeListener { _, c -> change(c) }
        return ui.row(ui.glyphTile(icon), title, sub, sw, onClick = { sw.toggle() })
    }

    private fun editFilters() {
        val input = EditText(ctx).apply {
            setText(AdBlock.userFilters()); hint = "||ads.example.com^\nexample.com##.banner"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 8; maxLines = 14; gravity = Gravity.TOP; textSize = 14f
            setPadding(ui.dp(24), ui.dp(8), ui.dp(24), ui.dp(8))
        }
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.ubo_my_filters).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ -> AdBlock.setUserFilters(input.text.toString()); refresh() }
            .show()
    }
}
