package net.urage.taskitty.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class RememberedOnlineLogin(val endpoint: String, val email: String, val password: String?, val mode: String)

/** Cache and outbox are committed together. Credentials are encrypted with an Android Keystore key. */
class QueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("taskitty_queue", Context.MODE_PRIVATE)
    private val alias = "taskitty-connection"
    private fun key(keyAlias: String = alias): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (ks.getKey(keyAlias, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    fun token(): String {
        val encrypted = prefs.getString("secret", null) ?: return prefs.getString("token", "").orEmpty()
        val parts = encrypted.split(":")
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }
    }
    fun setConnection(endpoint: String, token: String, workspace: String, certificateFingerprint: String = "") {
        val safeEndpoint = EndpointPolicy.desktop(endpoint)
        val safeFingerprint = certificateFingerprint.replace(Regex("[^0-9A-Fa-f]"), "").uppercase()
        require(safeFingerprint.isBlank() || safeFingerprint.length == 64) { "Desktop TLS fingerprint must be a SHA-256 value." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        check(prefs.edit().putString("endpoint", safeEndpoint).putString("workspace", workspace).putString("connection_mode", "desktop")
            .putString("secret", Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP)).putString("tls_fingerprint", safeFingerprint)
            .remove("token").commit()) { "Could not save connection on this device" }
    }
    fun endpoint() = prefs.getString("endpoint", "").orEmpty()
    fun tlsFingerprint() = prefs.getString("tls_fingerprint", "").orEmpty()
    fun workspace() = prefs.getString("workspace", "").orEmpty()
    fun onlineEndpoint() = prefs.getString("online_endpoint", "https://taskitty.urage.net").orEmpty()
    fun onlineWorkspace() = prefs.getString("online_workspace", "").orEmpty()
    /** A display label is stored separately; the UUID above is protocol-only. */
    fun onlineWorkspaceName() = prefs.getString("online_workspace_name", "").orEmpty().ifBlank { "Shared workspace" }
    /** Older installs that already chose a shared workspace should continue in shared mode. */
    fun connectionMode() = prefs.getString("connection_mode", if (onlineWorkspace().isBlank()) "desktop" else "online").orEmpty()
    fun onlineToken(): String {
        val encrypted = prefs.getString("online_secret", null) ?: return ""
        val parts = encrypted.split(":")
        return Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))); String(doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8) }
    }
    fun saveOnlineToken(endpoint: String, token: String) {
        val safeEndpoint = EndpointPolicy.shared(endpoint)
        require(token.isNotBlank()) { "Sign in with your account first." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(token.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString("online_endpoint", safeEndpoint).putString("online_secret", encrypted).commit()) { "Could not save shared-service sign-in" }
    }
    /** Email and optional password live only in a separate Keystore-encrypted value. */
    fun rememberedOnlineLogin(): RememberedOnlineLogin? {
        val encrypted = prefs.getString("online_login_secret", null) ?: return null
        val parts = encrypted.split(":", limit = 2)
        require(parts.size == 2) { "Saved sign-in details are invalid." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key("taskitty-online-login"), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        }
        val value = JSONObject(String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8))
        return RememberedOnlineLogin(value.getString("endpoint"), value.getString("email"), value.optString("password").takeIf { it.isNotEmpty() }, value.getString("mode"))
    }
    fun saveOnlineLogin(endpoint: String, email: String, password: String, mode: String) {
        require(mode in setOf("none", "email", "email_password")) { "Choose what to remember." }
        if (mode == "none") {
            check(prefs.edit().remove("online_login_secret").commit()) { "Could not clear saved sign-in details" }
            return
        }
        require(email.isNotBlank()) { "Enter your account email." }
        if (mode == "email_password") require(password.isNotEmpty()) { "Enter your account password." }
        val value = JSONObject().put("endpoint", endpoint).put("email", email.trim()).put("mode", mode)
        if (mode == "email_password") value.put("password", password)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key("taskitty-online-login")) }
        val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString("online_login_secret", encrypted).commit()) { "Could not save sign-in details" }
    }
    fun setOnlineConnection(endpoint: String, token: String, workspace: String, workspaceName: String) {
        val safeEndpoint = EndpointPolicy.shared(endpoint)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(cipher.doFinal(token.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString("online_endpoint", safeEndpoint).putString("online_workspace", workspace).putString("online_workspace_name", workspaceName.trim().ifBlank { "Shared workspace" })
            .putString("online_secret", encrypted).putString("connection_mode", "online").commit()) { "Could not save shared workspace connection" }
    }
    fun setOnlineWorkspaceName(name: String) {
        prefs.edit().putString("online_workspace_name", name.trim().ifBlank { "Shared workspace" }).apply()
    }
    fun clearOnlineConnection() {
        check(prefs.edit().remove("online_workspace").remove("online_workspace_name").remove("online_secret").putString("connection_mode", "desktop").commit()) { "Could not sign out of the shared service" }
    }
    fun clearOnlineWorkspaceSelection() {
        check(prefs.edit().remove("online_workspace").remove("online_workspace_name").putString("connection_mode", "desktop").commit()) { "Could not clear the shared workspace selection" }
    }
    fun migrateLegacyToken() {
        val legacy = prefs.getString("token", null) ?: return
        if (legacy.isNotBlank()) setConnection(endpoint(), legacy, workspace(), tlsFingerprint())
    }
    fun theme() = prefs.getString("theme", "yellow").orEmpty()
    fun theme(value: String) { prefs.edit().putString("theme", value).apply() }
    fun data() = prefs.getString("document", null)
    fun legacyQueue() = JSONArray(prefs.getString("items", "[]")).objects().map(QueueItem::from)
    fun save(document: String) { check(prefs.edit().putString("document", document).remove("items").commit()) { "Could not save locally. Free some storage and try again." } }
}
