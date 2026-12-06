package com.huskydg.vnptbrowser

import android.app.Activity
import android.content.*
import android.net.Uri
import android.os.Build
import org.json.JSONObject

/**
 * Minimal client of the Magic V2Ray connect API (https://github.com/vincentng295/Magic_V2Ray, docs/API.md).
 * VPN Mode sends one CONNECT whose node is this app's own SOCKS5 inbound (see engine/socks.go).
 */
object MagicV2Ray {
    const val PKG = "com.huskydg.magicv2ray"
    const val ACTION_CONNECT = "$PKG.action.CONNECT"
    const val ACTION_DISCONNECT = "$PKG.action.DISCONNECT"
    const val EVENT_STATE_CHANGED = "$PKG.event.STATE_CHANGED"
    private val PROVIDER: Uri = Uri.parse("content://$PKG.api")

    /** Temporary session settings: hijack DNS with FakeDNS, sniff on, route-only off (the SOCKS5 inbound then gets domain names). */
    const val VPN_OVERRIDES = """{"traffic":{"hijackDns":true,"fakeDnsLocal":true,"sniffing":true,"routeOnly":false}}"""

    fun installed(c: Context) = try { c.packageManager.getPackageInfo(PKG, 0); true } catch (e: Exception) { false }

    /** Asks the read-only provider for the state. BLOCKS: background thread only. */
    class Info(val api: Boolean, val connected: Boolean, val sessionActive: Boolean, val apiLevel: Int)

    fun info(c: Context): Info? = try {
        val b = c.contentResolver.call(PROVIDER, "getInfo", null, null)
        val j = JSONObject(b?.getString("json") ?: "{}")
        val st = j.optJSONObject("state")
        Info(true, st?.optBoolean("connected") ?: false, st?.optJSONObject("session")?.optBoolean("active") ?: false,
            j.optJSONObject("api")?.optInt("level") ?: 0)
    } catch (e: Exception) { null }

    /** CONNECT through [uri]. Magic V2Ray asks the user to confirm. Our own package is kept out of the VPN (no traffic loop). */
    fun connect(a: Activity, uri: String, name: String, overrides: String): Boolean = try {
        a.startActivity(Intent(ACTION_CONNECT).setPackage(PKG)
            .putExtra("uri", uri).putExtra("name", name)
            .putExtra("exclude", arrayOf(a.packageName)).putExtra("overrides", overrides))
        true
    } catch (e: ActivityNotFoundException) { false }

    fun disconnect(a: Activity): Boolean = try {
        a.startActivity(Intent(ACTION_DISCONNECT).setPackage(PKG)); true
    } catch (e: ActivityNotFoundException) { false }

    /** Receives the "connected / disconnected" broadcast (the sender is another app, so the receiver is exported). */
    fun listen(c: Context, onState: (connected: Boolean, reason: String) -> Unit): BroadcastReceiver {
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) {
                if (i.action == EVENT_STATE_CHANGED) onState(i.getBooleanExtra("connected", false), i.getStringExtra("reason") ?: "")
            }
        }
        val f = IntentFilter(EVENT_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(r, f, Context.RECEIVER_EXPORTED) else c.registerReceiver(r, f)
        return r
    }
}
