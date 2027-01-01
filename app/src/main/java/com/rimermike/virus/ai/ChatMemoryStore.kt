package com.rimermike.virus.ai

import android.content.Context
import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject

/** Bounded local conversation history. Provider credentials are never stored here. */
class ChatMemoryStore(context: Context, private val maxMessages: Int = 40) {
    private val preferences = context.getSharedPreferences("virus_chat_memory", Context.MODE_PRIVATE)
    private val encryption = ApiCredentialStore(context.applicationContext)

    @Synchronized
    fun load(): List<ChatMessage> {
        val stored = preferences.getString(KEY_MESSAGES, null) ?: return emptyList()
        val raw = try {
            if (stored.startsWith(ENCRYPTED_PREFIX)) {
                encryption.decryptLocalData(stored.removePrefix(ENCRYPTED_PREFIX))
            } else {
                // One-time migration of older plaintext history into Keystore-backed storage.
                persistRaw(stored)
                stored
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val role = item.optString("role")
                    val content = item.optString("content")
                    if ((role == "user" || role == "assistant") && content.isNotBlank()) {
                        add(ChatMessage(role, content))
                    }
                }
            }.takeLast(maxMessages)
        } catch (_: Exception) { emptyList() }
    }

    @Synchronized
    fun append(message: ChatMessage) {
        val updated = (load() + message).takeLast(maxMessages)
        val array = JSONArray()
        updated.forEach { array.put(JSONObject().put("role", it.role).put("content", it.content)) }
        persistRaw(array.toString())
    }

    private fun persistRaw(raw: String) {
        val encrypted = encryption.encryptLocalData(raw)
        preferences.edit().putString(KEY_MESSAGES, ENCRYPTED_PREFIX + encrypted).apply()
    }

    @Synchronized
    fun clear() { preferences.edit().remove(KEY_MESSAGES).apply() }

    companion object {
        private const val KEY_MESSAGES = "messages"
        private const val ENCRYPTED_PREFIX = "keystore:v1:"
    }
}
