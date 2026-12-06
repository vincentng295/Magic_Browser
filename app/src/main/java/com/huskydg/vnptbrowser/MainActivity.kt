package com.huskydg.vnptbrowser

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
import java.security.cert.X509Certificate
import android.net.http.SslCertificate
import android.net.http.SslError
import java.security.cert.CertificateFactory
import android.content.Intent
import android.webkit.*
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private val BLUE = Color.parseColor("#0055A5")
    // Cấu hình mặc định (nên đưa vào Settings)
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
            // URL hiển thị luôn là URL thật (example.com) vì WebView không biết Worker
            override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                if (caCert != null && signedByOurCa(e.certificate)) h.proceed() else h.cancel()
            }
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
                val port = Engine.start(filesDir.absolutePath, workerHost, forcedIp, 0).toInt()
                val pem = Engine.caCertPEM()
                caCert = parseCa(pem)
                val err = Engine.probe()
                runOnUiThread {
                    if (err.isNotEmpty()) { status.text = "⚠ ECH"; showError(err); return@runOnUiThread }
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        status.text = "⚠"; showError("WebView không hỗ trợ PROXY_OVERRIDE"); return@runOnUiThread
                    }
                    val cfg = ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build() // không có DIRECT: fail-closed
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

    // ---- Tin CA cục bộ ngay trong app, không cần cài vào hệ thống ----
    @Volatile private var caCert: X509Certificate? = null

    private fun parseCa(pem: String): X509Certificate =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(pem.toByteArray())) as X509Certificate

    private fun x509(c: SslCertificate): X509Certificate? = try {
        if (Build.VERSION.SDK_INT >= 29) c.x509Certificate
        else SslCertificate.saveState(c).getByteArray("x509-certificate")?.let {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(it)) as X509Certificate
        }
    } catch (e: Exception) { null }

    /** Chỉ chấp nhận cert do CA của chính engine này ký; mọi lỗi SSL khác vẫn bị chặn. */
    private fun signedByOurCa(c: SslCertificate): Boolean = try {
        val leaf = x509(c)!!
        leaf.checkValidity()
        leaf.verify(caCert!!.publicKey)
        true
    } catch (e: Exception) { false }

    override fun onResume() {
        super.onResume()
        // Sau khi cài CA xong quay lại app, tải lại
        if (ready && web.url == null) go("https://example.com")
    }

    @Deprecated("") override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
    override fun onDestroy() { Engine.stop(); super.onDestroy() }
}
