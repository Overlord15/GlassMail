package com.glassmail

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection

/** Browser sign-in (authorization code + PKCE). Paste your own client IDs below. */
object OAuth {
    private const val GOOGLE_CLIENT_ID = "1035742178361-n10d0c0omf6acdslqc4k6c1hbv9j4k86.apps.googleusercontent.com"
    private const val MICROSOFT_CLIENT_ID = ""
    private const val REDIRECT = "com.glassmail:/oauth2redirect"

    private class Provider(val clientId: String, val auth: String, val token: String, val scope: String)

    private fun provider(id: String) = when (id) {
        "google" -> Provider(
        GOOGLE_CLIENT_ID, "https://accounts.google.com/o/oauth2/v2/auth", "https://oauth2.googleapis.com/token", "https://mail.google.com/",
        )
        "microsoft" -> Provider(
        MICROSOFT_CLIENT_ID, "https://login.microsoftonline.com/common/oauth2/v2.0/authorize",
        "https://login.microsoftonline.com/common/oauth2/v2.0/token",
        "offline_access https://outlook.office.com/IMAP.AccessAsUser.All https://outlook.office.com/SMTP.Send",
        )
        else -> error("Unknown sign-in provider.")
    }

    fun providerFor(s: Servers) = when {
        s.inHost.endsWith(".gmail.com") || s.inHost.endsWith(".googlemail.com") -> "google"
        s.inHost.endsWith(".office365.com") || s.inHost.endsWith(".outlook.com") -> "microsoft"
        else -> null
    }

    fun configured(id: String) = provider(id).clientId.isNotEmpty()

    private fun random() = ByteArray(32).also { SecureRandom().nextBytes(it) }.url()
    private fun ByteArray.url() = Base64.encodeToString(this, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    fun start(context: Context, vault: Vault, id: String, account: MailAccount) {
        val p = provider(id)
        val verifier = random()
        val state = random()
        // kept encrypted so sign-in survives the app being closed while the browser is open
        vault.put("pending", account.json().put("auth", id).put("verifier", verifier).put("state", state).put("expires", System.currentTimeMillis() + 600_000).toString())
        val uri = Uri.parse(p.auth).buildUpon()
            .appendQueryParameter("client_id", p.clientId).appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("response_type", "code").appendQueryParameter("scope", p.scope)
            .appendQueryParameter("state", state).appendQueryParameter("login_hint", account.email)
            .appendQueryParameter("code_challenge", MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()).url())
            .appendQueryParameter("code_challenge_method", "S256").build()
            .let { if (id == "google") it.buildUpon().appendQueryParameter("access_type", "offline").appendQueryParameter("prompt", "consent").build() else it }
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
    }

    private fun post(url: String, form: Map<String, String>): JSONObject {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 15000; c.readTimeout = 15000
        val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        c.outputStream.use { it.write(body.toByteArray()) }
        if (c.responseCode != 200) {
            val reason = runCatching { JSONObject(c.errorStream.bufferedReader().use { it.readText() }).getString("error") }.getOrDefault("HTTP ${c.responseCode}")
            error(if (reason == "invalid_grant") "Your sign-in expired. Remove the account and sign in again." else "Sign-in failed: $reason")
        }
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }

    /** Returns the account holding its refresh token, plus a first access token. Null if the redirect isn't ours. */
    fun finish(vault: Vault, uri: Uri): Pair<MailAccount, String>? {
        val pending = JSONObject(vault.get("pending") ?: return null)
        if (uri.scheme != "com.glassmail" || uri.path != "/oauth2redirect") return null
        if (uri.getQueryParameter("state") != pending.getString("state")) return null
        vault.put("pending", null)
        check(System.currentTimeMillis() < pending.getLong("expires")) { "Sign-in took too long. Please try again." }
        val code = checkNotNull(uri.getQueryParameter("code")) { "Sign-in was cancelled." }
        val p = provider(pending.getString("auth"))
        val result = post(p.token, mapOf("client_id" to p.clientId, "code" to code, "redirect_uri" to REDIRECT,
            "grant_type" to "authorization_code", "code_verifier" to pending.getString("verifier")))
        val refresh = result.optString("refresh_token")
        check(refresh.isNotEmpty()) { "The provider didn't allow offline access. Please try again." }
        return MailAccount.from(pending).copy(secret = refresh) to result.getString("access_token")
    }

    /** The secret to log in with. For OAuth this trades the refresh token for an access token and keeps any new one. */
    @Synchronized // one token refresh at a time
    fun secret(vault: Vault, account: MailAccount): String {
        val a = vault.accounts().firstOrNull { it.email == account.email } ?: account
        if (a.auth == "password") return a.secret
        val p = provider(a.auth)
        val result = post(p.token, mapOf("client_id" to p.clientId, "grant_type" to "refresh_token", "refresh_token" to a.secret))
        result.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { fresh ->
            vault.save(vault.accounts().map { if (it.email == a.email) it.copy(secret = fresh) else it })
        }
        return result.getString("access_token")
    }

    fun revoke(a: MailAccount) {
        if (a.auth != "google") return
        val c = URL("https://oauth2.googleapis.com/revoke?token=" + URLEncoder.encode(a.secret, "UTF-8")).openConnection() as HttpsURLConnection
        c.requestMethod = "POST"; c.connectTimeout = 10000
        c.responseCode
        c.disconnect()
    }
}
