package com.huskydg.vnptbrowser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.OpenableColumns
import android.text.InputType
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/*
 * Full-screen "Chrome style" pages: History, Bookmarks, Downloads.
 * Built in code like the rest of the app and colored only from Palette (Material You / Monet).
 */

/** A page shown on top of the browser. */
interface Page {
    val view: View
    /** @return true if the page handled Back itself (leave search, leave a folder...), false to close it. */
    fun onBack(): Boolean
    fun dispose() {}
}

/** What the pages need from the browser. */
interface PageHost {
    fun open(url: String)
    fun openInNewTab(url: String)
    fun requestClearData(after: () -> Unit)
    fun close()
    fun openFile(e: Entry)
    fun shareFile(e: Entry)
    fun deleteFile(e: Entry)
    fun running(): List<Dl>
    fun cancel(d: Dl)
    fun bookmarksChanged()
    fun toast(m: String)
}

fun hostName(u: String): String = try { Uri.parse(u).host ?: u } catch (e: Exception) { u }

// ============================== Favicons / thumbnails ==============================
object Fav {
    private val mem = HashMap<String, Bitmap>()
    private fun file(ctx: Context, host: String) =
        File(File(ctx.filesDir, "fav"), host.replace(Regex("[^A-Za-z0-9.-]"), "_") + ".png")

    fun get(ctx: Context, host: String): Bitmap? {
        if (host.isEmpty()) return null
        mem[host]?.let { return it }
        val f = file(ctx, host)
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.path)?.also { mem[host] = it }
    }

    fun put(ctx: Context, host: String?, icon: Bitmap?) {
        if (host.isNullOrEmpty() || icon == null || icon.width < 2) return
        val h: String = host
        try {
            val small = Bitmap.createScaledBitmap(icon, 64, 64, true)
            mem[h] = small
            val f = file(ctx, h)
            f.parentFile?.mkdirs()
            f.outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } catch (e: Exception) { /* cosmetic only */ }
    }
}

object Thumbs {
    private val pool = Executors.newFixedThreadPool(2)
    private val cache = LruCache<String, Bitmap>(80)

    fun load(ctx: Context, uri: String, iv: ImageView) {
        cache.get(uri)?.let { iv.setImageBitmap(it); return }
        iv.tag = uri
        pool.execute {
            val bmp = try { decode(ctx, Uri.parse(uri)) } catch (e: Throwable) { null }
            if (bmp != null) {
                cache.put(uri, bmp)
                iv.post { if (iv.tag == uri) { iv.scaleType = ImageView.ScaleType.CENTER_CROP; iv.imageTintList = null; iv.setImageBitmap(bmp) } }
            }
        }
    }

    private fun open(ctx: Context, u: Uri): InputStream? =
        if (u.scheme == "file") FileInputStream(u.path!!) else ctx.contentResolver.openInputStream(u)

    private fun decode(ctx: Context, u: Uri): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open(ctx, u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / (s * 2) >= 320 && o.outHeight / (s * 2) >= 320) s *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = s }
        return open(ctx, u)?.use { BitmapFactory.decodeStream(it, null, o2) }
    }
}

