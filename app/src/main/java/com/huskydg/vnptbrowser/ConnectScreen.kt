package com.huskydg.vnptbrowser

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * "Establishing connection…" screen over the web area (like Tor Browser's), shown until the proxy is in place.
 * It only covers the page: the top/bottom bars (menu, settings, tabs) keep working. Pages can't load meanwhile
 * anyway (fail-closed), this just says so instead of showing a blank or broken page.
 */
class ConnectScreen(private val ui: Ui, private val onRetry: () -> Unit, private val onSettings: () -> Unit) {
    private val ctx = ui.ctx
    private val pal = ui.pal
    private fun dp(n: Int) = ui.dp(n)

    private val title = TextView(ctx).apply { textSize = 26f; setTextColor(Color.WHITE); typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private val body = TextView(ctx).apply { textSize = 15f; setTextColor(0xE6FFFFFF.toInt()); setLineSpacing(0f, 1.25f) }
    private val detail = TextView(ctx).apply { textSize = 13f; setTextColor(0xB3FFFFFF.toInt()); setPadding(0, dp(16), 0, 0) }
    private val bar = LinearProgressIndicator(ctx).apply {
        isIndeterminate = true; trackCornerRadius = dp(2)
        setIndicatorColor(Color.WHITE); trackColor = 0x33FFFFFF
    }
    private val icon = ImageView(ctx).apply { setImageResource(R.drawable.ic_vpn_key); imageTintList = ColorStateList.valueOf(Color.WHITE) }
    private val retry = MaterialButton(ctx).apply {
        text = ctx.getString(R.string.retry); isAllCaps = false; cornerRadius = dp(8)
        backgroundTintList = ColorStateList.valueOf(0xFFE4E2EC.toInt()); setTextColor(0xFF1B1B1F.toInt())
        setOnClickListener { onRetry() }
    }
    private val settingsBtn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = ctx.getString(R.string.connect_settings); isAllCaps = false; cornerRadius = dp(8)
        setTextColor(Color.WHITE); strokeColor = ColorStateList.valueOf(0x80FFFFFF.toInt())
        setOnClickListener { onSettings() }
    }

    val view: FrameLayout = FrameLayout(ctx).apply {
        isClickable = true; isFocusable = true // the page underneath gets no touches
        visibility = View.GONE
        val top = ColorUtils.blendARGB(pal.primary, Color.BLACK, 0.35f)
        val bottom = ColorUtils.blendARGB(pal.primary, Color.BLACK, 0.65f)
        background = GradientDrawable(GradientDrawable.Orientation.TR_BL, intArrayOf(top, bottom))

        val gear = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_settings); imageTintList = ColorStateList.valueOf(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT); contentDescription = ctx.getString(R.string.settings)
            setOnClickListener { onSettings() }
        }
        addView(gear, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(8), dp(8), 0) })

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(28), dp(72), dp(28), dp(24))
            addView(icon, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
            addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) })
            addView(detail, LinearLayout.LayoutParams(-1, -2))
        }
        addView(ScrollView(ctx).apply { addView(col) }, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = dp(140) })

        val btns = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(28), 0, dp(28), dp(20))
            addView(retry, LinearLayout.LayoutParams(-1, dp(56)))
            addView(settingsBtn, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
        }
        addView(btns, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }

    /** Connecting: [how] says what it connects through (Worker / proxy). */
    fun connecting(how: String) {
        title.text = ctx.getString(R.string.connect_title)
        body.text = ctx.getString(R.string.connect_body)
        detail.text = how
        bar.visibility = View.VISIBLE
        retry.visibility = View.GONE
        icon.setImageResource(R.drawable.ic_vpn_key)
        view.visibility = View.VISIBLE
    }

    fun failed(msg: String) {
        title.text = ctx.getString(R.string.connect_failed)
        body.text = ctx.getString(R.string.connect_failed_body)
        detail.text = msg
        bar.visibility = View.INVISIBLE
        retry.visibility = View.VISIBLE
        icon.setImageResource(R.drawable.ic_warning)
        view.visibility = View.VISIBLE
    }

    fun hide() { view.visibility = View.GONE }
    val showing get() = view.visibility == View.VISIBLE
}
