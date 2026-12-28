package com.huskydg.vnptbrowser

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The part of the Cloudflare REST API needed to deploy worker.js into the user's own account.
 * The token goes to api.cloudflare.com only. Every call BLOCKS: background thread only.
 */
class CloudflareClient(private val token: String) {

    class Account(val id: String, val name: String)

    class ApiException(val status: Int, message: String) : IOException(message)

    private fun call(method: String, path: String, body: ByteArray? = null, type: String = "application/json"): JSONObject {
        val c = URL(BASE + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000; c.readTimeout = 30_000
            c.instanceFollowRedirects = false // never carry the token anywhere else
            c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
            if (!json.optBoolean("success")) {
                throw ApiException(status, json.optJSONArray("errors")?.optJSONObject(0)?.optString("message") ?: "HTTP $status")
            }
            return json
        } finally { c.disconnect() }
    }

    fun accounts(): List<Account> {
        val a = call("GET", "/accounts?per_page=50").getJSONArray("result")
        return List(a.length()) { val o = a.getJSONObject(it); Account(o.getString("id"), o.optString("name", o.getString("id"))) }
    }

    /** The account's *.workers.dev subdomain, or null if it never claimed one. */
    fun subdomain(accountId: String): String? = try {
        call("GET", "/accounts/$accountId/workers/subdomain").optJSONObject("result")?.optString("subdomain")?.takeIf { it.isNotEmpty() }
    } catch (e: ApiException) {
        if (e.status in 400..499 && e.status !in listOf(401, 403, 429)) null else throw e
    }

    fun createSubdomain(accountId: String, name: String) {
        call("PUT", "/accounts/$accountId/workers/subdomain", JSONObject().put("subdomain", name).toString().toByteArray())
    }

    /** Uploads [source] as the module Worker [name] (replacing one with the same name) and turns on its workers.dev route. */
    fun deploy(accountId: String, name: String, source: String, secret: String, proxyIp: String) {
        val bindings = JSONArray().put(JSONObject().put("type", "secret_text").put("name", "SECRET").put("text", secret))
        if (proxyIp.isNotEmpty()) bindings.put(JSONObject().put("type", "plain_text").put("name", "PROXYIP").put("text", proxyIp))
        val meta = JSONObject().put("main_module", "worker.js").put("compatibility_date", "2025-06-01").put("bindings", bindings)
        val boundary = "----magic" + java.util.UUID.randomUUID()
        val body = "--$boundary\r\nContent-Disposition: form-data; name=\"metadata\"\r\nContent-Type: application/json\r\n\r\n$meta\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"worker.js\"; filename=\"worker.js\"\r\n" +
            "Content-Type: application/javascript+module\r\n\r\n$source\r\n--$boundary--\r\n"
        call("PUT", "/accounts/$accountId/workers/scripts/$name", body.toByteArray(), "multipart/form-data; boundary=$boundary")
        call("POST", "/accounts/$accountId/workers/scripts/$name/subdomain", "{\"enabled\":true}".toByteArray())
    }

    companion object {
        private const val BASE = "https://api.cloudflare.com/client/v4"

        /** Polls /_health until the new Worker answers (DNS and TLS of a new name take a while). No token is sent. */
        fun waitUntilReady(host: String, timeoutMs: Long = 90_000): Boolean {
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                try {
                    val c = URL("https://$host/_health").openConnection() as HttpURLConnection
                    try {
                        c.connectTimeout = 8_000; c.readTimeout = 8_000; c.useCaches = false
                        if (c.responseCode == 200 && JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optBoolean("ok")) return true
                    } finally { c.disconnect() }
                } catch (e: Exception) { }
                if (System.currentTimeMillis() >= end) return false
                Thread.sleep(3_000)
            }
        }
    }
}