// ============================== Small UI kit ==============================
class Ui(val ctx: Context, val pal: Palette) {
    fun dp(n: Int) = (n * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun ripple(borderless: Boolean = true): Drawable? {
        val attr = if (borderless) android.R.attr.selectableItemBackgroundBorderless else android.R.attr.selectableItemBackground
        val a = ctx.obtainStyledAttributes(intArrayOf(attr))
        return a.getDrawable(0).also { a.recycle() }
    }

    fun shape(color: Int, radiusDp: Int, strokeDp: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
    }

    fun tv(text: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        this.text = text; textSize = sp; setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun iconBtn(res: Int, desc: String, onClick: (View) -> Unit) = ImageButton(ctx).apply {
        setImageResource(res); contentDescription = desc; background = ripple()
        imageTintList = ColorStateList.valueOf(pal.onSurfaceVariant)
        scaleType = ImageView.ScaleType.CENTER; setOnClickListener(onClick)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    fun hideKeyboard(v: View) {
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
    }

    fun copy(text: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("url", text))
    }

    // Page title bar: optional back button, title, action buttons
    fun header(title: String, onBack: (() -> Unit)?, actions: List<View>): View = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64)
        setPadding(dp(if (onBack == null) 16 else 4), dp(4), dp(8), dp(4))
        if (onBack != null) addView(iconBtn(R.drawable.ic_arrow_back, ctx.getString(R.string.back)) { onBack() })
        addView(tv(title, 22f, pal.onSurface).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END },
            LinearLayout.LayoutParams(0, -2, 1f).apply { if (onBack != null) marginStart = dp(8) })
        actions.forEach { addView(it) }
    }

    fun divider(): View = View(ctx).apply {
        setBackgroundColor(pal.outlineVariant); layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    fun section(text: String): View = tv(text, 14f, pal.onSurfaceVariant, bold = true).apply { setPadding(dp(16), dp(20), dp(16), dp(8)) }

    fun empty(text: String): View = tv(text, 16f, pal.onSurfaceVariant).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(240)
    }

    /** Rounded tile holding an icon / favicon (the leading element of a row). */
    fun tile(inner: View, sizeDp: Int = 40, innerDp: Int = 24, color: Int = pal.surfaceContainerHigh) = FrameLayout(ctx).apply {
        background = shape(color, 14)
        addView(inner, FrameLayout.LayoutParams(dp(innerDp), dp(innerDp), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun glyphTile(res: Int): View = tile(ImageView(ctx).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(pal.onSurfaceVariant)
    })

    /** Favicon if cached, otherwise a gray circle with the first letter of the host (like Chrome). */
    fun siteTile(url: String): View {
        val host = hostName(url)
        val ic = Fav.get(ctx, host)
        val inner: View = if (ic != null) ImageView(ctx).apply { setImageBitmap(ic) } else TextView(ctx).apply {
            text = host.removePrefix("www.").take(1).uppercase(Locale.getDefault())
            textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setTextColor(pal.surface)
            background = GradientDrawable().apply { setShape(GradientDrawable.OVAL); setColor(pal.onSurfaceVariant) }
        }
        return tile(inner)
    }

    /** Standard two-line list row. */
    fun row(
        leading: View, title: String, sub: String?, trailing: View?,
        midEllipsis: Boolean = false, onClick: () -> Unit, onLong: ((View) -> Unit)? = null
    ): LinearLayout = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(64)
        setPadding(dp(16), dp(8), dp(4), dp(8))
        background = ripple(false)
        isClickable = true
        setOnClickListener { onClick() }
        onLong?.let { f -> setOnLongClickListener { f(this); true } }
        addView(leading)
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(title, 16f, pal.onSurface).apply {
            setSingleLine(); ellipsize = if (midEllipsis) TextUtils.TruncateAt.MIDDLE else TextUtils.TruncateAt.END
        })
        if (sub != null && sub.isNotEmpty()) col.addView(tv(sub, 14f, pal.onSurfaceVariant).apply {
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END
        })
        addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16); marginEnd = dp(4) })
        if (trailing != null) addView(trailing)
        else addView(View(ctx), LinearLayout.LayoutParams(dp(12), 1))
    }

    fun menu(anchor: View, items: List<Pair<String, () -> Unit>>) {
        val m = PopupMenu(ctx, anchor)
        items.forEachIndexed { i, it -> m.menu.add(0, i, i, it.first) }
        m.setOnMenuItemClickListener { items[it.itemId].second(); true }
        m.show()
    }

    // ---- dates ----
    fun dayStart(ts: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ts; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun dayKey(ts: Long) = if (ts <= 0) 0L else dayStart(ts)

    fun dayLabel(day: Long): String {
        if (day == 0L) return ctx.getString(R.string.day_earlier)
        val date = SimpleDateFormat("d MMM, yyyy", Locale.getDefault()).format(Date(day))
        val today = dayStart(System.currentTimeMillis())
        val yesterday = dayStart(today - 12L * 3600_000)
        return when (day) {
            today -> ctx.getString(R.string.day_today, date)
            yesterday -> ctx.getString(R.string.day_yesterday, date)
            else -> date
        }
    }

    fun fmtSize(b: Long): String {
        val l = Locale.getDefault()
        return when {
            b < 1024 -> "$b B"
            b < 1024L * 1024 -> String.format(l, "%.0f KB", b / 1024.0)
            b < 1024L * 1024 * 1024 -> String.format(l, "%.2f MB", b / 1048576.0)
            else -> String.format(l, "%.2f GB", b / 1073741824.0)
        }
    }
}

