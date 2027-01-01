package com.rimermike.virus.development

import android.content.Context
import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Durable, workspace-scoped storage for source-patch recovery snapshots. */
interface ProjectPatchSnapshotStore {
    /** Saves the original content before a write; appliedRevision is initially null. */
    fun save(workspaceId: String, snapshot: ProjectPatchSnapshot): String
    /** Records the provider revision after a successful write. */
    fun markApplied(workspaceId: String, snapshotId: String, appliedRevision: String, appliedContent: String? = null): ProjectPatchSnapshot
    /** Marks a snapshot as restored while retaining its immutable history record. */
    fun markRestored(workspaceId: String, snapshotId: String, restoredRevision: String): ProjectPatchSnapshot
    fun get(workspaceId: String, snapshotId: String): ProjectPatchSnapshot?
    fun listIds(workspaceId: String): List<String>
    fun remove(workspaceId: String, snapshotId: String): Boolean
}

/**
 * Stores each snapshot as an independently authenticated AES-GCM payload in app-private
 * storage. File names are opaque IDs; workspace identity is verified inside the payload.
 */
class AndroidProjectPatchSnapshotStore(
    context: Context,
    private val encryption: ApiCredentialStore = ApiCredentialStore(context.applicationContext)
) : ProjectPatchSnapshotStore {
    private val directory = File(context.applicationContext.filesDir, DIRECTORY_NAME)

    @Synchronized
    override fun save(workspaceId: String, snapshot: ProjectPatchSnapshot): String {
        require(workspaceId.isNotBlank()) { "Workspace ID must not be blank." }
        require(snapshot.appliedRevision == null) { "A new snapshot must be pending until the write succeeds." }
        require(snapshot.originalContent.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES) {
            "Snapshot exceeds the maximum supported size."
        }
        ProjectPathPolicy.normalizeRelativePath(snapshot.relativePath)
        check(directory.exists() || directory.mkdirs()) { "Cannot create snapshot storage directory." }
        val id = UUID.randomUUID().toString()
        writePayload(id, workspaceId, snapshot)
        return id
    }

    @Synchronized
    override fun markApplied(
        workspaceId: String,
        snapshotId: String,
        appliedRevision: String,
        appliedContent: String?
    ): ProjectPatchSnapshot {
        require(appliedRevision.isNotBlank()) { "Applied revision must not be blank." }
        val existing = requireNotNull(get(workspaceId, snapshotId)) { "Snapshot not found." }
        require(existing.appliedRevision == null) { "Snapshot has already been finalized." }
        require(appliedContent == null || appliedContent.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES) {
            "Applied snapshot exceeds the maximum supported size."
        }
        val finalized = existing.copy(appliedRevision = appliedRevision, appliedContent = appliedContent)
        writePayload(validateId(snapshotId), workspaceId, finalized)
        return finalized
    }

    @Synchronized
    override fun markRestored(
        workspaceId: String,
        snapshotId: String,
        restoredRevision: String
    ): ProjectPatchSnapshot {
        require(restoredRevision.isNotBlank()) { "Restored revision must not be blank." }
        val existing = requireNotNull(get(workspaceId, snapshotId)) { "Snapshot not found." }
        require(existing.appliedRevision != null && existing.restoredAtMillis == null) {
            "Snapshot is not in an applied state or has already been restored."
        }
        val restored = existing.copy(
            restoredAtMillis = System.currentTimeMillis(),
            restoredRevision = restoredRevision
        )
        writePayload(validateId(snapshotId), workspaceId, restored)
        return restored
    }
    @Synchronized
    override fun get(workspaceId: String, snapshotId: String): ProjectPatchSnapshot? {
        require(workspaceId.isNotBlank()) { "Workspace ID must not be blank." }
        val file = fileFor(validateId(snapshotId))
        if (!file.isFile) return null
        require(file.length() in 1..MAX_ENCRYPTED_BYTES.toLong()) { "Snapshot file size is invalid." }
        val payload = encryption.decryptLocalData(file.readText(Charsets.UTF_8))
        val json = JSONObject(payload)
        require(json.getString("workspaceId") == workspaceId) { "Snapshot belongs to another workspace." }
        val snapshot = ProjectPatchSnapshot(
            relativePath = ProjectPathPolicy.normalizeRelativePath(json.getString("relativePath")),
            originalContent = json.getString("originalContent"),
            appliedRevision = json.optString("appliedRevision").takeIf { it.isNotBlank() },
            appliedContent = if (json.has("appliedContent")) json.getString("appliedContent") else null,
            originalRevision = json.getString("originalRevision"),
            operationId = json.optString("operationId").takeIf { it.isNotBlank() } ?: snapshotLegacyId(snapshotId),
            operationKind = json.optString("operationKind").takeIf { it.isNotBlank() } ?: "LEGACY",
            createdAtMillis = json.optLong("createdAtMillis", file.lastModified()),
            restoredAtMillis = json.optLong("restoredAtMillis").takeIf { it > 0L },
            restoredRevision = json.optString("restoredRevision").takeIf { it.isNotBlank() },
            operationFileCount = json.optInt("operationFileCount", 1)
        )
        require(snapshot.originalContent.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES &&
            (snapshot.appliedContent == null || snapshot.appliedContent.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES)) {
            "Snapshot content exceeds the supported size."
        }
        return snapshot
    }

    @Synchronized
    override fun listIds(workspaceId: String): List<String> {
        require(workspaceId.isNotBlank()) { "Workspace ID must not be blank." }
        if (!directory.isDirectory) return emptyList()
        return directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(SUFFIX) }
            .mapNotNull { file ->
                val id = file.name.removeSuffix(SUFFIX)
                runCatching { get(workspaceId, id) }.getOrNull()?.let { id }
            }
            .sorted()
    }

    @Synchronized
    override fun remove(workspaceId: String, snapshotId: String): Boolean {
        val id = validateId(snapshotId)
        if (get(workspaceId, id) == null) return false
        return fileFor(id).delete()
    }

    private fun writePayload(id: String, workspaceId: String, snapshot: ProjectPatchSnapshot) {
        check(directory.exists() || directory.mkdirs()) { "Cannot create snapshot storage directory." }
        val payload = JSONObject()
            .put("workspaceId", workspaceId)
            .put("relativePath", snapshot.relativePath)
            .put("originalContent", snapshot.originalContent)
            .put("appliedContent", snapshot.appliedContent)
            .put("appliedRevision", snapshot.appliedRevision ?: "")
            .put("originalRevision", snapshot.originalRevision)
            .put("operationId", snapshot.operationId)
            .put("operationKind", snapshot.operationKind)
            .put("createdAtMillis", snapshot.createdAtMillis)
            .put("restoredAtMillis", snapshot.restoredAtMillis ?: 0L)
            .put("restoredRevision", snapshot.restoredRevision ?: "")
            .put("operationFileCount", snapshot.operationFileCount)
            .toString()
        val encrypted = encryption.encryptLocalData(payload)
        val target = fileFor(id)
        val temporary = File(directory, ".$id.tmp")
        try {
            temporary.writeText(encrypted, Charsets.UTF_8)
            check(temporary.length() <= MAX_ENCRYPTED_BYTES) { "Encrypted snapshot exceeds storage limit." }
            if (!temporary.renameTo(target)) {
                throw IllegalStateException("Cannot atomically publish snapshot file.")
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun snapshotLegacyId(snapshotId: String): String = "legacy-" + snapshotId

    private fun fileFor(id: String): File {
        val file = File(directory, id + SUFFIX)
        require(file.parentFile?.canonicalFile == directory.canonicalFile) { "Invalid snapshot storage path." }
        return file
    }

    private fun validateId(id: String): String {
        require(id.matches(Regex("[0-9a-fA-F-]{36}"))) { "Invalid snapshot ID." }
        return id
    }

    companion object {
        private const val DIRECTORY_NAME = "project_patch_snapshots"
        private const val SUFFIX = ".vps"
        private const val MAX_SNAPSHOT_BYTES = 1_048_576
        private const val MAX_ENCRYPTED_BYTES = 8_500_000
    }
}
