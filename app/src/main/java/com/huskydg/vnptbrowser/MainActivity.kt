package com.huskydg.vnptbrowser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import engine.Engine
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

class Tab(val web: WebView) {
    var title = ""
    var url = ""
    var thumb: Bitmap? = null
}

class Dl(val name: String) {
    @Volatile var done = 0L
    @Volatile var total = -1L
    @Volatile var state = 0 // 0 đang tải, 1 xong, 2 lỗi
}

class MainActivity : AppCompatActivity() {
    private val BLUE = Color.parseColor("#0055A5")
    private val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private lateinit var store: Store
    private lateinit var mainCol: LinearLayout
    private lateinit var fullHolder: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var urlBar: EditText
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var container: FrameLayout
    private lateinit var suggestList: ListView
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var starBtn: Button
    private lateinit var tabBtn: Button

    private val tabs = mutableListOf<Tab>()
    private var cur: Tab? = null
    private var ready = false
    private var proxyPort = 0
    @Volatile private var caCert: X509Certificate? = null

    private var settingUrl = false
    private var suggestTargets: List<String> = emptyList()
    private var scrollAccum = 0
    private var barsHidden = false
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var permCb: ((Map<String, Boolean>) -> Unit)? = null
    private val running = mutableListOf<Dl>()

    private val fileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        permCb?.invoke(r); permCb = null
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun night() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    // ============================== UI ==============================
    override fun onCreate(s: Bundle?) {
        store = Store(this)
        applyNightMode()
        super.onCreate(s)

        mainCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        topBar = LinearLayout(this).apply {
            setBackgroundColor(BLUE); setPadding(dp(8), dp(8), dp(8), dp(8)); gravity = Gravity.CENTER_VERTICAL
        }
        status = TextView(this).apply { text = "…"; setTextColor(Color.WHITE); setPadding(0, 0, dp(8), 0); setOnClickListener { showEngineInfo() } }
        urlBar = EditText(this).apply {
            setBackgroundColor(Color.WHITE); setTextColor(Color.BLACK); setHintTextColor(Color.GRAY)
            setSingleLine(); setPadding(dp(12), dp(8), dp(12), dp(8))
            hint = "Nhập địa chỉ hoặc tìm kiếm"; imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
            setOnFocusChangeListener { _, f -> if (!f) hideSuggestions() }
        }
        urlBar.doAfterTextChanged { if (urlBar.hasFocus() && !settingUrl) updateSuggestions(it?.toString() ?: "") }
        topBar.addView(status)
        topBar.addView(urlBar, LinearLayout.LayoutParams(0, -2, 1f))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }

        findBar = LinearLayout(this).apply { visibility = View.GONE; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        findInput = EditText(this).apply { hint = "Tìm trong trang"; setSingleLine() }
        findInput.doAfterTextChanged { cur?.web?.findAllAsync(it?.toString() ?: "") }
        findBar.addView(findInput, LinearLayout.LayoutParams(0, -2, 1f))
        findBar.addView(barBtn("▲") { cur?.web?.findNext(false) })
        findBar.addView(barBtn("▼") { cur?.web?.findNext(true) })
        findBar.addView(barBtn("✕") { closeFind() })

        // Danh sách gợi ý (bookmark + lịch sử cục bộ, không gọi mạng ngoài engine)
        suggestList = ListView(this).apply { visibility = View.GONE }
        suggestList.setOnItemClickListener { _, _, i, _ -> go(suggestTargets[i]) }

        container = FrameLayout(this)
        swipe = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(BLUE)
            addView(container, ViewGroup.LayoutParams(-1, -1))
            setOnChildScrollUpCallback { _, _ -> (cur?.web?.scrollY ?: 0) > 0 }
            setOnRefreshListener { cur?.web?.reload() }
        }