/** ListView adapter whose items are lazily built views (no recycling: lists are small and rows are cheap). */
class Cells : BaseAdapter() {
    private var items: List<() -> View> = emptyList()
    fun set(l: List<() -> View>) { items = l; notifyDataSetChanged() }
    override fun getCount() = items.size
    override fun getItem(i: Int) = items[i]
    override fun getItemId(i: Int) = i.toLong()
    override fun getView(i: Int, v: View?, parent: ViewGroup?): View = items[i]()
}

abstract class BasePage(protected val ui: Ui) : Page {
    protected val ctx = ui.ctx
    protected val pal = ui.pal
    private val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.surface); isClickable = true }
    private val headerHolder = FrameLayout(ctx)
    /** Fixed area between the header and the scrolling list. */
    protected val extra = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    protected val cells = Cells()
    protected val list = ListView(ctx).apply {
        divider = null; selector = ColorDrawable(Color.TRANSPARENT); setBackgroundColor(pal.surface)
    }
    override val view: View get() = root

    init {
        root.addView(headerHolder, LinearLayout.LayoutParams(-1, -2))
        root.addView(extra, LinearLayout.LayoutParams(-1, -2))
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        list.adapter = cells
    }

    protected fun setHeader(v: View) { headerHolder.removeAllViews(); headerHolder.addView(v, FrameLayout.LayoutParams(-1, -2)) }

    // Header that turns into a search field: back button, text input, clear button
    protected fun searchHeader(hint: String, onChange: (String) -> Unit, onExit: () -> Unit): View {
        val input = EditText(ctx).apply {
            background = null; textSize = 18f; setTextColor(pal.onSurface); setHintTextColor(pal.onSurfaceVariant)
            this.hint = hint; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val clear = ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.close)) { input.setText("") }.apply { visibility = View.GONE }
        input.doAfterTextChanged { clear.visibility = if (it.isNullOrEmpty()) View.GONE else View.VISIBLE; onChange(it?.toString() ?: "") }
        input.setOnEditorActionListener { v, _, _ -> ui.hideKeyboard(v); true }
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(64); setPadding(ui.dp(4), ui.dp(4), ui.dp(8), ui.dp(4))
            addView(ui.iconBtn(R.drawable.ic_arrow_back, ctx.getString(R.string.back)) { ui.hideKeyboard(input); onExit() })
            addView(input, LinearLayout.LayoutParams(0, -2, 1f))
            addView(clear)
        }
        input.post { input.requestFocus(); (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0) }
        return row
    }

    override fun dispose() { ui.hideKeyboard(view) }
}

