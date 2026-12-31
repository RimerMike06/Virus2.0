package com.rimermike.virus.security

import android.content.Context
import com.rimermike.virus.core.DeletionPermission
import com.rimermike.virus.core.DeletionPermissionStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists narrowly scoped deletion permissions in app-private SharedPreferences.
 * Each entry is keyed by tool ID plus exact target ID; no wildcard grants are supported.
 */
class SharedPreferencesDeletionPermissionStore(context: Context) : DeletionPermissionStore {
    private val preferences = context.getSharedPreferences(STORE_NAME, Context.MODE_PRIVATE)

    @Synchronized
    override fun grant(toolId: String, targetId: String, grantedAtMillis: Long) {
        require(toolId.isNotBlank()) { "Tool ID must not be blank." }
        require(targetId.isNotBlank()) { "Target ID must not be blank." }
        val entries = readEntries().toMutableMap()
        entries[key(toolId, targetId)] = DeletionPermission(toolId, targetId, grantedAtMillis)
        writeEntries(entries)
    }

    @Synchronized
    override fun isGranted(toolId: String, targetId: String): Boolean =
        readEntries().containsKey(key(toolId, targetId))

    @Synchronized
    override fun revoke(toolId: String, targetId: String) {
        val entries = readEntries().toMutableMap()
        entries.remove(key(toolId, targetId))
        writeEntries(entries)
    }

    @Synchronized
    override fun revokeAllForTool(toolId: String) {
        val entries = readEntries().toMutableMap()
        entries.entries.removeAll { it.value.toolId == toolId }
        writeEntries(entries)
    }

    @Synchronized
    override fun list(): List<DeletionPermission> = readEntries().values.sortedWith(
        compareBy<DeletionPermission> { it.toolId }.thenBy { it.targetId }
    )

    private fun readEntries(): Map<String, DeletionPermission> {
        val raw = preferences.getString(ENTRIES_KEY, null) ?: return emptyMap()
        return try {
            val array = JSONArray(raw)
            buildMap {
                for (index in 0 until array.length()) {
                    val item = array.getJSONObject(index)
                    val permission = DeletionPermission(
                        item.getString("toolId"),
                        item.getString("targetId"),
                        item.getLong("grantedAtMillis")
                    )
                    put(key(permission.toolId, permission.targetId), permission)
                }
            }
        } catch (_: Exception) {
            // Fail closed: corrupted permission data must never grant access.
            emptyMap()
        }
    }

    private fun writeEntries(entries: Map<String, DeletionPermission>) {
        val array = JSONArray()
        entries.values.forEach { permission ->
            array.put(JSONObject()
                .put("toolId", permission.toolId)
                .put("targetId", permission.targetId)
                .put("grantedAtMillis", permission.grantedAtMillis))
        }
        check(preferences.edit().putString(ENTRIES_KEY, array.toString()).commit()) {
            "Не удалось сохранить разрешения на удаление."
        }
    }

    private fun key(toolId: String, targetId: String) = "$toolId\u0000$targetId"

    companion object {
        private const val STORE_NAME = "virus_deletion_permissions"
        private const val ENTRIES_KEY = "grants"
    }
}
