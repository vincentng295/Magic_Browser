package vn.vnpt.serverlessbrowser

import android.annotation.SuppressLint
import android.content.ContentValues
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import engine.Engine
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import android.content.Intent
import android.webkit.*
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val BLUE = Color.parseColor("#0055A5")
    // Default configuration (should be moved into Settings)
    private val workerHost = "http-proxy.thevi917.workers.dev"
    private val forcedIp = "172.67.168.158"

    private lateinit var web: WebView
    private lateinit var url: EditText
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private var ready = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply {
            setBackgroundColor(BLUE); setPadding(16, 16, 16, 16); gravity = Gravity.CENTER_VERTICAL
        }
        status = TextView(this).apply { text = "…"; setTextColor(Color.WHITE); setPadding(0, 0, 12, 0) }
        url = EditText(this).apply {
            setBackgroundColor(Color.WHITE); setSingleLine(); setPadding(24, 16, 24, 16)
            hint = "Nhập địa chỉ hoặc tìm kiếm"; imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        top.addView(status)
        top.addView(url, LinearLayout.LayoutParams(0, -2, 1f))
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        web = WebView(this)
        root.addView(top); root.addView(bar, LinearLayout.LayoutParams(-1, 8)); root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        web.webViewClient = object : WebViewClient() {
            // The displayed URL is always the real URL (example.com) because WebView doesn't know about the Worker
            override fun onPageStarted(v: WebView, u: String, f: android.graphics.Bitmap?) { url.setText(u) }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) { bar.progress = p; bar.visibility = if (p == 100) android.view.View.GONE else android.view.View.VISIBLE }
        }
        startEngine()
    }

    private fun startEngine() {
        status.text = "⏳"
        Executors.newSingleThreadExecutor().execute {
            try {
                val port = Engine.start(filesDir.absolutePath, workerHost, forcedIp, 0, 0, "").toInt()
                val pem = Engine.caCertPEM()
                runOnUiThread { ensureCa(pem) }
                val err = Engine.probe()
                runOnUiThread {
                    if (err.isNotEmpty()) { status.text = "⚠ ECH"; showError(err); return@runOnUiThread }
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        status.text = "⚠"; showError("WebView không hỗ trợ PROXY_OVERRIDE"); return@runOnUiThread
                    }
                    val cfg = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build() // no DIRECT rule: fail-closed
                    ProxyController.getInstance().setProxyOverride(cfg, { it.run() }) {
                        status.text = "🔒 ECH"; ready = true
                        intent?.dataString?.let { go(it) } ?: go("https://example.com")
                    }
                }
            } catch (e: Exception) { runOnUiThread { status.text = "⚠"; showError(e.message ?: "lỗi") } }
        }
    }

    private fun go(input: String) {
        if (!ready) return
        val t = input.trim()
        val u = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains(".") && !t.contains(" ") -> "https://$t"
            else -> "https://duckduckgo.com/?q=" + java.net.URLEncoder.encode(t, "UTF-8")
        }
        web.loadUrl(u)
    }

    private fun showError(m: String) {
        AlertDialog.Builder(this).setTitle("Bị chặn (fail-closed)").setMessage(m)
            .setPositiveButton("Thử lại") { _, _ -> startEngine() }.show()
    }

    // ---- Install CA ----
    private fun caInstalled(pem: String): Boolean = try {
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray()))
        val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        ks.aliases().toList().any { ks.getCertificate(it)?.encoded?.contentEquals(cert.encoded) == true }
    } catch (e: Exception) { false }

    private fun ensureCa(pem: String) {
        if (caInstalled(pem)) return
        AlertDialog.Builder(this).setTitle("Cài chứng chỉ Magic Browser")
            .setMessage("Để giữ nguyên địa chỉ gốc (https://example.com) cho mọi trang, trình duyệt cần cài CA cục bộ.\n\n" +
                "Khóa riêng nằm trong máy, không rời thiết bị.\n\nBấm Tiếp tục: file magic-ca.crt được lưu vào Downloads, " +
                "rồi vào Cài đặt > Bảo mật > Mã hóa & thông tin xác thực > Cài chứng chỉ > Chứng chỉ CA.")
            .setCancelable(false)
            .setPositiveButton("Tiếp tục") { _, _ ->
                saveToDownloads(pem)
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }.show()
    }

    private fun saveToDownloads(pem: String) {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "magic-ca.crt")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/x-x509-ca-cert")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Download")
        }
        val uri = contentResolver.insert(
            if (Build.VERSION.SDK_INT >= 29) MediaStore.Downloads.EXTERNAL_CONTENT_URI else MediaStore.Files.getContentUri("external"), v) ?: return
        contentResolver.openOutputStream(uri)?.use { it.write(pem.toByteArray()) }
        Toast.makeText(this, "Đã lưu Downloads/magic-ca.crt", Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()
        // After installing the CA and returning to the app, reload
        if (ready && web.url == null) go("https://example.com")
    }

    @Deprecated("") override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
    override fun onDestroy() { Engine.stop(); super.onDestroy() }
}
