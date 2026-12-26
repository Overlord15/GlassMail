package com.glassmail

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** secret is the password for "password" accounts and the refresh token for OAuth accounts. */
data class MailAccount(
    val email: String, val username: String, val auth: String, val secret: String,
    val protocol: String, val inHost: String, val inPort: Int, val inSsl: Boolean,
    val outHost: String, val outPort: Int, val outSsl: Boolean,
) {
    fun json() = JSONObject().put("email", email).put("username", username).put("auth", auth).put("secret", secret)
        .put("protocol", protocol).put("inHost", inHost).put("inPort", inPort).put("inSsl", inSsl)
        .put("outHost", outHost).put("outPort", outPort).put("outSsl", outSsl)

    override fun toString() = "MailAccount(redacted)" // never let secrets reach a log

    companion object {
        fun from(j: JSONObject) = MailAccount(
            j.getString("email"), j.getString("username"), j.getString("auth"), j.getString("secret"),
            j.getString("protocol"), j.getString("inHost"), j.getInt("inPort"), j.getBoolean("inSsl"),
            j.getString("outHost"), j.getInt("outPort"), j.getBoolean("outSsl"),
        )
    }
}

/**
 * Everything sensitive is encrypted with AES-256-GCM under a key that stays inside the Android Keystore
 * (StrongBox chip when the phone has one). GCM also rejects data that has been altered.
 */
class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("glassmail", null) as SecretKey?)?.let { return it }
        fun generate(strongBox: Boolean) = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("glassmail", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).setUnlockedDeviceRequired(true).setIsStrongBoxBacked(strongBox).build()
            )
            generateKey()
        }
        return try { generate(true) } catch (_: StrongBoxUnavailableException) { generate(false) }
    }

    fun put(name: String, value: String?) {
        if (value == null) { prefs.edit().remove(name).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val data = cipher.iv + cipher.doFinal(value.toByteArray())
        prefs.edit().putString(name, Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    fun has(name: String) = prefs.contains(name)

    fun get(name: String): String? = runCatching {
        val data = Base64.decode(prefs.getString(name, null) ?: return null, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        String(cipher.doFinal(data, 12, data.size - 12))
    }.getOrNull()

    fun accounts(): List<MailAccount> = get("accounts")?.let { s ->
        val a = JSONArray(s)
        List(a.length()) { MailAccount.from(a.getJSONObject(it)) }
    }.orEmpty()

    fun save(list: List<MailAccount>) = put("accounts", JSONArray(list.map { it.json() }).toString())
}
