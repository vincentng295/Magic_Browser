package com.huskydg.vnptbrowser

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import engine.Engine
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

private val nextId = AtomicInteger(1)

/** One download (http, blob: or data:). */
class Dl(val name: String) {
    val id = nextId.getAndIncrement()
    private val bytes = AtomicLong()
    var done: Long get() = bytes.get(); set(v) = bytes.set(v)
    fun add(n: Int) { bytes.addAndGet(n.toLong()) }
    @Volatile var total = -1L
    @Volatile var state = 0 // 0 loading, 1 done, 2 error
    @Volatile var cancelled = false
    @Volatile var parts = 1 // parallel connections in use
    val conns: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()
}

/** What an http download needs, captured when it starts so it doesn't depend on the Activity afterwards. */
class DlRequest(
    val url: String, val mime: String?, val userAgent: String?, val cookie: (String) -> String?,
    val proxy: Proxy, val ssl: SSLSocketFactory?, val threads: Int,
)

/** The downloads of this process. They outlive the window that started them ([DownloadService] keeps the process). */
object Downloads {
    private const val MIN_SPLIT = 2L shl 20 // smaller files use one connection
    private const val MIN_PART = 1L shl 20
    private const val RETRIES = 3

    val list = CopyOnWriteArrayList<Dl>()
    private val main = Handler(Looper.getMainLooper())
    fun active() = list.any { it.state == 0 }

    fun add(ctx: Context, d: Dl) {
        list.add(d)
        DownloadService.start(ctx.applicationContext)
    }

    fun cancel(ctx: Context, d: Dl) {
        d.cancelled = true
        list.remove(d)
        Thread { d.conns.forEach { it.disconnect() } }.start() // unblocks pending reads
        DownloadService.clear(ctx.applicationContext, d)
        stopEngineIfUnused()
    }

    /** Success (error == null) or failure: list, toast and notification. Failed ones stay listed until dismissed. */
    fun finish(ctx: Context, d: Dl, error: String?, saved: String? = null, mime: String? = null) {
        val app = ctx.applicationContext
        d.state = if (error == null) 1 else 2
        main.post {
            if (error == null) list.remove(d)
            if (!d.cancelled) {
                val msg = if (error == null) app.getString(R.string.dl_done, d.name) else app.getString(R.string.dl_failed, error)
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                DownloadService.result(app, d, error, saved, mime)
            }
            stopEngineIfUnused()
        }
    }

    /** MainActivity.onDestroy leaves the engine running while something is downloading: stop it after the last one. */
    private fun stopEngineIfUnused() {
        if (active() || MainActivity.alive) return
        try { if (!Engine.vpnActive()) Engine.stop() } catch (_: Throwable) {}
    }