        bottomBar = LinearLayout(this)
        starBtn = barBtn("☆") { toggleBookmark() }
        tabBtn = barBtn("1") { showTabs() }
        listOf(
            barBtn("◀") { cur?.web?.let { if (it.canGoBack()) it.goBack() } },
            barBtn("▶") { cur?.web?.let { if (it.canGoForward()) it.goForward() } },
            barBtn("⟳") { cur?.web?.reload() },
            starBtn, tabBtn,
            barBtn("⋮") { showMenu(it) }
        ).forEach { bottomBar.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f)) }

        mainCol.addView(topBar)
        mainCol.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        mainCol.addView(findBar)
        mainCol.addView(suggestList, LinearLayout.LayoutParams(-1, 0, 1f))
        mainCol.addView(swipe, LinearLayout.LayoutParams(-1, 0, 1f))
        mainCol.addView(bottomBar)

        fullHolder = FrameLayout(this).apply { visibility = View.GONE; setBackgroundColor(Color.BLACK) }
        val rootFrame = FrameLayout(this)
        rootFrame.addView(mainCol, FrameLayout.LayoutParams(-1, -1))
        rootFrame.addView(fullHolder, FrameLayout.LayoutParams(-1, -1))
        setContentView(rootFrame)

        recolor()
        startEngine()
    }

    private fun barBtn(t: String, onClick: (View) -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = t; setOnClickListener(onClick) }

    private fun applyNightMode() {
        AppCompatDelegate.setDefaultNightMode(
            when (store.darkMode) { 1 -> AppCompatDelegate.MODE_NIGHT_NO; 2 -> AppCompatDelegate.MODE_NIGHT_YES; else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM }
        )
    }

    private fun recolor() {
        val n = night()
        bottomBar.setBackgroundColor(Color.parseColor(if (n) "#1D2733" else "#EEF3FA"))
        val fg = if (n) Color.WHITE else Color.parseColor("#1B1B1B")
        for (i in 0 until bottomBar.childCount) (bottomBar.getChildAt(i) as? Button)?.setTextColor(fg)
        tabs.forEach { applyWeb(it.web) }
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); recolor() }

    // ============================== Tab ==============================
    @SuppressLint("SetJavaScriptEnabled")
    private fun newTab(url: String?, load: Boolean = true): Tab {
        val tab = Tab(WebView(this))
        val w = tab.web
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            builtInZoomControls = true; displayZoomControls = false
        }
        ViewCompat.setImportantForAutofill(w, View.IMPORTANT_FOR_AUTOFILL_YES) // Android Autofill (lưu mật khẩu)
        applyWeb(w)

        w.setOnScrollChangeListener { _, _, y, _, oy ->
            if (tab !== cur) return@setOnScrollChangeListener
            val dy = y - oy
            if (y <= 0) { showBars(); return@setOnScrollChangeListener }
            if (dy * scrollAccum < 0) scrollAccum = 0
            scrollAccum += dy
            if (scrollAccum > dp(40)) hideBars() else if (scrollAccum < -dp(40)) showBars()
        }

        w.webViewClient = object : WebViewClient() {
            override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                if (caCert != null && signedByOurCa(e.certificate)) h.proceed() else h.cancel()
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                val u = r.url.toString()
                if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("about:") ||
                    u.startsWith("blob:") || u.startsWith("data:")) return false
                if (u.startsWith("file:") || u.startsWith("content:")) return true
                try {
                    val i = Intent.parseUri(u, Intent.URI_INTENT_SCHEME).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE); component = null; selector = null
                    }
                    startActivity(i)
                } catch (e: Exception) { toast("Không mở được liên kết này") }
                return true
            }
            override fun onPageStarted(v: WebView, u: String, f: Bitmap?) {
                tab.url = if (isNewTabUrl(u)) "" else u
                if (tab === cur) { setUrlText(tab.url); updateStar(); showBars() }
            }
            override fun onPageFinished(v: WebView, u: String) {
                if (isNewTabUrl(u)) { tab.url = ""; tab.title = "Tab mới" }
                else { tab.url = u; tab.title = v.title ?: u; store.addHistory(tab.title, u) }
                if (tab === cur) { setUrlText(tab.url); updateStar() }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                if (tab !== cur) return
                progress.progress = p
                progress.visibility = if (p >= 100) View.GONE else View.VISIBLE
                if (p >= 100) swipe.isRefreshing = false
            }
            override fun onReceivedTitle(v: WebView, t: String?) { if (!isNewTabUrl(v.url ?: "")) tab.title = t ?: "" }
            override fun onCreateWindow(v: WebView, dialog: Boolean, user: Boolean, msg: Message): Boolean {
                val t = newTab(null, load = false)
                (msg.obj as WebView.WebViewTransport).webView = t.web
                msg.sendToTarget()
                return true
            }
            override fun onCloseWindow(v: WebView) { closeTab(tab) }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try { fileLauncher.launch(p.createIntent()); true } catch (e: Exception) { fileCb = null; false }
            }
            // Toàn màn hình video
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (customView != null) { cb.onCustomViewHidden(); return }
                customView = view; customCb = cb
                fullHolder.addView(view, FrameLayout.LayoutParams(-1, -1))
                fullHolder.visibility = View.VISIBLE; mainCol.visibility = View.GONE
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
            override fun onHideCustomView() { exitFullscreen() }
            // Camera / micro
            override fun onPermissionRequest(r: PermissionRequest) {
                val need = mutableListOf<String>(); val grant = mutableListOf<String>(); val label = mutableListOf<String>()
                for (res in r.resources) when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> { need += Manifest.permission.CAMERA; grant += res; label += "camera" }
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> { need += Manifest.permission.RECORD_AUDIO; grant += res; label += "micro" }
                }
                if (need.isEmpty()) { r.deny(); return }
                askPermission("${r.origin.host} muốn dùng ${label.joinToString(" và ")}", need, false) { ok ->
                    if (ok) r.grant(grant.toTypedArray()) else r.deny()
                }
            }
            // Vị trí
            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
                askPermission("$origin muốn biết vị trí của bạn",
                    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), true) { ok ->
                    cb.invoke(origin, ok, false)
                }
            }
        }
        w.setDownloadListener { u, ua, cd, mime, _ -> download(u, ua, cd, mime) }

        tabs.add(tab)
        select(tab)
        if (load) { if (url == null) loadNewTabPage(tab) else w.loadUrl(url) }
        return tab
    }

    private fun isNewTabUrl(u: String) = u.isBlank() || u.startsWith("data:") || u == "about:blank"

    private fun loadNewTabPage(tab: Tab) {
        tab.url = ""; tab.title = "Tab mới"
        tab.web.loadDataWithBaseURL(null, NewTabPage.html(store), "text/html", "utf-8", null)
        if (tab === cur) setUrlText("")
    }

    private fun select(tab: Tab) {
        cur?.let { if (it !== tab) capture(it) }
        cur = tab
        closeFind(); hideSuggestions(); showBars()
        container.removeAllViews()
        (tab.web.parent as? ViewGroup)?.removeView(tab.web)
        container.addView(tab.web, FrameLayout.LayoutParams(-1, -1))
        setUrlText(tab.url)
        progress.visibility = View.GONE
        swipe.isRefreshing = false
        tabBtn.text = tabs.size.toString()
        updateStar()
    }

    private fun closeTab(tab: Tab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tabs.removeAt(i)
        (tab.web.parent as? ViewGroup)?.removeView(tab.web)
        tab.web.destroy()
        tab.thumb = null
        if (tabs.isEmpty()) { cur = null; newTab(null) }
        else if (tab === cur) select(tabs[minOf(i, tabs.lastIndex)])
        else tabBtn.text = tabs.size.toString()
    }

    private fun applyWeb(w: WebView) {
        val d = store.desktop
        w.settings.userAgentString = if (d) DESKTOP_UA else null
        w.settings.useWideViewPort = d
        w.settings.loadWithOverviewMode = d
        w.settings.textZoom = store.textZoom
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.settings, night())
        }
    }

    private fun capture(t: Tab) {
        val w = t.web
        if (w.width <= 0 || w.height <= 0) return
        try {
            val k = 0.33f
            val b = Bitmap.createBitmap((w.width * k).toInt().coerceAtLeast(1), (w.height * k).toInt().coerceAtLeast(1), Bitmap.Config.RGB_565)
            val c = Canvas(b); c.scale(k, k); w.draw(c)
            t.thumb = b
        } catch (e: Exception) { }
    }

    private fun showBars() {
        scrollAccum = 0
        if (barsHidden) { topBar.visibility = View.VISIBLE; bottomBar.visibility = View.VISIBLE; barsHidden = false }
    }

    private fun hideBars() {
        scrollAccum = 0
        if (!barsHidden && findBar.visibility != View.VISIBLE && !urlBar.hasFocus()) {
            topBar.visibility = View.GONE; bottomBar.visibility = View.GONE; barsHidden = true
        }
    }

    private fun exitFullscreen() {
        customView?.let { fullHolder.removeView(it) }
        customView = null
        fullHolder.visibility = View.GONE; mainCol.visibility = View.VISIBLE
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        customCb?.onCustomViewHidden(); customCb = null
    }

    // ============================== Lưới tab (có ảnh thu nhỏ) ==============================
    private fun showTabs() {
        cur?.let { capture(it) }
        val grid = GridLayout(this).apply { columnCount = 2; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val dlg = AlertDialog.Builder(this).setTitle("Tab")
            .setView(ScrollView(this).apply { addView(grid) })
            .setPositiveButton("+ Tab mới") { _, _ -> newTab(null) }
            .setNegativeButton("Đóng", null).create()
        var fill: () -> Unit = {}
        fill = {
            grid.removeAllViews()
            for (t in tabs.toList()) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(6), dp(6), dp(6), dp(6))
                    background = GradientDrawable().apply {
                        setColor(Color.TRANSPARENT); cornerRadius = dp(10).toFloat()
                        setStroke(dp(if (t === cur) 3 else 1), if (t === cur) BLUE else Color.GRAY)
                    }
                }
                val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                head.addView(TextView(this).apply {
                    text = t.title.ifBlank { "Tab mới" }; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END; textSize = 12f
                }, LinearLayout.LayoutParams(0, -2, 1f))
                head.addView(TextView(this).apply {
                    text = "✕"; setPadding(dp(8), dp(4), dp(4), dp(4)); setOnClickListener { closeTab(t); fill() }
                })
                card.addView(head)
                card.addView(ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.parseColor("#33888888"))
                    t.thumb?.let { setImageBitmap(it) }
                }, LinearLayout.LayoutParams(-1, dp(150)))
                card.setOnClickListener { dlg.dismiss(); select(t) }
                grid.addView(card, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0; setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
        }
        fill()
        dlg.show()
    }

    // ============================== Điều hướng + gợi ý ==============================
    private fun setUrlText(s: String) { settingUrl = true; urlBar.setText(s); settingUrl = false }

    private fun normalize(t: String): String {
        val s = t.trim()
        return when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains(".") && !s.contains(" ") -> "https://$s"
            else -> Store.SEARCH_ACTIONS[store.searchEngine.coerceIn(0, 2)] + "?q=" + java.net.URLEncoder.encode(s, "UTF-8")
        }
    }

    private fun go(input: String) {
        if (!ready || input.isBlank()) return
        hideSuggestions()
        urlBar.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
        val u = normalize(input)
        (cur ?: newTab(null, load = false)).web.loadUrl(u)
    }

    private fun updateSuggestions(q: String) {
        val s = q.trim()
        if (s.isEmpty()) { hideSuggestions(); return }
        val low = s.lowercase()
        fun hit(e: Entry) = e.title.lowercase().contains(low) || e.url.lowercase().contains(low)
        val seen = HashSet<String>()
        val items = mutableListOf("🔍 $s" to s)
        store.bookmarks().filter(::hit).take(3).forEach { if (seen.add(it.url)) items += "★ ${it.title}\n${it.url}" to it.url }
        store.history().filter(::hit).take(6).forEach { if (seen.add(it.url)) items += "🕘 ${it.title}\n${it.url}" to it.url }
        suggestTargets = items.map { it.second }
        suggestList.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, items.map { it.first })
        suggestList.visibility = View.VISIBLE
        swipe.visibility = View.GONE
    }

    private fun hideSuggestions() {
        if (suggestList.visibility == View.VISIBLE) { suggestList.visibility = View.GONE; swipe.visibility = View.VISIBLE }
    }

    // ============================== Bookmark / lịch sử / tải xuống ==============================
    private fun updateStar() {
        starBtn.text = if (cur?.url?.let { it.isNotBlank() && store.isBookmarked(it) } == true) "★" else "☆"
    }

    private fun toggleBookmark() {
        val t = cur ?: return
        if (!t.url.startsWith("http")) return
        val added = store.toggleBookmark(t.title, t.url)
        toast(if (added) "Đã thêm bookmark" else "Đã bỏ bookmark")
        updateStar()
    }

    private fun showBookmarks() {
        val l = store.bookmarks()
        showList("Bookmark (giữ để xóa)", l.map { it.title + "\n" + it.url }, "Chưa có bookmark",
            { go(l[it].url) }, { store.removeBookmark(l[it].url); updateStar() })
    }

    private fun showHistory() {
        val l = store.history()
        showList("Lịch sử (giữ để xóa)", l.map { it.title + "\n" + it.url }, "Chưa có lịch sử",
            { go(l[it].url) }, { store.removeHistory(l[it].url) },
            "Xóa hết" to { store.clearHistory(); toast("Đã xóa lịch sử") })
    }

    private fun showDownloads() {
        val done = store.downloads()
        val run = running.toList()
        val labels = run.map { d ->
            val st = when (d.state) { 2 -> "✗ lỗi"; 1 -> "✓"; else -> if (d.total > 0) "⬇ ${d.done * 100 / d.total}%" else "⬇ ${d.done / 1024} KB" }
            "$st  ${d.name}"
        } + done.map { "✓  ${it.title}" }
        showList("Tải xuống (chạm để mở, giữ để xóa khỏi danh sách)", labels, "Chưa có tải xuống",
            { i ->
                if (i >= run.size) openDownload(done[i - run.size])
            },
            { i -> if (i >= run.size) store.removeDownload(done[i - run.size].url) else running.remove(run[i]) })
    }

    private fun openDownload(e: Entry) {
        try {
            val uri = Uri.parse(e.url)
            if (uri.scheme == "file") { toast("Đã lưu tại: ${uri.path}"); return }
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (ex: Exception) { toast("Không có ứng dụng để mở file này") }
    }

    private fun showList(
        title: String, labels: List<String>, empty: String,
        onClick: (Int) -> Unit, onLong: (Int) -> Unit, neutral: Pair<String, () -> Unit>? = null
    ) {
        if (labels.isEmpty() && empty.isNotEmpty()) { toast(empty); return }
        val lv = ListView(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        val b = AlertDialog.Builder(this).setTitle(title).setView(lv).setNegativeButton("Đóng", null)
        neutral?.let { n -> b.setNeutralButton(n.first) { _, _ -> n.second() } }
        val d = b.create()
        lv.setOnItemClickListener { _, _, i, _ -> d.dismiss(); onClick(i) }
        lv.setOnItemLongClickListener { _, _, i, _ -> d.dismiss(); onLong(i); true }
        d.show()
    }

    // ============================== Menu / cài đặt ==============================
    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Tab mới")
        m.menu.add(0, 2, 0, "Bookmark")
        m.menu.add(0, 3, 0, "Lịch sử")
        m.menu.add(0, 11, 0, "Tải xuống")
        m.menu.add(0, 4, 0, "Tìm trong trang")
        m.menu.add(0, 5, 0, "Trang desktop").apply { isCheckable = true; isChecked = store.desktop }
        m.menu.add(0, 6, 0, "Chia sẻ")
        m.menu.add(0, 7, 0, "Trang chủ")
        m.menu.add(0, 8, 0, "Cài đặt")
        m.menu.add(0, 9, 0, "Xóa dữ liệu duyệt web")
        m.menu.add(0, 10, 0, "Thông tin engine")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> newTab(null)
                2 -> showBookmarks()
                3 -> showHistory()
                11 -> showDownloads()
                4 -> { findBar.visibility = View.VISIBLE; findInput.requestFocus() }
                5 -> { store.desktop = !store.desktop; tabs.forEach { t -> applyWeb(t.web) }; cur?.web?.reload() }
                6 -> cur?.url?.takeIf { u -> u.startsWith("http") }?.let { u ->
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, u), "Chia sẻ"))
                }
                7 -> go(store.home)
                8 -> showSettings()
                9 -> clearData()
                10 -> showEngineInfo()
            }
            true
        }
        m.show()
    }

    private fun closeFind() {
        if (findBar.visibility == View.VISIBLE) {
            cur?.web?.clearMatches(); findInput.setText(""); findBar.visibility = View.GONE
        }
    }

    private fun clearData() {
        AlertDialog.Builder(this).setTitle("Xóa dữ liệu duyệt web?")
            .setMessage("Xóa cookie, cache, lưu trữ trang và lịch sử. Bookmark được giữ lại.")
            .setPositiveButton("Xóa") { _, _ ->
                tabs.forEach { it.web.clearCache(true); it.web.clearHistory() }
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                store.clearHistory(); toast("Đã xóa")
            }.setNegativeButton("Hủy", null).show()
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 12f; setPadding(0, dp(12), 0, 0) }.also { box.addView(it) }
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); setSingleLine() }.also { box.addView(it) }
        fun spinner(items: List<String>, sel: Int) = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items); setSelection(sel)
        }.also { box.addView(it) }

        label("Công cụ tìm kiếm")
        val engineSp = spinner(Store.SEARCH_NAMES, store.searchEngine)
        label("Giao diện")
        val darkSp = spinner(listOf("Theo hệ thống", "Sáng", "Tối"), store.darkMode)
        val zoomLabel = label("Cỡ chữ: ${store.textZoom}%")
        val zoom = SeekBar(this).apply {
            max = 70; progress = store.textZoom - 80
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, u: Boolean) { zoomLabel.text = "Cỡ chữ: ${p + 80}%" }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }.also { box.addView(it) }
        label("Trang chủ")
        val home = field("Trang chủ", store.home)
        label("Worker hostname")
        val worker = field("Worker hostname", store.workerHost)
        label("IP ép cố định")
        val ip = field("IP ép cố định", store.forcedIp)

        AlertDialog.Builder(this).setTitle("Cài đặt").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Lưu") { _, _ ->
                val changed = worker.text.toString().trim() != store.workerHost || ip.text.toString().trim() != store.forcedIp
                store.workerHost = worker.text.toString().trim()
                store.forcedIp = ip.text.toString().trim()
                store.home = normalize(home.text.toString())
                store.searchEngine = engineSp.selectedItemPosition
                store.textZoom = zoom.progress + 80
                val darkChanged = darkSp.selectedItemPosition != store.darkMode
                store.darkMode = darkSp.selectedItemPosition
                if (darkChanged) applyNightMode()
                recolor()
                if (changed) startEngine()
            }.setNegativeButton("Hủy", null).show()
    }

    private fun showEngineInfo() {
        val pkg = WebViewCompat.getCurrentWebViewPackage(this)
        val cr = Regex("Chrome/([\\d.]+)").find(WebSettings.getDefaultUserAgent(this))?.groupValues?.get(1)
        val msg = "Engine: " + (if (cr != null) "Chromium $cr" else "không xác định (không phải Chromium?)") +
            "\nWebView provider: ${pkg?.packageName} ${pkg?.versionName}" +
            "\nProxy: 127.0.0.1:$proxyPort (VNPT engine)\nWorker: ${store.workerHost} → ${store.forcedIp} (ECH)\n\n" +
            "Đổi Chromium: Cài đặt > Tùy chọn nhà phát triển > Triển khai WebView."
        AlertDialog.Builder(this).setTitle("VNPT Serverless Browser").setMessage(msg).setPositiveButton("OK", null).show()
    }

    // ============================== Quyền (camera/micro/vị trí) ==============================
    private fun askPermission(msg: String, perms: List<String>, anyOf: Boolean, cb: (Boolean) -> Unit) {
        fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        AlertDialog.Builder(this).setMessage(msg).setCancelable(false)
            .setPositiveButton("Cho phép") { _, _ ->
                val missing = perms.filter { !granted(it) }
                if (missing.isEmpty() || (anyOf && perms.any { granted(it) })) cb(true)
                else {
                    permCb = { r -> cb(if (anyOf) r.values.any { it } else r.values.all { it }) }
                    permLauncher.launch(missing.toTypedArray())
                }
            }
            .setNegativeButton("Từ chối") { _, _ -> cb(false) }.show()
    }

    // ============================== Engine ==============================
    private fun startEngine() {
        ready = false
        status.text = "⏳"
        val worker = store.workerHost; val ip = store.forcedIp
        Executors.newSingleThreadExecutor().execute {
            try {
                val port = Engine.start(filesDir.absolutePath, worker, ip, 0).toInt()
                val pem = Engine.caCertPEM()
                caCert = parseCa(pem)
                proxyPort = port
                val err = Engine.probe()
                runOnUiThread {
                    if (err.isNotEmpty()) { status.text = "⚠ ECH"; showError(err); return@runOnUiThread }
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        status.text = "⚠"; showError("WebView không hỗ trợ PROXY_OVERRIDE"); return@runOnUiThread
                    }
                    val cfg = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build() // không có DIRECT: fail-closed
                    ProxyController.getInstance().setProxyOverride(cfg, { it.run() }) {
                        status.text = "🔒 ECH"; ready = true
                        if (tabs.isEmpty()) newTab(intent?.dataString) else cur?.web?.reload()
                    }
                }
            } catch (e: Exception) { runOnUiThread { status.text = "⚠"; showError(e.message ?: "lỗi") } }
        }
    }

    private fun showError(m: String) {
        AlertDialog.Builder(this).setTitle("Bị chặn (fail-closed)").setMessage(m)
            .setPositiveButton("Thử lại") { _, _ -> startEngine() }.show()
    }

    // ============================== Tin CA cục bộ ==============================
    private fun parseCa(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate

    private fun x509(c: SslCertificate): X509Certificate? = try {
        if (Build.VERSION.SDK_INT >= 29) c.x509Certificate
        else SslCertificate.saveState(c).getByteArray("x509-certificate")?.let {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it)) as X509Certificate
        }
    } catch (e: Exception) { null }

    private fun signedByOurCa(c: SslCertificate): Boolean = try {
        val leaf = x509(c)!!
        leaf.checkValidity()
        leaf.verify(caCert!!.publicKey)
        true
    } catch (e: Exception) { false }

    // ============================== Tải file (đi qua engine, không bypass proxy) ==============================
    private fun download(u: String, ua: String?, cd: String?, mime: String?) {
        if (!u.startsWith("http")) { toast("Chưa hỗ trợ tải từ liên kết này"); return }
        val name = URLUtil.guessFileName(u, cd, mime)
        val d = Dl(name); running.add(d)
        toast("Đang tải $name")
        Executors.newSingleThreadExecutor().execute {
            try {
                val conn = URL(u).openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort))) as HttpURLConnection
                if (conn is HttpsURLConnection) conn.sslSocketFactory = trustOurCa()
                ua?.let { conn.setRequestProperty("User-Agent", it) }
                CookieManager.getInstance().getCookie(u)?.let { conn.setRequestProperty("Cookie", it) }
                conn.connectTimeout = 20000
                if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                d.total = conn.contentLengthLong
                val out: java.io.OutputStream; val saved: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                    out = contentResolver.openOutputStream(uri)!!; saved = uri.toString()
                } else {
                    val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                    out = f.outputStream(); saved = Uri.fromFile(f).toString()
                }
                val buf = ByteArray(32 * 1024)
                conn.inputStream.use { ins -> out.use { o ->
                    while (true) { val n = ins.read(buf); if (n < 0) break; o.write(buf, 0, n); d.done += n }
                } }
                d.state = 1
                store.addDownload(name, saved)
                runOnUiThread { running.remove(d); toast("Đã tải xong: $name") }
            } catch (e: Exception) {
                d.state = 2
                runOnUiThread { toast("Tải thất bại: ${e.message}") }
            }
        }
    }

    private fun trustOurCa(): javax.net.ssl.SSLSocketFactory {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("vnpt", caCert) }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        return SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }.socketFactory
    }

    // ============================== Vòng đời ==============================
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.dataString?.let { go(it) }
    }

    @Deprecated("") override fun onBackPressed() {
        val w = cur?.web
        when {
            customView != null -> exitFullscreen()
            suggestList.visibility == View.VISIBLE -> { hideSuggestions(); urlBar.clearFocus() }
            findBar.visibility == View.VISIBLE -> closeFind()
            w != null && w.canGoBack() -> w.goBack()
            tabs.size > 1 -> cur?.let { closeTab(it) }
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        tabs.forEach { it.web.destroy() }
        Engine.stop()
        super.onDestroy()
    }
}
