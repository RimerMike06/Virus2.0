package com.rimermike.virus.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores provider credentials encrypted at rest.
 * The AES key is generated in Android Keystore and is never exported.
 */
class ApiCredentialStore(context: Context) {
    private val preferences = context.getSharedPreferences("provider_credentials", Context.MODE_PRIVATE)

    fun save(provider: String, apiKey: String) {
        require(provider in SUPPORTED_PROVIDERS) { "Unsupported provider." }
        require(apiKey.isNotBlank()) { "API key must not be blank." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(apiKey.toByteArray(StandardCharsets.UTF_8))
        preferences.edit()
            .putString(key(provider, "ciphertext"), Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(key(provider, "iv"), Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun get(provider: String): String? {
        require(provider in SUPPORTED_PROVIDERS) { "Unsupported provider." }
        val ciphertext = preferences.getString(key(provider, "ciphertext"), null) ?: return null
        val iv = preferences.getString(key(provider, "iv"), null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
        )
        return String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), StandardCharsets.UTF_8)
    }

    /** Encrypts app-private user data with the same non-exportable Android Keystore key. */
    fun encryptLocalData(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + "." +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    /** Returns null only when no encrypted payload can be decoded; authentication errors propagate. */
    fun decryptLocalData(payload: String): String {
        val parts = payload.split('.', limit = 2)
        require(parts.size == 2) { "Invalid encrypted local data." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
        )
        return String(
            cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
            StandardCharsets.UTF_8
        )
    }

    fun saveMcpToken(serverId: String, token: String) {
        require(serverId.isNotBlank()) { "MCP server ID must not be blank." }
        require(token.isNotBlank()) { "MCP token must not be blank." }
        val prefix = mcpKey(serverId)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val encrypted = cipher.doFinal(token.toByteArray(StandardCharsets.UTF_8))
        preferences.edit()
            .putString("${prefix}_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("${prefix}_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun getMcpToken(serverId: String): String? {
        require(serverId.isNotBlank()) { "MCP server ID must not be blank." }
        val prefix = mcpKey(serverId)
        val ciphertext = preferences.getString("${prefix}_ciphertext", null) ?: return null
        val iv = preferences.getString("${prefix}_iv", null) ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateSecretKey(),
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
        )
        return String(cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP)), StandardCharsets.UTF_8)
    }

    fun removeMcpToken(serverId: String) {
        val prefix = mcpKey(serverId)
        preferences.edit().remove("${prefix}_ciphertext").remove("${prefix}_iv").apply()
    }

    private fun mcpKey(serverId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(serverId.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "mcp_${digest.take(24)}"
    }

    fun hasKey(provider: String): Boolean =
        preferences.contains(key(provider, "ciphertext")) &&
            preferences.contains(key(provider, "iv"))

    fun remove(provider: String) {
        require(provider in SUPPORTED_PROVIDERS) { "Unsupported provider." }
        preferences.edit()
            .remove(key(provider, "ciphertext"))
            .remove(key(provider, "iv"))
            .apply()
    }

    fun saveCustomProviderConfig(endpoint: String, model: String) {
        require(endpoint.startsWith("https://", ignoreCase = true)) {
            "Custom API endpoint must use HTTPS."
        }
        require(model.isNotBlank()) { "Model must not be blank." }
        preferences.edit()
            .putString(CUSTOM_ENDPOINT, endpoint.trim())
            .putString(CUSTOM_MODEL, model.trim())
            .apply()
    }

    fun getCustomProviderEndpoint(): String? =
        preferences.getString(CUSTOM_ENDPOINT, null)

    fun getCustomProviderModel(): String? =
        preferences.getString(CUSTOM_MODEL, null)

    fun setSelectedProvider(provider: String) {
        require(provider in SUPPORTED_PROVIDERS) { "Unsupported provider." }
        preferences.edit().putString(SELECTED_PROVIDER, provider).apply()
    }

    fun getSelectedProvider(): String? =
        preferences.getString(SELECTED_PROVIDER, null)

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun key(provider: String, suffix: String) = "${provider.lowercase()}_$suffix"

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "virus_provider_credentials_aes"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val SELECTED_PROVIDER = "selected_provider"
        private const val CUSTOM_ENDPOINT = "custom_endpoint"
        private const val CUSTOM_MODEL = "custom_model"
        private val SUPPORTED_PROVIDERS = setOf("Groq", "OpenRouter", "Custom")
    }
}
