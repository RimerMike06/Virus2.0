package com.rimermike.virus.core

/**
 * A reusable permission for one destructive tool and one exact target.
 * The target should be a stable, canonical identifier (for example a SAF URI).
 */
data class DeletionPermission(
    val toolId: String,
    val targetId: String,
    val grantedAtMillis: Long
)

/** Storage contract for user-approved deletion scopes. */
interface DeletionPermissionStore {
    fun grant(toolId: String, targetId: String, grantedAtMillis: Long = System.currentTimeMillis())
    fun isGranted(toolId: String, targetId: String): Boolean
    fun revoke(toolId: String, targetId: String)
    fun revokeAllForTool(toolId: String)
    fun list(): List<DeletionPermission>
}

/** In-memory implementation for tests and non-Android callers. */
class InMemoryDeletionPermissionStore : DeletionPermissionStore {
    private data class Key(val toolId: String, val targetId: String)
    private val permissions = LinkedHashMap<Key, Long>()

    @Synchronized
    override fun grant(toolId: String, targetId: String, grantedAtMillis: Long) {
        require(toolId.isNotBlank()) { "Tool ID must not be blank." }
        require(targetId.isNotBlank()) { "Target ID must not be blank." }
        permissions[Key(toolId, targetId)] = grantedAtMillis
    }

    @Synchronized
    override fun isGranted(toolId: String, targetId: String): Boolean =
        permissions.containsKey(Key(toolId, targetId))

    @Synchronized
    override fun revoke(toolId: String, targetId: String) {
        permissions.remove(Key(toolId, targetId))
    }

    @Synchronized
    override fun revokeAllForTool(toolId: String) {
        permissions.keys.removeAll { it.toolId == toolId }
    }

    @Synchronized
    override fun list(): List<DeletionPermission> =
        permissions.map { (key, time) -> DeletionPermission(key.toolId, key.targetId, time) }
}