// ============================== History ==============================
class HistoryPage(ui: Ui, private val store: Store, private val host: PageHost) : BasePage(ui) {
    private var query = ""
    private var searching = false
    private val clearLink = ui.tv(ctx.getString(R.string.history_clear_link), 16f, pal.primary, bold = true).apply {
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14)); background = ui.ripple(false); isClickable = true
        setOnClickListener { host.requestClearData { refresh() } }
    }

    init {
        extra.addView(clearLink); extra.addView(ui.divider())
        showHeader(); refresh()
    }

    private fun showHeader() {
        setHeader(ui.header(ctx.getString(R.string.page_history), null, listOf(
            ui.iconBtn(R.drawable.ic_info, ctx.getString(R.string.history_info_title)) {
                MaterialAlertDialogBuilder(ctx).setTitle(R.string.history_info_title).setMessage(R.string.history_info_msg)
                    .setPositiveButton(R.string.ok, null).show()
            },
            ui.iconBtn(R.drawable.ic_search, ctx.getString(R.string.search)) { startSearch() },
            ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.close)) { host.close() }
        )))
    }

    private fun startSearch() {
        searching = true; clearLink.visibility = View.GONE; extra.getChildAt(1).visibility = View.GONE
        setHeader(searchHeader(ctx.getString(R.string.search_history), { query = it; refresh() }, { stopSearch() }))
    }

    private fun stopSearch() {
        searching = false; query = ""; clearLink.visibility = View.VISIBLE; extra.getChildAt(1).visibility = View.VISIBLE
        showHeader(); refresh()
    }

    override fun onBack(): Boolean { if (searching) { stopSearch(); return true }; return false }

    private fun refresh() {
        val q = query.trim().lowercase()
        val l = store.history().filter { q.isEmpty() || it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
        val out = mutableListOf<() -> View>()
        var last = Long.MIN_VALUE
        for (e in l) {
            val day = ui.dayKey(e.ts)
            if (day != last) { last = day; out += { ui.section(ui.dayLabel(day)) } }
            out += { rowFor(e) }
        }
        if (l.isEmpty()) out += { ui.empty(ctx.getString(if (q.isEmpty()) R.string.history_empty else R.string.no_results)) }
        cells.set(out)
    }

    private fun rowFor(e: Entry): View = ui.row(
        ui.siteTile(e.url), e.title, hostName(e.url),
        ui.iconBtn(R.drawable.ic_cancel, ctx.getString(R.string.delete)) { store.removeHistory(e.url); refresh() },
        onClick = { host.open(e.url) },
        onLong = { v -> ui.menu(v, listOf(
            ctx.getString(R.string.open_new_tab) to { host.openInNewTab(e.url) },
            ctx.getString(R.string.copy_link) to { ui.copy(e.url); host.toast(ctx.getString(R.string.link_copied)) },
            ctx.getString(R.string.delete) to { store.removeHistory(e.url); refresh() }
        )) }
    )
}

// ============================== Bookmarks ==============================
class BookmarksPage(ui: Ui, private val store: Store, private val host: PageHost) : BasePage(ui) {
    private var folder: String? = null
    private var query = ""
    private var sort = 0 // 0 newest, 1 oldest, 2 A-Z, 3 Z-A
    private val searchBox: EditText

