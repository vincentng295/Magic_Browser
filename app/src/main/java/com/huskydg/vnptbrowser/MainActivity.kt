package com.huskydg.vnptbrowser

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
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
}

class MainActivity : AppCompatActivity() {
    private val BLUE = Color.parseColor("#0055A5")
    private val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private lateinit var store: Store
    private lateinit var urlBar: EditText
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var container: FrameLayout
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var starBtn: Button
    private lateinit var tabBtn: Button

    private val tabs = mutableListOf<Tab>()
    private var cur: Tab? = null
    private var ready = false
    private var proxyPort = 0
    @Volatile private var caCert: X509Certificate? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null

    private val fileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    // ============================== UI ==============================
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        store = Store(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply {
            setBackgroundColor(BLUE); setPadding(dp(8), dp(8), dp(8), dp(8)); gravity = Gravity.CENTER_VERTICAL
        }
        status = TextView(this).apply { text = "…"; setTextColor(Color.WHITE); setPadding(0, 0, dp(8), 0); setOnClickListener { showEngineInfo() } }
        urlBar = EditText(this).apply {
            setBackgroundColor(Color.WHITE); setSingleLine(); setPadding(dp(12), dp(8), dp(12), dp(8))
            hint = "Nhập địa chỉ hoặc tìm kiếm"; imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        top.addView(status)
        top.addView(urlBar, LinearLayout.LayoutParams(0, -2, 1f))

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; visibility = View.GONE }

        // Thanh tìm trong trang
        findBar = LinearLayout(this).apply { visibility = View.GONE; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
        findInput = EditText(this).apply { hint = "Tìm trong trang"; setSingleLine() }
        findInput.doAfterTextChanged { cur?.web?.findAllAsync(it?.toString() ?: "") }
        findBar.addView(findInput, LinearLayout.LayoutParams(0, -2, 1f))
        findBar.addView(barBtn("▲") { cur?.web?.findNext(false) })
        findBar.addView(barBtn("▼") { cur?.web?.findNext(true) })
        findBar.addView(barBtn("✕") { closeFind() })

        container = FrameLayout(this)

        val bottom = LinearLayout(this).apply { setBackgroundColor(Color.parseColor("#EEF3FA")) }
        starBtn = barBtn("☆") { toggleBookmark() }
        tabBtn = barBtn("1") { showTabs() }
        listOf(
            barBtn("◀") { cur?.web?.let { if (it.canGoBack()) it.goBack() } },
            barBtn("▶") { cur?.web?.let { if (it.canGoForward()) it.goForward() } },
            barBtn("⟳") { cur?.web?.reload() },
            starBtn, tabBtn,
            barBtn("⋮") { showMenu(it) }
        ).forEach { bottom.addView(it, LinearLayout.LayoutParams(0, dp(48), 1f)) }

        root.addView(top)
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(3)))
        root.addView(findBar)
        root.addView(container, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(bottom)
        setContentView(root)

        startEngine()
    }

    private fun barBtn(t: String, onClick: (View) -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = t; setOnClickListener(onClick) }

    // ============================== Tab ==============================
    @SuppressLint("SetJavaScriptEnabled")
    private fun newTab(url: String?): Tab {
        val tab = Tab(WebView(this))
        val w = tab.web
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(true)
            builtInZoomControls = true; displayZoomControls = false
        }
        applyDesktop(w)

