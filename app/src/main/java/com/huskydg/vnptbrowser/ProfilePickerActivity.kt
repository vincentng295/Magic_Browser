package com.huskydg.vnptbrowser

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * "Who is browsing?" screen: a card per user profile plus "Add". Returns the chosen profile id in [EXTRA_ID].
 * While the current profile is locked, the only ways out are a correct password, another profile, or deleting it.
 */
class ProfilePickerActivity : AppCompatActivity() {
    private lateinit var ui: Ui
    private lateinit var pal: Palette

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        pal = Palette(this); ui = Ui(this, pal)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!ProfileLock.isOpen(this@ProfilePickerActivity, Store.activeId(this@ProfilePickerActivity))) moveTaskToBack(true)
                else { ProfileLock.picked = true; finish() }
            }
        })
        WindowCompat.setDecorFitsSystemWindows(window, false)
        render()
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun render() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(16), ui.dp(40), ui.dp(16), ui.dp(24))
        }
        col.addView(ui.tv(getString(R.string.picker_title), 24f, pal.onSurface).apply { gravity = Gravity.CENTER })
        col.addView(ui.tv(getString(R.string.picker_sub), 14f, pal.onSurfaceVariant).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(24))
        })

        val profiles = listOf(UserProfile(Store.MAIN, getString(R.string.profile_main))) + Store.profiles(this)
        val cards = profiles.map { card(it) } + addCard()
        val perRow = (resources.configuration.screenWidthDp / 180).coerceIn(2, 4)
        cards.chunked(perRow).forEach { chunk ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_HORIZONTAL }
            chunk.forEach {
                row.addView(it, LinearLayout.LayoutParams(ui.dp(148), ui.dp(156)).apply { setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6)) })
            }
            col.addView(row)
        }

        col.addView(MaterialCheckBox(this).apply {
            text = getString(R.string.picker_on_startup); isChecked = ProfileLock.showOnStartup(this@ProfilePickerActivity)
            setOnCheckedChangeListener { _, c -> ProfileLock.setShowOnStartup(this@ProfilePickerActivity, c) }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.dp(24) })

        val scroll = ScrollView(this).apply { setBackgroundColor(pal.surface); isFillViewport = true; addView(col) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(scroll)
    }

    private fun circle(color: Int, inner: View): View = FrameLayout(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        addView(inner, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(ui.dp(68), ui.dp(68)).apply { topMargin = ui.dp(12); bottomMargin = ui.dp(10) }
    }

    private fun frame(name: String, avatar: View, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        addView(avatar)
        addView(ui.tv(name, 15f, pal.onSurface, bold = true).apply {
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(ui.dp(8), 0, ui.dp(8), 0)
        })
        background = ui.ripple(false); isClickable = true; setOnClickListener { onClick() }
    }

    private fun card(p: UserProfile): View = FrameLayout(this).apply {
        background = ui.shape(pal.surfaceContainer, 16, 1, if (p.id == Store.activeId(context)) pal.primary else pal.outlineVariant)
        val letter = ui.tv(p.name.take(1).uppercase(), 28f, pal.onPrimaryContainer, bold = true)
        addView(frame(p.name, circle(pal.primaryContainer, letter)) { select(p) })
        if (ProfileLock.hasPassword(context, p.id)) addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_lock); imageTintList = android.content.res.ColorStateList.valueOf(pal.onSurfaceVariant)
            contentDescription = getString(R.string.picker_locked)
        }, FrameLayout.LayoutParams(ui.dp(18), ui.dp(18), Gravity.TOP or Gravity.START).apply { setMargins(ui.dp(12), ui.dp(12), 0, 0) })
        if (p.window == 2) addView(ui.tv(getString(R.string.w2_badge), 11f, pal.primary, bold = true),
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = ui.dp(6) })
        if (p.id != Store.MAIN) addView(ui.iconBtn(R.drawable.ic_more_vert, getString(R.string.picker_more)) { actions(it, p) },
            FrameLayout.LayoutParams(ui.dp(40), ui.dp(40), Gravity.TOP or Gravity.END))
    }

    private fun addCard(): View = FrameLayout(this).apply {
        background = ui.shape(pal.surface, 16, 1, pal.outlineVariant)
        val plus = ImageView(context).apply {
            setImageResource(R.drawable.ic_add); imageTintList = android.content.res.ColorStateList.valueOf(pal.onSurfaceVariant)
        }
        addView(frame(getString(R.string.picker_add), circle(pal.surfaceContainerHigh, plus)) { add() })
    }

    private fun select(p: UserProfile) {
        val second = p.window == 2
        if (second && !ProfileLock.isOpen(this, Store.activeId(this))) { toast(R.string.w2_unlock_first); return }
        val done = {
            if (second) ProfileLock.picked = true else ProfileLock.opened(p.id)
            setResult(RESULT_OK, Intent().putExtra(EXTRA_ID, p.id))
            finish()
        }
        if (ProfileLock.isOpen(this, p.id)) done() else askPassword(p, done)
    }

    private fun add() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) { toast(R.string.isolated_unsupported); return }
        askName(R.string.profile_new, "") { n ->
            if (Store.addProfile(this, n) == null) toast(R.string.profile_name_invalid) else render()
        }
    }

    private fun actions(anchor: View, p: UserProfile) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        val locked = ProfileLock.hasPassword(this, p.id)
        items += getString(R.string.profile_rename) to {
            val rename = {
                askName(R.string.profile_rename, p.name) { n ->
                    closeSecond(p)
                    if (!Store.renameProfile(this, p.id, n)) toast(R.string.profile_name_invalid) else render()
                }
            }
            if (locked) askPassword(p, rename) else rename()
        }
        if (locked) {
            items += getString(R.string.picker_change_password) to { askPassword(p) { newPassword(p) } }
            items += getString(R.string.picker_remove_password) to { askPassword(p) { closeSecond(p); ProfileLock.clear(this, p.id); render() } }
        } else if (p.id == Store.activeId(this) || p.id == SecondWindow.lastOpened) {
            // only from inside the profile, so nobody can lock someone else's
            items += getString(R.string.picker_set_password) to { newPassword(p) }
        }
        if (SecondWindow.supported && p.id != Store.activeId(this)) {
            val to = if (p.window == 2) 1 else 2
            items += getString(if (to == 2) R.string.w2_move_to else R.string.w2_move_back) to {
                if (locked) askPassword(p) { move(p, to) } else move(p, to)
            }
        }
        items += getString(R.string.delete) to { delete(p) }
        ui.menu(anchor, items)
    }

    private fun closeSecond(p: UserProfile) { if (p.window == 2) SecondWindow.kill(this) }

    /** Each window has its own WebView data directory, so cookies and site data don't follow the profile. */
    private fun move(p: UserProfile, window: Int) {
        MaterialAlertDialogBuilder(this).setMessage(getString(R.string.w2_move_msg, p.name))
            .setPositiveButton(R.string.ok) { _, _ ->
                SecondWindow.kill(this)
                Store.setWindow(this, p.id, window)
                if (window == 2) try { ProfileStore.getInstance().deleteProfile(Store.webProfileName(p.id)) } catch (e: Throwable) { }
                render()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun delete(p: UserProfile) {
        MaterialAlertDialogBuilder(this).setMessage(getString(R.string.profile_delete_msg, p.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                val wasActive = p.id == Store.activeId(this)
                closeSecond(p)
                Store.removeProfile(this, p.id)
                ProfileLock.clear(this, p.id)
                // If WebView still holds the profile, the sweep at next start removes it
                try { ProfileStore.getInstance().deleteProfile(Store.webProfileName(p.id)) } catch (e: Throwable) { }
                if (wasActive) select(UserProfile(Store.MAIN, getString(R.string.profile_main))) else render()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun input(hint: Int, password: Boolean) = EditText(this).apply {
        setHint(hint); setSingleLine()
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    /** A dialog with text fields that stays open until [ok] returns true. */
    private fun form(title: String, message: Int?, fields: List<EditText>, ok: () -> Boolean) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0)
            fields.forEach { addView(it) }
        }
        val b = MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton(R.string.ok, null).setNegativeButton(R.string.cancel, null)
        if (message != null) b.setMessage(message)
        val d = b.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (ok()) d.dismiss() }
    }

    private fun askName(title: Int, initial: String, ok: (String) -> Unit) {
        val name = input(R.string.profile_new, false).apply { setText(initial); setSelection(text.length) }
        form(getString(title), null, listOf(name)) { ok(name.text.toString().trim()); true }
    }

    private fun askPassword(p: UserProfile, ok: () -> Unit) {
        val pw = input(R.string.picker_password, true)
        form(p.name, R.string.picker_forgot, listOf(pw)) {
            val right = ProfileLock.check(this, p.id, pw.text.toString())
            if (right) ok() else {
                val wait = ProfileLock.waitSeconds(this, p.id)
                pw.text.clear()
                pw.error = if (wait > 0) getString(R.string.picker_wait, wait) else getString(R.string.picker_wrong)
            }
            right
        }
    }

    private fun newPassword(p: UserProfile) {
        val a = input(R.string.picker_password, true)
        val b = input(R.string.picker_password_again, true)
        form(getString(R.string.picker_set_password), R.string.picker_no_recovery, listOf(a, b)) {
            val v = a.text.toString()
            when {
                v.length < 4 -> { a.error = getString(R.string.picker_too_short); false }
                v != b.text.toString() -> { b.error = getString(R.string.picker_mismatch); false }
                else -> {
                    ProfileLock.setPassword(this, p.id, v)
                    if (p.window == 2) SecondWindow.kill(this) else ProfileLock.opened(p.id)
                    render(); true
                }
            }
        }
    }

    companion object { const val EXTRA_ID = "profile_id" }
}
