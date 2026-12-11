package com.huskydg.vnptbrowser

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Passwords of user profiles: only a salted PBKDF2 hash is stored and there is no recovery.
 * This is an in-app lock. It does not encrypt the profile's data (WebView offers no way to).
 */
object ProfileLock {
    private const val ITERATIONS = 120_000
    private const val RELOCK_MS = 60_000L

    /** The locked profile whose password was entered in this process, until the app has been away for a while. */
    private var unlocked: String? = null
    private var leftAt = 0L
    /** The startup picker has been answered in this process. */
    var picked = false

    private fun sp(ctx: Context) = ctx.getSharedPreferences("profile_lock", Context.MODE_PRIVATE)
    private fun tries(ctx: Context) =
        ctx.getSharedPreferences(if (SecondWindow.active) "profile_tries_w2" else "profile_tries", Context.MODE_PRIVATE)
    fun showOnStartup(ctx: Context) = sp(ctx).getBoolean("on_startup", true)
    fun setShowOnStartup(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("on_startup", on).apply() }

    fun hasPassword(ctx: Context, id: String) = sp(ctx).contains("hash_$id")
    fun isOpen(ctx: Context, id: String) = !hasPassword(ctx, id) || unlocked == id
    fun opened(id: String) { unlocked = id; picked = true; leftAt = 0L }

    fun left() { leftAt = SystemClock.elapsedRealtime() }
    fun back() {
        if (leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > RELOCK_MS) unlocked = null
        leftAt = 0L
    }

    private fun hash(password: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)).encoded

    private fun enc(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun dec(s: String) = Base64.decode(s, Base64.NO_WRAP)

    fun setPassword(ctx: Context, id: String, password: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        sp(ctx).edit().putString("salt_$id", enc(salt)).putString("hash_$id", enc(hash(password, salt))).apply()
    }

    /** Removes the password and its failure counter (also used when the profile is deleted). */
    fun clear(ctx: Context, id: String) {
        sp(ctx).edit().remove("salt_$id").remove("hash_$id").apply()
        tries(ctx).edit().remove("fails_$id").remove("until_$id").apply()
    }

    /** Seconds to wait before another attempt is allowed (after 5 wrong passwords in a row). */
    fun waitSeconds(ctx: Context, id: String) =
        ((tries(ctx).getLong("until_$id", 0L) - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)

    fun check(ctx: Context, id: String, password: String): Boolean {
        val p = sp(ctx)
        if (waitSeconds(ctx, id) > 0) return false
        val salt = p.getString("salt_$id", null) ?: return false
        val ok = MessageDigest.isEqual(hash(password, dec(salt)), dec(p.getString("hash_$id", "")!!))
        val t = tries(ctx)
        if (ok) t.edit().remove("fails_$id").remove("until_$id").apply()
        else {
            val fails = t.getInt("fails_$id", 0) + 1
            val e = t.edit().putInt("fails_$id", fails)
            if (fails >= 5) e.putLong("until_$id", System.currentTimeMillis() + 30_000L * (fails - 4).coerceAtMost(20))
            e.apply()
        }
        return ok
    }
}