        w.webViewClient = object : WebViewClient() {
            // Chỉ chấp nhận cert do CA cục bộ của engine ký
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
                tab.url = u
                if (tab === cur) { urlBar.setText(u); updateStar() }
            }
            override fun onPageFinished(v: WebView, u: String) {
                tab.url = u; tab.title = v.title ?: u
                store.addHistory(tab.title, u)
                if (tab === cur) { urlBar.setText(u); updateStar() }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                if (tab !== cur) return
                progress.progress = p
                progress.visibility = if (p >= 100) View.GONE else View.VISIBLE
            }
            override fun onReceivedTitle(v: WebView, t: String?) { tab.title = t ?: "" }
            override fun onCreateWindow(v: WebView, dialog: Boolean, user: Boolean, msg: Message): Boolean {
                val t = newTab(null)
                (msg.obj as WebView.WebViewTransport).webView = t.web
                msg.sendToTarget()
                return true
            }
            override fun onCloseWindow(v: WebView) { closeTab(tab) }
            override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try { fileLauncher.launch(p.createIntent()); true } catch (e: Exception) { fileCb = null; false }
            }
        }
        w.setDownloadListener { u, ua, cd, mime, _ -> download(u, ua, cd, mime) }

        tabs.add(tab)
        select(tab)
        url?.let { w.loadUrl(it) }
        return tab
    }

    private fun select(tab: Tab) {
        cur = tab
        closeFind()
        container.removeAllViews()
        (tab.web.parent as? android.view.ViewGroup)?.removeView(tab.web)
        container.addView(tab.web, FrameLayout.LayoutParams(-1, -1))
        urlBar.setText(tab.url)
        progress.visibility = View.GONE
        tabBtn.text = tabs.size.toString()
        updateStar()
    }

    private fun closeTab(tab: Tab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tabs.removeAt(i)
        (tab.web.parent as? android.view.ViewGroup)?.removeView(tab.web)
        tab.web.destroy()
        if (tabs.isEmpty()) newTab(store.home)
        else if (tab === cur) select(tabs[minOf(i, tabs.lastIndex)])
        else tabBtn.text = tabs.size.toString()
    }

    private fun applyDesktop(w: WebView) {
        val d = store.desktop
        w.settings.userAgentString = if (d) DESKTOP_UA else null
        w.settings.useWideViewPort = d
        w.settings.loadWithOverviewMode = d
    }

    // ============================== Điều hướng ==============================
    private fun normalize(t: String): String {
        val s = t.trim()
        return when {
            s.startsWith("http://") || s.startsWith("https://") -> s
            s.contains(".") && !s.contains(" ") -> "https://$s"
            else -> "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(s, "UTF-8")
        }
    }

    private fun go(input: String) {
        if (!ready || input.isBlank()) return
        val u = normalize(input)
        (cur ?: newTab(null)).web.loadUrl(u)
    }

    // ============================== Bookmark / lịch sử ==============================
    private fun updateStar() {
        starBtn.text = if (cur?.url?.let { store.isBookmarked(it) } == true) "★" else "☆"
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

    private fun showTabs() {
        val l = tabs.toList()
        showList("Tab (giữ để đóng)", l.map { (it.title.ifBlank { "Tab mới" }) + "\n" + it.url }, "",
            { select(l[it]) }, { closeTab(l[it]) },
            "+ Tab mới" to { newTab(store.home) })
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

    // ============================== Menu ==============================
    private fun showMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "Tab mới")
        m.menu.add(0, 2, 0, "Bookmark")
        m.menu.add(0, 3, 0, "Lịch sử")
        m.menu.add(0, 4, 0, "Tìm trong trang")
        m.menu.add(0, 5, 0, "Trang desktop").apply { isCheckable = true; isChecked = store.desktop }
        m.menu.add(0, 6, 0, "Chia sẻ")
        m.menu.add(0, 7, 0, "Trang chủ")
        m.menu.add(0, 8, 0, "Cài đặt")
        m.menu.add(0, 9, 0, "Xóa dữ liệu duyệt web")
        m.menu.add(0, 10, 0, "Thông tin engine")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> newTab(store.home)
                2 -> showBookmarks()
                3 -> showHistory()
                4 -> { findBar.visibility = View.VISIBLE; findInput.requestFocus() }
                5 -> { store.desktop = !store.desktop; tabs.forEach { t -> applyDesktop(t.web) }; cur?.web?.reload() }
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
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); setSingleLine() }.also { box.addView(it) }
        val worker = field("Worker hostname", store.workerHost)
        val ip = field("IP ép cố định", store.forcedIp)
        val home = field("Trang chủ", store.home)
        AlertDialog.Builder(this).setTitle("Cài đặt").setView(box)
            .setPositiveButton("Lưu") { _, _ ->
                val changed = worker.text.toString().trim() != store.workerHost || ip.text.toString().trim() != store.forcedIp
                store.workerHost = worker.text.toString().trim()
                store.forcedIp = ip.text.toString().trim()
                store.home = normalize(home.text.toString())
                if (changed) startEngine()
            }.setNegativeButton("Hủy", null).show()
    }

    /** Android WebView chính là Chromium. */
    private fun showEngineInfo() {
        val pkg = WebViewCompat.getCurrentWebViewPackage(this)
        val cr = Regex("Chrome/([\\d.]+)").find(WebSettings.getDefaultUserAgent(this))?.groupValues?.get(1)
        val msg = "Engine: " + (if (cr != null) "Chromium $cr" else "không xác định (không phải Chromium?)") +
            "\nWebView provider: ${pkg?.packageName} ${pkg?.versionName}" +
            "\nProxy: 127.0.0.1:$proxyPort (VNPT engine)\nWorker: ${store.workerHost} → ${store.forcedIp} (ECH)\n\n" +
            "Đổi Chromium: Cài đặt > Tùy chọn nhà phát triển > Triển khai WebView."
        AlertDialog.Builder(this).setTitle("VNPT Serverless Browser").setMessage(msg).setPositiveButton("OK", null).show()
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
                        if (tabs.isEmpty()) newTab(intent?.dataString ?: store.home) else cur?.web?.reload()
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
        toast("Đang tải $name")
        Executors.newSingleThreadExecutor().execute {
            try {
                val conn = URL(u).openConnection(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort))) as HttpURLConnection
                if (conn is HttpsURLConnection) conn.sslSocketFactory = trustOurCa()
                ua?.let { conn.setRequestProperty("User-Agent", it) }
                CookieManager.getInstance().getCookie(u)?.let { conn.setRequestProperty("Cookie", it) }
                conn.connectTimeout = 20000
                if (conn.responseCode !in 200..299) throw Exception("HTTP ${conn.responseCode}")
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                        put(MediaStore.MediaColumns.MIME_TYPE, mime ?: "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                    contentResolver.openOutputStream(uri)!!.use { o -> conn.inputStream.use { it.copyTo(o) } }
                } else {
                    val f = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), name)
                    f.outputStream().use { o -> conn.inputStream.use { it.copyTo(o) } }
                }
                runOnUiThread { toast("Đã tải xong: $name") }
            } catch (e: Exception) { runOnUiThread { toast("Tải thất bại: ${e.message}") } }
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
