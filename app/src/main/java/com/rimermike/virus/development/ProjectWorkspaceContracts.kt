package com.rimermike.virus.development

/**
 * Stable identity and location of one user-approved development workspace.
 *
 * rootReference is opaque to the domain layer. A concrete provider interprets it
 * (for example, as a persisted Storage Access Framework tree URI or a remote
 * workspace identifier). It must never be treated as an arbitrary filesystem path.
 */
data class ProjectWorkspace(
    val id: String,
    val name: String,
    val providerId: String,
    val rootReference: String,
    val projectKind: ProjectKind = ProjectKind.UNKNOWN,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val lastInspectedAtMillis: Long? = null
) {
    init {
        require(id.isNotBlank()) { "Project ID must not be blank." }
        require(name.isNotBlank()) { "Project name must not be blank." }
        require(providerId.isNotBlank()) { "Workspace provider ID must not be blank." }
        require(rootReference.isNotBlank()) { "Workspace root reference must not be blank." }
        require(createdAtMillis > 0L) { "Project creation time must be positive." }
        require(updatedAtMillis >= createdAtMillis) { "Project update time cannot precede creation time." }
        require(lastInspectedAtMillis == null || lastInspectedAtMillis >= createdAtMillis) {
            "Project inspection time cannot precede creation time."
        }
    }
}

enum class ProjectKind {
    ANDROID_GRADLE,
    JVM_GRADLE,
    WEB,
    PYTHON,
    CPP,
    UNKNOWN
}

/** A file or directory observed through a workspace provider. */
data class ProjectEntry(
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long? = null,
    val modifiedAtMillis: Long? = null,
    /** Provider revision or content fingerprint; opaque to callers. */
    val revision: String? = null
) {
    init {
        ProjectPathPolicy.normalizeRelativePath(relativePath)
        require(sizeBytes == null || sizeBytes >= 0L) { "Entry size cannot be negative." }
        require(modifiedAtMillis == null || modifiedAtMillis >= 0L) { "Modification time cannot be negative." }
        require(revision == null || revision.length <= ProjectPathPolicy.MAX_REVISION_LENGTH) {
            "Entry revision is too long."
        }
    }
}

/** Text read together with the revision against which a later patch must be applied. */
data class ProjectTextDocument(
    val relativePath: String,
    val content: String,
    val revision: String
) {
    init {
        ProjectPathPolicy.normalizeRelativePath(relativePath)
        require(revision.isNotBlank()) { "A document revision is required." }
        require(revision.length <= ProjectPathPolicy.MAX_REVISION_LENGTH) { "Document revision is too long." }
    }
}

/**
 * Canonicalizes and validates project-relative paths before they reach a provider.
 *
 * This is a lexical boundary, not a substitute for provider-side containment checks:
 * providers must still verify that resolved resources remain inside the approved root.
 */
object ProjectPathPolicy {
    const val MAX_PATH_LENGTH = 1_024
    const val MAX_SEGMENT_LENGTH = 255
    const val MAX_REVISION_LENGTH = 256

    fun normalizeRelativePath(raw: String, allowWorkspaceRoot: Boolean = false): String {
        require(raw.length <= MAX_PATH_LENGTH) { "Project path is too long." }
        require(raw.none { it.isISOControl() }) { "Control characters are not allowed in project paths." }
        require('\\' !in raw) { "Project paths must use '/' separators." }
        require(!raw.startsWith('/')) { "Absolute paths are not allowed in a project workspace." }
        require(!Regex("^[A-Za-z]:").containsMatchIn(raw)) { "Drive-qualified paths are not allowed." }

        if (raw.isEmpty()) {
            require(allowWorkspaceRoot) { "A project-relative file path is required." }
            return ""
        }

        val segments = raw.split('/')
        require(segments.all { it.isNotEmpty() }) { "Empty path segments are not allowed." }
        require(segments.all { it != "." && it != ".." }) { "Path traversal is not allowed." }
        require(segments.all { it.length <= MAX_SEGMENT_LENGTH }) { "A project path segment is too long." }
        require(segments.none { ':' in it }) { "Colon characters are not allowed in project paths." }
        return segments.joinToString("/")
    }
}

/**
 * Metadata persistence only. Removing a workspace record must never delete project
 * files; filesystem mutations belong to a separately authorized workspace provider.
 */
interface ProjectWorkspaceStore {
    fun get(projectId: String): ProjectWorkspace?
    fun list(): List<ProjectWorkspace>
    fun save(workspace: ProjectWorkspace)
    fun removeMetadata(projectId: String): Boolean
}

/**
 * Provider boundary for a selected project root.
 *
 * Implementations must enforce root containment on every operation, not merely trust
 * ProjectPathPolicy. Mutating methods are intentionally revision-aware.
 */
interface ProjectWorkspaceProvider {
    val providerId: String

    fun listEntries(workspace: ProjectWorkspace, relativeDirectory: String = ""): List<ProjectEntry>

    /**
     * Reads a bounded UTF-8 text document. Providers must reject non-text content
     * and enforce maxBytes before returning the document.
     */
    fun readText(
        workspace: ProjectWorkspace,
        relativePath: String,
        maxBytes: Int
    ): ProjectTextDocument

    /**
     * Creates a new file when expectedRevision is null. Otherwise checks that the
     * current revision matches expectedRevision before writing. Some providers,
     * including Android SAF providers, cannot guarantee an atomic compare-and-swap;
     * implementations must document that limitation and callers must treat failures
     * after opening a write stream as an unknown outcome, never as safe to replay.
     */
    fun writeText(
        workspace: ProjectWorkspace,
        relativePath: String,
        content: String,
        expectedRevision: String?
    ): ProjectTextDocument

    fun createDirectory(workspace: ProjectWorkspace, relativePath: String): ProjectEntry
}