    init {
        searchBox = EditText(ctx).apply {
            background = ui.shape(pal.surfaceContainerHigh, 28)
            hint = ctx.getString(R.string.search_bookmarks); textSize = 16f
            setTextColor(pal.onSurface); setHintTextColor(pal.onSurfaceVariant)
            setSingleLine(); setPadding(ui.dp(24), 0, ui.dp(24), 0); imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { v, _, _ -> ui.hideKeyboard(v); true }
            doAfterTextChanged { query = it?.toString() ?: ""; refresh() }
        }
        extra.addView(searchBox, LinearLayout.LayoutParams(-1, ui.dp(56)).apply {
            setMargins(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8))
        })
        render()
    }

    private fun folderName(key: String): String = when (key) {
        Store.F_MOBILE -> ctx.getString(R.string.folder_mobile)
        Store.F_BAR -> ctx.getString(R.string.folder_bar)
        Store.F_OTHER -> ctx.getString(R.string.folder_other)
        else -> key.removePrefix(Store.CUSTOM_PREFIX)
    }

    override fun onBack(): Boolean {
        if (query.isNotEmpty()) { searchBox.setText(""); ui.hideKeyboard(searchBox); return true }
        if (folder != null) { folder = null; render(); return true }
        return false
    }

    private fun render() {
        val f = folder
        val sortBtn = ui.iconBtn(R.drawable.ic_sort, ctx.getString(R.string.sort)) { v ->
            ui.menu(v, listOf(
                ctx.getString(R.string.sort_newest) to { sort = 0; refresh() },
                ctx.getString(R.string.sort_oldest) to { sort = 1; refresh() },
                ctx.getString(R.string.sort_az) to { sort = 2; refresh() },
                ctx.getString(R.string.sort_za) to { sort = 3; refresh() }
            ))
        }
        val closeBtn = ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.close)) { host.close() }
        if (f == null) {
            setHeader(ui.header(ctx.getString(R.string.page_bookmarks), null, listOf(
                sortBtn,
                ui.iconBtn(R.drawable.ic_folder_add, ctx.getString(R.string.new_folder)) { newFolderDialog() },
                closeBtn
            )))
        } else {
            setHeader(ui.header(folderName(f), { onBack() }, listOf(sortBtn, closeBtn)))
        }
        refresh()
    }

    private fun sorted(l: List<Entry>): List<Entry> = when (sort) {
        1 -> l.reversed()
        2 -> l.sortedBy { it.title.lowercase() }
        3 -> l.sortedByDescending { it.title.lowercase() }
        else -> l
    }

    private fun refresh() {
        val q = query.trim().lowercase()
        val out = mutableListOf<() -> View>()
        val f = folder
        if (q.isNotEmpty() || f != null) {
            var l: List<Entry> = if (f != null) store.bookmarksIn(f) else store.bookmarks()
            if (q.isNotEmpty()) l = l.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
            l = sorted(l)
            l.forEach { e -> out += { bookmarkRow(e) } }
            if (l.isEmpty()) out += { ui.empty(ctx.getString(if (q.isNotEmpty()) R.string.no_results else R.string.no_bookmarks_here)) }
        } else {
            out += { ui.section(ctx.getString(R.string.section_device)) }
            store.allFolders().forEach { key -> out += { folderRow(key) } }
        }
        cells.set(out)
    }

    private fun folderRow(key: String): View {
        val count = store.bookmarksIn(key).size
        val custom = key.startsWith(Store.CUSTOM_PREFIX)
        val tile = FrameLayout(ctx).apply {
            background = ui.shape(pal.primaryContainer, 24)
            addView(ImageView(ctx).apply {
                setImageResource(R.drawable.ic_folder); imageTintList = ColorStateList.valueOf(pal.onPrimaryContainer)
            }, FrameLayout.LayoutParams(ui.dp(24), ui.dp(24), Gravity.TOP or Gravity.START).apply { setMargins(ui.dp(16), ui.dp(16), 0, 0) })
            addView(ui.tv(count.toString(), 18f, pal.onPrimaryContainer),
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, ui.dp(16), ui.dp(12)) })
            layoutParams = LinearLayout.LayoutParams(ui.dp(80), ui.dp(80))
        }
        val actions: (View) -> Unit = { v -> ui.menu(v, listOf(
            ctx.getString(R.string.rename) to { renameFolderDialog(key) },
            ctx.getString(R.string.delete) to { deleteFolderDialog(key, count) }
        )) }
        val more = if (custom) ui.iconBtn(R.drawable.ic_more_vert, ctx.getString(R.string.delete), actions) else null
        val r = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(16), ui.dp(7), ui.dp(4), ui.dp(7))
            background = ui.ripple(false); isClickable = true
            setOnClickListener { folder = key; render() }
            if (custom) setOnLongClickListener { actions(it); true }
            addView(tile)
            addView(ui.tv(folderName(key), 18f, pal.onSurface), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(20); marginEnd = ui.dp(8) })
            if (more != null) addView(more)
        }
        return r
    }

    private fun bookmarkRow(e: Entry): View = ui.row(
        ui.siteTile(e.url), e.title, e.url,
        ui.iconBtn(R.drawable.ic_more_vert, ctx.getString(R.string.menu_settings)) { v -> bookmarkMenu(v, e) },
        onClick = { host.open(e.url) },
        onLong = { v -> bookmarkMenu(v, e) }
    )

    private fun bookmarkMenu(anchor: View, e: Entry) = ui.menu(anchor, listOf(
        ctx.getString(R.string.open_new_tab) to { host.openInNewTab(e.url) },
        ctx.getString(R.string.move_to) to { moveDialog(e) },
        ctx.getString(R.string.copy_link) to { ui.copy(e.url); host.toast(ctx.getString(R.string.link_copied)) },
        ctx.getString(R.string.delete) to { store.removeBookmark(e.url); host.bookmarksChanged(); render() }
    ))

    private fun moveDialog(e: Entry) {
        val keys = store.allFolders()
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.move_to)
            .setItems(keys.map<String, CharSequence> { folderName(it) }.toTypedArray()) { _, i -> store.moveBookmark(e.url, keys[i]); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun nameInput(initial: String): Pair<View, EditText> {
        val input = EditText(ctx).apply { setText(initial); setSingleLine(); hint = ctx.getString(R.string.folder_name); setSelection(text.length) }
        val box = FrameLayout(ctx).apply { setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0); addView(input, FrameLayout.LayoutParams(-1, -2)) }
        return box to input
    }

    private fun newFolderDialog() {
        val (box, input) = nameInput("")
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.new_folder).setView(box)
            .setPositiveButton(R.string.create) { _, _ ->
                if (store.addFolder(input.text.toString()) == null) host.toast(ctx.getString(R.string.folder_exists)) else render()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun renameFolderDialog(key: String) {
        val (box, input) = nameInput(folderName(key))
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.rename).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                if (!store.renameFolder(key, input.text.toString())) host.toast(ctx.getString(R.string.folder_exists)) else render()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun deleteFolderDialog(key: String, count: Int) {
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.delete_folder_title)
            .setMessage(ctx.getString(R.string.delete_folder_msg, count))
            .setPositiveButton(R.string.delete) { _, _ -> store.deleteFolder(key); host.bookmarksChanged(); render() }
            .setNegativeButton(R.string.cancel, null).show()
    }
}

