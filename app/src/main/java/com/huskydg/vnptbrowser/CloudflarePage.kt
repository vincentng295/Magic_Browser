package com.huskydg.vnptbrowser

import android.text.InputType
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.security.SecureRandom
import java.util.concurrent.Executors
import com.google.android.material.R as MR

/**
 * Sets up the user's own server: sign in with a Cloudflare API token, deploy worker.js, then use it in Compat or
 * Blind mode. "Direct" leaves without a server.
 *
 * [onDeployed] gets the new Worker's host, its secret and the chosen mode (0 = Compat, 1 = Blind); it is called
 * even if this page is gone by then, so a finished deploy is never lost.
 */
class CloudflarePage(
    private val ui: Ui,
    private val login: CfLogin,
    mode: Int,
    private val currentHost: String,
    private val currentSecret: String,
    private val openTokenPage: () -> Unit,
    private val onDeployed: (host: String, secret: String, mode: Int) -> Unit,
    private val onDirect: () -> Unit,
    private val onSignOut: () -> Unit,
    private val onClose: () -> Unit,
) : Page {
    private val ctx = ui.ctx
    private val pal = ui.pal
    private val io = Executors.newSingleThreadExecutor()
    private var busy = false
    private var gone = false
    private var selMode = if (mode == 1) 1 else 0
    private var token = login.token()
    private var accounts: List<CloudflareClient.Account> = emptyList()
    private var account: CloudflareClient.Account? =
        login.accountId.takeIf { token != null && it.isNotEmpty() }?.let { CloudflareClient.Account(it, login.accountName) }
    /** null = not checked yet, "" = the account has none. */
    private var subdomain: String? = null

    private val body = column()
    private val status = ui.tv("", 14f, pal.onSurfaceVariant).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
    private val bar = LinearProgressIndicator(ctx).apply { isIndeterminate = true; visibility = View.GONE }

    override val view: View = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.surface); isClickable = true
        addView(ui.header(ctx.getString(R.string.cf_title), { if (!busy) onClose() }, emptyList()))
        addView(ScrollView(ctx).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    init {
        render()
        account?.let { loadSubdomain(it) }
    }

    override fun onBack() = busy // don't leave in the middle of a deploy
    override fun dispose() { gone = true; io.shutdown() }

    // ---------------------------------------------------------------- layout
    private fun column() = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(20), 0, ui.dp(20), ui.dp(24)) }

    private fun note(res: Int) = ui.tv(ctx.getString(res), 14f, pal.onSurfaceVariant).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }

    private fun button(res: Int, outlined: Boolean = false, action: () -> Unit) =
        (if (outlined) MaterialButton(ctx, null, MR.attr.materialButtonOutlinedStyle) else MaterialButton(ctx)).apply {
            setText(res); isAllCaps = false; setOnClickListener { if (!busy) action() }
        }

    private fun field(parent: LinearLayout, hint: Int, value: String, type: Int = InputType.TYPE_CLASS_TEXT): TextInputEditText {
        val til = TextInputLayout(ctx, null, MR.attr.textInputOutlinedStyle).apply { this.hint = ctx.getString(hint) }
        val et = TextInputEditText(til.context).apply {
            setSingleLine(); inputType = type or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; setText(value)
        }
        til.addView(et)
        parent.addView(til, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        return et
    }

    private fun render() {
        body.removeAllViews()
        body.addView(note(R.string.cf_intro))
        val signedIn = account
        if (signedIn == null) renderSignIn() else renderDeploy(signedIn)
        (bar.parent as? LinearLayout)?.removeView(bar)
        (status.parent as? LinearLayout)?.removeView(status)
        body.addView(bar, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(12) })
        body.addView(status)
        body.addView(button(R.string.cf_direct, outlined = true) { onDirect() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
    }

    private fun renderSignIn() {
        body.addView(note(R.string.cf_token_help))
        body.addView(button(R.string.cf_guide, outlined = true) { showGuide() })
        body.addView(button(R.string.cf_open_token, outlined = true) { openTokenPage() })
        val input = field(body, R.string.cf_token, "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        body.addView(button(R.string.cf_sign_in) {
            val t = input.text.toString().trim()
            if (t.isEmpty()) return@button
            ui.hideKeyboard(input)
            task(R.string.cf_checking, { CloudflareClient(t).accounts() }) { list ->
                if (list.isEmpty()) { say(ctx.getString(R.string.cf_no_account), true); return@task }
                token = t; accounts = list
                if (list.size == 1) choose(list[0]) else { render(); chooseDialog() }
            }
        })
        if (accounts.size > 1) body.addView(button(R.string.cf_choose_account, outlined = true) { chooseDialog() })
    }

    private fun chooseDialog() {
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.cf_choose_account)
            .setItems(accounts.map { it.name }.toTypedArray()) { _, i -> choose(accounts[i]) }.show()
    }

    private fun choose(a: CloudflareClient.Account) {
        login.signIn(token ?: return, a)
        account = a; subdomain = null
        render(); loadSubdomain(a)
    }

    private fun loadSubdomain(a: CloudflareClient.Account) {
        val t = token ?: return
        task(R.string.cf_checking, { CloudflareClient(t).subdomain(a.id).orEmpty() }) { subdomain = it; render() }
    }

    private fun renderDeploy(a: CloudflareClient.Account) {
        val card = LinearLayout(ctx).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            background = ui.shape(pal.surfaceContainer, 16); setPadding(ui.dp(16), ui.dp(8), ui.dp(8), ui.dp(8))
        }
        card.addView(ui.tv(ctx.getString(R.string.cf_signed_in, a.name), 14f, pal.onSurface), LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(button(R.string.cf_sign_out, outlined = true) { onSignOut() })
        body.addView(card)

        // Once deployed the hostname is fixed until sign-out: deploying again replaces the same Worker
        val deployed = login.deployedHost.isNotEmpty() && login.deployedHost == currentHost
        if (deployed) body.addView(ui.tv(currentHost, 16f, pal.onSurface, bold = true).apply { setPadding(0, ui.dp(12), 0, 0) })
        val name = field(body, R.string.cf_worker_name, login.workerName)
        name.isEnabled = !deployed
        body.addView(note(if (deployed) R.string.cf_locked else R.string.cf_worker_name_help))
        val sub = if (subdomain == "") field(body, R.string.cf_subdomain, "") else null

        val modes = RadioGroup(ctx)
        listOf(R.string.mode_compat_info, R.string.mode_blind_info).forEachIndexed { i, res ->
            modes.addView(RadioButton(ctx).apply {
                id = View.generateViewId(); setText(res); textSize = 14f; setTextColor(pal.onSurface)
                isChecked = i == selMode; setPadding(ui.dp(8), ui.dp(8), 0, ui.dp(8))
                setOnClickListener { selMode = i }
            })
        }
        body.addView(modes)
        val proxy = field(body, R.string.cf_proxyip, login.proxyIp)
        body.addView(note(R.string.cf_proxyip_help))

        val deploy = button(if (deployed) R.string.cf_redeploy else R.string.cf_deploy) {
            val worker = name.text.toString().trim().lowercase()
            val prefix = sub?.text?.toString()?.trim()?.lowercase()
            val proxyIp = proxy.text.toString().trim()
            when {
                !LABEL.matches(worker) -> say(ctx.getString(R.string.cf_bad_name), true)
                prefix != null && !LABEL.matches(prefix) -> say(ctx.getString(R.string.cf_bad_subdomain), true)
                else -> { ui.hideKeyboard(name); deploy(a, worker, prefix, proxyIp) }
            }
        }
        deploy.isEnabled = subdomain != null
        body.addView(deploy, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.dp(8) })
        if (subdomain == null) body.addView(button(R.string.retry, outlined = true) { loadSubdomain(a) })
    }

    // ---------------------------------------------------------------- work
    private fun say(text: String, error: Boolean = false) {
        status.text = text; status.setTextColor(if (error) pal.error else pal.onSurfaceVariant)
    }

    private fun setBusy(on: Boolean) { busy = on; bar.visibility = if (on) View.VISIBLE else View.GONE }

    private fun <T> task(message: Int, work: () -> T, done: (T) -> Unit) {
        if (busy) return
        setBusy(true); say(ctx.getString(message))
        io.execute {
            val r = runCatching(work)
            view.post {
                if (gone) return@post
                setBusy(false); say("")
                r.onSuccess(done).onFailure { say(it.message ?: ctx.getString(R.string.err_generic), true) }
            }
        }
    }

    private fun deploy(a: CloudflareClient.Account, worker: String, prefix: String?, proxyIp: String) {
        val t = token ?: return
        val source = ctx.assets.open("worker.js").bufferedReader().use { it.readText() }
        login.workerName = worker; login.proxyIp = proxyIp
        val wanted = selMode
        setBusy(true); say(ctx.getString(R.string.cf_deploying))
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        io.execute {
            val r = runCatching {
                val client = CloudflareClient(t)
                val domain = client.subdomain(a.id) ?: requireNotNull(prefix) { ctx.getString(R.string.cf_bad_subdomain) }.also { client.createSubdomain(a.id, it) }
                val host = "$worker.$domain.workers.dev"
                // Deploying again over the Worker in use keeps its secret, so other devices stay signed in to it
                val secret = if (host == currentHost && currentSecret.isNotEmpty()) currentSecret else newSecret()
                client.deploy(a.id, worker, source, secret, proxyIp)
                main.post { if (!gone) say(ctx.getString(R.string.cf_waiting)) }
                Triple(host, secret, CloudflareClient.waitUntilReady(host))
            }
            main.post { // not view.post: that is dropped once the page is removed
                setBusy(false)
                r.onSuccess { (host, secret, ready) ->
                    login.deployedHost = host
                    if (!ready) android.widget.Toast.makeText(ctx, ctx.getString(R.string.cf_not_ready, host), android.widget.Toast.LENGTH_LONG).show()
                    onDeployed(host, secret, wanted)
                }.onFailure { say(it.message ?: ctx.getString(R.string.err_generic), true) }
            }
        }
    }

    private fun newSecret() = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Screenshots of creating the API token. */
    private fun showGuide() {
        val col = column()
        val steps = listOf(
            R.string.token_step_1 to R.drawable.token_step_1, R.string.token_step_2 to R.drawable.token_step_2,
            R.string.token_step_3 to R.drawable.token_step_3, R.string.token_step_4 to R.drawable.token_step_4,
            R.string.token_step_5 to R.drawable.token_step_5, R.string.token_step_6 to R.drawable.token_step_6,
            R.string.token_step_7 to R.drawable.token_step_7, R.string.token_step_8 to R.drawable.token_step_8,
        )
        for ((text, image) in steps) {
            col.addView(TextView(ctx).apply { setText(text); textSize = 15f; setTextColor(pal.onSurface); setPadding(0, ui.dp(16), 0, ui.dp(8)) })
            col.addView(ImageView(ctx).apply { setImageResource(image); adjustViewBounds = true }, LinearLayout.LayoutParams(-1, -2))
        }
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.cf_guide).setView(ScrollView(ctx).apply { addView(col) })
            .setPositiveButton(R.string.close, null).show()
    }

    private companion object {
        /** A workers.dev host label. */
        val LABEL = Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")
    }
}
