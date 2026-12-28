package com.huskydg.vnptbrowser

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Cloudflare login of one user profile: each profile signs in and out on its own.
 * The API token is encrypted with a key that never leaves the Android Keystore.
 */
class CfLogin(ctx: Context, private val profileId: String) {
    private val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private fun k(name: String) = "$profileId.$name"

    /** null = signed out (also when the saved value can't be decrypted, e.g. restored on another phone). */
    fun token(): String? = sp.getString(k("token"), null)?.let { decrypt(it) }
    val accountId: String get() = sp.getString(k("account"), "")!!
    val accountName: String get() = sp.getString(k("name"), "")!!
    /** What was typed for the last deploy. */
    var workerName: String
        get() = sp.getString(k("worker"), DEFAULT_WORKER)!!
        set(v) = sp.edit().putString(k("worker"), v).apply()
    var proxyIp: String
        get() = sp.getString(k("proxyip"), "")!!
        set(v) = sp.edit().putString(k("proxyip"), v).apply()

    /** The Worker deployed under this login: while signed in its name can't change. */
    var deployedHost: String
        get() = sp.getString(k("host"), "")!!
        set(v) = sp.edit().putString(k("host"), v).apply()

    fun signIn(token: String, account: CloudflareClient.Account) {
        sp.edit().putString(k("token"), encrypt(token)).putString(k("account"), account.id).putString(k("name"), account.name).apply()
    }

    /** Forgets the token and the account. The deployed Worker keeps working. */
    fun signOut() { sp.edit().remove(k("token")).remove(k("account")).remove(k("name")).remove(k("host")).apply() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun encrypt(s: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun decrypt(s: String): String? = try {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    } catch (e: Exception) { null }

    companion object {
        const val DEFAULT_WORKER = "magic-browser"
        private const val FILE = "cf_login"
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "cf_login"
        private const val TRANSFORM = "AES/GCM/NoPadding"

        fun remove(ctx: Context, profileId: String) {
            val sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            sp.edit().apply { sp.all.keys.filter { it.startsWith("$profileId.") }.forEach { remove(it) } }.apply()
        }
    }
}
