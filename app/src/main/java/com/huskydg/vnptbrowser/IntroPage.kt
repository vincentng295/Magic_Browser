package com.huskydg.vnptbrowser

import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.R as MR

/** First launch: what the browser does, "set up your own server or go Direct", and "set as default". */
class IntroPage(
    private val ui: Ui, setDefault: () -> Unit, guide: () -> Unit, setup: () -> Unit, direct: () -> Unit,
) : Page {
    private val ctx = ui.ctx
    private val pal = ui.pal

    override val view: View = ScrollView(ctx).apply {
        setBackgroundColor(pal.surface); isClickable = true; isFillViewport = true
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(40), ui.dp(24), ui.dp(24)) }
        col.addView(ImageView(ctx).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(ui.dp(72), ui.dp(72)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(ui.tv(ctx.getString(R.string.welcome_title), 24f, pal.onSurface, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(16), 0, ui.dp(16))
        })
        col.addView(feature(R.drawable.ic_shield, R.string.intro_privacy, R.string.intro_privacy_sub))
        col.addView(feature(R.drawable.ic_block, R.string.intro_adblock, R.string.intro_adblock_sub))
        col.addView(feature(R.drawable.ic_person, R.string.intro_profiles, R.string.intro_profiles_sub))
        col.addView(ui.tv(ctx.getString(R.string.welcome_msg, Store.REPO_URL), 13f, pal.onSurfaceVariant).apply {
            background = ui.shape(pal.surfaceContainer, 16); setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12); bottomMargin = ui.dp(16) })
        col.addView(MaterialButton(ctx).apply { setText(R.string.intro_setup); setOnClickListener { setup() } })
        col.addView(outlined(R.string.cf_direct, direct))
        col.addView(outlined(R.string.intro_default, setDefault))
        col.addView(outlined(R.string.welcome_open_guide, guide))
        addView(col)
    }

    private fun outlined(label: Int, action: () -> Unit) =
        MaterialButton(ctx, null, MR.attr.materialButtonOutlinedStyle).apply { setText(label); setOnClickListener { action() } }

    private fun feature(icon: Int, title: Int, sub: Int): View =
        ui.row(ui.glyphTile(icon), ctx.getString(title), null, null, onClick = {}).apply {
            isClickable = false; background = null; setPadding(0, ui.dp(6), 0, ui.dp(6))
            val text = getChildAt(1) as LinearLayout
            text.addView(ui.tv(ctx.getString(sub), 13f, pal.onSurfaceVariant)) // wraps, unlike a row's own subtitle
        }

    override fun onBack() = false
}