// ============================== Downloads ==============================
class DownloadsPage(ui: Ui, private val store: Store, private val host: PageHost) : BasePage(ui) {
    private var query = ""
    private var searching = false
    private var filter = 0 // 0 all, 1 images, 2 other
    private var lastRunning = 0
    private var disposed = false
    private val sizes = HashMap<String, Long>()
    private val handler = Handler(Looper.getMainLooper())
    private val storageLine = ui.tv("", 14f, pal.onSurfaceVariant).apply { setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(12)) }
    private val chipRow = LinearLayout(ctx).apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(8)) }
    private val totalBytes: Long = try {
        StatFs(Environment.getExternalStorageDirectory().path).totalBytes
    } catch (e: Throwable) { try { StatFs(Environment.getDataDirectory().path).totalBytes } catch (e2: Throwable) { 0L } }

    private val tick = object : Runnable {
        override fun run() {
            if (disposed) return
            val n = host.running().size
            if (n > 0 || lastRunning > 0) refresh()
            lastRunning = n
            handler.postDelayed(this, 700)
        }
    }

    init {
        extra.addView(storageLine); extra.addView(ui.divider()); extra.addView(chipRow)
        showHeader(); buildChips(); refresh()
        handler.postDelayed(tick, 700)
    }

    private fun showHeader() {
        val gear = ui.iconBtn(R.drawable.ic_settings, ctx.getString(R.string.settings)) { v ->
            ui.menu(v, listOf(
                ctx.getString(R.string.dl_threads, store.dlThreads) to { chooseThreads() },
                ctx.getString(R.string.clear_list) to { store.clearDownloads(); refresh() }))
        }
        setHeader(ui.header(ctx.getString(R.string.page_downloads), null, listOf(
            gear,
            ui.iconBtn(R.drawable.ic_search, ctx.getString(R.string.search)) { startSearch() },
            ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.close)) { host.close() }
        )))
    }

    private fun chooseThreads() {
        val values = intArrayOf(1, 2, 4, 8, 16)
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.dl_threads_title)
            .setSingleChoiceItems(values.map { it.toString() }.toTypedArray(), values.indexOf(store.dlThreads)) { dlg, i ->
                store.dlThreads = values[i]; dlg.dismiss()
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun startSearch() {
        searching = true
        setHeader(searchHeader(ctx.getString(R.string.search_downloads), { query = it; refresh() }, { stopSearch() }))
    }

    private fun stopSearch() { searching = false; query = ""; showHeader(); refresh() }

    override fun onBack(): Boolean { if (searching) { stopSearch(); return true }; return false }
    override fun dispose() { disposed = true; handler.removeCallbacksAndMessages(null); super.dispose() }

    private fun buildChips() {
        chipRow.removeAllViews()
        val defs = listOf(
            Triple(R.string.filter_all, 0, 0),
            Triple(R.string.filter_images, 1, R.drawable.ic_image),
            Triple(R.string.filter_other, 2, R.drawable.ic_file)
        )
        for ((label, id, icon) in defs) {
            val sel = filter == id
            val fg = if (sel) pal.onSecondaryContainer else pal.onSurfaceVariant
            val chip = LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), 0, ui.dp(16), 0)
                background = if (sel) ui.shape(pal.secondaryContainer, 10) else ui.shape(Color.TRANSPARENT, 10, 1, pal.outline)
                isClickable = true
                setOnClickListener { filter = id; buildChips(); refresh() }
                val g = if (sel) R.drawable.ic_check else icon
                if (g != 0) addView(ImageView(ctx).apply {
                    setImageResource(g); imageTintList = ColorStateList.valueOf(fg)
                }, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)).apply { marginEnd = ui.dp(8) })
                else setPadding(ui.dp(16), 0, ui.dp(16), 0)
                addView(ui.tv(ctx.getString(label), 14f, fg, bold = true))
            }
            chipRow.addView(chip, LinearLayout.LayoutParams(-2, ui.dp(36)).apply { marginEnd = ui.dp(8) })
        }
    }

    private fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")

    private fun sizeOf(e: Entry): Long {
        if (e.size > 0) return e.size
        return sizes.getOrPut(e.url) {
            try {
                val u = Uri.parse(e.url)
                if (u.scheme == "file") File(u.path!!).length()
                else ctx.contentResolver.query(u, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
            } catch (ex: Exception) { 0L }
        }
    }

    private fun refresh() {
        val q = query.trim().lowercase()
        val all = store.downloads()
        storageLine.text = ctx.getString(R.string.storage_used, ui.fmtSize(all.sumOf { sizeOf(it) }), if (totalBytes > 0) ui.fmtSize(totalBytes) else "?")
        val run = if (q.isEmpty() && filter != 1) host.running() else emptyList()
        val done = all.filter {
            (q.isEmpty() || it.title.lowercase().contains(q)) &&
                (filter == 0 || (filter == 1) == isImage(it.title))
        }
        val out = mutableListOf<() -> View>()
        if (run.isNotEmpty()) {
            out += { ui.section(ctx.getString(R.string.dl_section_running)) }
            run.forEach { d -> out += { runningRow(d) } }
        }
        var last = Long.MIN_VALUE
        var i = 0
        while (i < done.size) {
            val day = ui.dayKey(done[i].ts)
            val group = done.drop(i).takeWhile { ui.dayKey(it.ts) == day }
            i += group.size
            if (day != last) { last = day; out += { ui.section(ui.dayLabel(day)) } }
            val (imgs, files) = group.partition { isImage(it.title) }
            files.forEach { e -> out += { fileRow(e) } }
            imgs.chunked(3).forEach { chunk -> out += { imageGridRow(chunk) } }
        }
        if (done.isEmpty() && run.isEmpty()) out += { ui.empty(ctx.getString(if (q.isEmpty() && filter == 0) R.string.downloads_empty else R.string.no_results)) }
        cells.set(out)
    }

    private fun fileRow(e: Entry): View {
        val sz = sizeOf(e)
        val sub = listOfNotNull(if (sz > 0) ui.fmtSize(sz) else null, e.src.ifEmpty { null }).joinToString(" • ")
        return ui.row(
            ui.glyphTile(R.drawable.ic_file).apply { background = ui.shape(pal.surfaceContainerHigh, 20) },
            e.title, sub,
            ui.iconBtn(R.drawable.ic_more_vert, ctx.getString(R.string.menu_settings)) { v -> fileMenu(v, e) },
            midEllipsis = true,
            onClick = { host.openFile(e) }, onLong = { v -> fileMenu(v, e) }
        )
    }

    private fun fileMenu(anchor: View, e: Entry) = ui.menu(anchor, listOf(
        ctx.getString(R.string.open) to { host.openFile(e) },
        ctx.getString(R.string.share) to { host.shareFile(e) },
        ctx.getString(R.string.remove_from_list) to { store.removeDownload(e.url); refresh() },
        ctx.getString(R.string.delete_file) to {
            MaterialAlertDialogBuilder(ctx).setTitle(R.string.delete_file_title)
                .setMessage(ctx.getString(R.string.delete_file_msg, e.title))
                .setPositiveButton(R.string.delete) { _, _ -> host.deleteFile(e); refresh() }
                .setNegativeButton(R.string.cancel, null).show()
        }
    ))

    private fun runningRow(d: Dl): View {
        val sub = when (d.state) {
            2 -> ctx.getString(R.string.dl_failed_row)
            else -> if (d.total > 0) "${ui.fmtSize(d.done)} / ${ui.fmtSize(d.total)} • ${d.done * 100 / d.total}%" else ui.fmtSize(d.done)
        }
        val r = ui.row(
            ui.glyphTile(R.drawable.ic_file).apply { background = ui.shape(pal.surfaceContainerHigh, 20) },
            d.name, sub,
            ui.iconBtn(R.drawable.ic_close, ctx.getString(R.string.cancel)) { host.cancel(d); refresh() },
            midEllipsis = true, onClick = {}
        )
        if (d.state == 0) {
            val col = r.getChildAt(1) as LinearLayout
            col.addView(LinearProgressIndicator(ctx).apply {
                trackThickness = ui.dp(3); setIndicatorColor(pal.primary); trackColor = pal.surfaceContainerHigh
                if (d.total > 0) { isIndeterminate = false; max = 100; progress = (d.done * 100 / d.total).toInt() } else isIndeterminate = true
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(6) })
        } else (r.getChildAt(1) as LinearLayout).getChildAt(1)?.let { (it as TextView).setTextColor(pal.error) }
        return r
    }

    private class Square(ctx: Context) : FrameLayout(ctx) {
        override fun onMeasure(w: Int, h: Int) { super.onMeasure(w, w) }
    }

    private fun imageGridRow(chunk: List<Entry>): View = LinearLayout(ctx).apply {
        setPadding(ui.dp(14), ui.dp(2), ui.dp(14), ui.dp(2))
        for (k in 0 until 3) {
            val e = chunk.getOrNull(k)
            val cell = Square(ctx).apply {
                if (e != null) {
                    background = ui.shape(pal.surfaceContainerHigh, 12)
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, ui.dp(12).toFloat()) }
                    }
                    val iv = ImageView(ctx).apply {
                        scaleType = ImageView.ScaleType.CENTER; setImageResource(R.drawable.ic_image)
                        imageTintList = ColorStateList.valueOf(pal.onSurfaceVariant)
                    }
                    addView(iv, FrameLayout.LayoutParams(-1, -1))
                    Thumbs.load(ctx, e.url, iv)
                    contentDescription = e.title
                    isClickable = true
                    setOnClickListener { host.openFile(e) }
                    setOnLongClickListener { fileMenu(it, e); true }
                }
            }
            addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(ui.dp(2), ui.dp(2), ui.dp(2), ui.dp(2)) })
        }
    }
}