    fun fetch(ctx: Context, d: Dl, r: DlRequest, onSaved: (String) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            var uri: Uri? = null
            var file: File? = null
            try {
                val saved: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, d.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, r.mime?.ifEmpty { null } ?: "application/octet-stream")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val u = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                    uri = u
                    app.contentResolver.openFileDescriptor(u, "rw")!!.use { pfd ->
                        FileOutputStream(pfd.fileDescriptor).channel.use { transfer(d, r, it) }
                    }
                    app.contentResolver.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    saved = u.toString()
                } else {
                    val f = File(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), d.name)
                    file = f
                    RandomAccessFile(f, "rw").use { it.setLength(0); transfer(d, r, it.channel) }
                    saved = Uri.fromFile(f).toString()
                }
                onSaved(saved)
                finish(app, d, null, saved, r.mime)
            } catch (e: Exception) {
                try { uri?.let { app.contentResolver.delete(it, null, null) }; file?.delete() } catch (_: Exception) {}
                finish(app, d, e.message ?: e.javaClass.simpleName)
            }
        }.start()
    }

    private fun open(d: Dl, r: DlRequest, url: String, range: String?, ifRange: String? = null): HttpURLConnection {
        if (d.cancelled) throw IOException("cancelled")
        val c = URL(url).openConnection(r.proxy) as HttpURLConnection
        if (c is HttpsURLConnection && r.ssl != null) c.sslSocketFactory = r.ssl
        r.userAgent?.let { c.setRequestProperty("User-Agent", it) }
        r.cookie(url)?.let { c.setRequestProperty("Cookie", it) }
        FakeIp.headers.forEach { (name, value) -> c.setRequestProperty(name, value) } // Blind mode, else empty
        c.setRequestProperty("Accept-Encoding", "identity") // offsets must be those of the file itself
        range?.let { c.setRequestProperty("Range", it) }
        ifRange?.let { c.setRequestProperty("If-Range", it) }
        c.connectTimeout = 20000
        c.readTimeout = 60000
        d.conns.add(c)
        return c
    }

    /** Start, end and total of "Content-Range: bytes a-b/total". */
    private fun contentRange(c: HttpURLConnection): Triple<Long, Long, Long>? {
        val m = Regex("""bytes (\d+)-(\d+)/(\d+)""").find(c.getHeaderField("Content-Range") ?: return null) ?: return null
        val (a, b, t) = m.destructured
        return Triple(a.toLong(), b.toLong(), t.toLong())
    }

    private fun transfer(d: Dl, r: DlRequest, out: FileChannel) {
        if (r.threads > 1) {
            val c = open(d, r, r.url, "bytes=0-")
            val code = c.responseCode
            val range = if (code == 206) contentRange(c) else null
            if (code == 200) { single(d, c, out); return } // the server ignores Range
            if (range != null && range.first == 0L && range.second == range.third - 1) {
                d.total = range.third
                if (d.total < MIN_SPLIT) { single(d, c, out); return }
                try { parallel(d, r, c, out); return }
                catch (e: Exception) {
                    if (d.cancelled) throw e
                    android.util.Log.w("Downloads", "parallel download failed, retrying with one connection", e)
                }
            } else c.disconnect()
            d.done = 0; d.total = -1; d.parts = 1
            out.truncate(0)
        }
        single(d, open(d, r, r.url, null), out)
    }

    /** Copies [c]'s body into [out] from [start], at most [limit] bytes. */
    private fun copy(d: Dl, c: HttpURLConnection, out: FileChannel, start: Long, limit: Long, stop: () -> Boolean, got: (Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var pos = start
        var left = limit
        val ins = c.inputStream
        while (left > 0) {
            if (d.cancelled || stop()) throw IOException("cancelled")
            val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            val b = ByteBuffer.wrap(buf, 0, n)
            while (b.hasRemaining()) pos += out.write(b, pos)
            left -= n
            d.add(n)
            got(n)
        }
    }

    private fun single(d: Dl, c: HttpURLConnection, out: FileChannel) {
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            if (d.total < 0) d.total = c.contentLengthLong
            copy(d, c, out, 0, Long.MAX_VALUE, { false }) {}
            if (d.total >= 0 && d.done != d.total) throw IOException("incomplete: ${d.done}/${d.total} bytes")
        } finally { d.conns.remove(c) }
    }

    /** Splits the file into ranges, one thread and connection each. [first] (bytes=0-) serves the first range. */
    private fun parallel(d: Dl, r: DlRequest, first: HttpURLConnection, out: FileChannel) {
        val total = d.total
        val n = minOf(r.threads.toLong(), total / MIN_PART).toInt()
        val size = total / n
        val url = first.url.toString() // after redirects
        // If the file changes meanwhile, the server answers 200 instead of 206 and the split download is abandoned
        val validator = first.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") } ?: first.getHeaderField("Last-Modified")
        d.parts = n
        val failure = AtomicReference<Exception?>()
        fun part(i: Int, initial: HttpURLConnection?) {
            var pos = i * size
            val end = if (i == n - 1) total - 1 else pos + size - 1
            var conn = initial
            var tries = 0
            while (pos <= end && failure.get() == null) {
                try {
                    val c = conn ?: open(d, r, url, "bytes=$pos-$end", validator).also {
                        conn = it
                        if (it.responseCode != 206 || contentRange(it)?.first != pos) throw IOException("HTTP ${it.responseCode} for a range request")
                    }
                    copy(d, c, out, pos, end - pos + 1, { failure.get() != null }) { got -> pos += got; tries = 0 }
                    if (pos <= end) throw IOException("connection closed early")
                } catch (e: Exception) {
                    if (d.cancelled || failure.get() != null) break
                    if (++tries > RETRIES) { failure.compareAndSet(null, e); d.conns.forEach { it.disconnect() }; break }
                    conn?.let { it.disconnect(); d.conns.remove(it) }
                    conn = null
                    Thread.sleep(500L * tries) // resumes at pos
                }
            }
            conn?.let { it.disconnect(); d.conns.remove(it) }
        }
        val threads = (1 until n).map { i -> Thread { part(i, null) }.apply { start() } }
        part(0, first)
        threads.forEach { it.join() }
        failure.get()?.let { throw it }
        if (d.cancelled) throw IOException("cancelled")
    }
}
