package com.rimermike.virus.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Bounded local conversation history. Provider credentials are never stored here. */
class ChatMemoryStore(context: Context, private val maxMessages: Int = 40) {
    private val preferences = context.getSharedPreferences("virus_chat_memory", Context.MODE_PRIVATE)

    @Synchronized
    fun load(): List<ChatMessage> {
        val raw = preferences.getString(KEY_MESSAGES, null) ?: return emptyList()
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
        preferences.edit().putString(KEY_MESSAGES, array.toString()).apply()
    }

    @Synchronized
    fun clear() { preferences.edit().remove(KEY_MESSAGES).apply() }

    companion object { private const val KEY_MESSAGES = "messages" }
}
