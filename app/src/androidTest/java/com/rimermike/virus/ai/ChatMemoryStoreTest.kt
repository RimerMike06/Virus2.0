package com.rimermike.virus.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMemoryStoreTest {
    @Test
    fun historyIsEncryptedAtRestAndCanBeReadBack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("virus_chat_memory", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val store = ChatMemoryStore(context)
        try {
            store.append(ChatMessage("user", "private phrase 8391"))
            val stored = preferences.getString("messages", null).orEmpty()
            assertTrue(stored.startsWith("keystore:v1:"))
            assertFalse(stored.contains("private phrase 8391"))
            assertEquals("private phrase 8391", store.load().single().content)
        } finally {
            store.clear()
        }
    }

    @Test
    fun legacyPlaintextHistoryIsMigratedToEncryptedStorage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("virus_chat_memory", Context.MODE_PRIVATE)
        val legacy = JSONArray().put(
            JSONObject().put("role", "user").put("content", "legacy message")
        ).toString()
        preferences.edit().putString("messages", legacy).commit()
        val store = ChatMemoryStore(context)
        try {
            assertEquals("legacy message", store.load().single().content)
            val stored = preferences.getString("messages", null).orEmpty()
            assertTrue(stored.startsWith("keystore:v1:"))
            assertFalse(stored.contains("legacy message"))
        } finally {
            store.clear()
        }
    }
}
