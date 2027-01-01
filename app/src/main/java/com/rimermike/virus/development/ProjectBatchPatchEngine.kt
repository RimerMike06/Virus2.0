package com.rimermike.virus.development

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** One complete file replacement participating in a single reviewed batch. */
data class ProjectBatchFileChange(
    val relativePath: String,
    val expectedRevision: String,
    val originalContent: String,
    val proposedContent: String
) {
    init {
        ProjectPathPolicy.normalizeRelativePath(relativePath)
        require(expectedRevision.isNotBlank()) { "Для каждого файла нужна исходная ревизия." }
        require(originalContent != proposedContent) { "Файл не содержит изменений." }
        require(originalContent.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES)
        require(proposedContent.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES)
    }

    companion object { const val MAX_FILE_BYTES = 1_048_576 }
}

/** Immutable batch preview. Its digest binds approval to every path, revision and byte. */
data class ProjectBatchPatchPreview internal constructor(
    val workspaceId: String,
    val changes: List<ProjectBatchFileChange>,
    val totalOriginalBytes: Long,
    val totalProposedBytes: Long
) {
    val fileCount: Int get() = changes.size
}

/** Single-use approval issued only after the combined preview has been shown. */
data class ProjectBatchPatchApproval internal constructor(internal val nonce: String)

enum class ProjectBatchPatchStatus {
    APPLIED,
    RESTORED,
    RESTORATION_INCOMPLETE
}

data class ProjectBatchFileOutcome(
    val relativePath: String,
    val status: String,
    val detail: String
)

data class ProjectBatchPatchResult(
    val status: ProjectBatchPatchStatus,
    val outcomes: List<ProjectBatchFileOutcome>,
    val snapshotIds: List<String>,
    val message: String
)

/**
 * Applies a multi-file change as one user-approved operation.
 *
 * SAF has no portable transaction/CAS primitive. This engine therefore preflights every
 * revision, persists all originals before the first write, writes sequentially, and
 * attempts guarded compensation if a write fails. It never overwrites a file whose
 * current contents cannot be proven to be either the old or proposed version.
 */
class ProjectBatchPatchEngine(
    private val provider: ProjectWorkspaceProvider,
    private val snapshotStore: ProjectPatchSnapshotStore,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Grant(val digest: String, val expiresAt: Long)
    private data class SavedOriginal(val change: ProjectBatchFileChange, val snapshotId: String)
    private val grants = ConcurrentHashMap<String, Grant>()

    fun preview(workspace: ProjectWorkspace, changes: List<ProjectBatchFileChange>): ProjectBatchPatchPreview {
        require(changes.isNotEmpty()) { "Пакет изменений пуст." }
        require(changes.size <= MAX_FILES) { "В одной операции допускается не более $MAX_FILES файлов." }
        val normalized = changes.map { it.copy(relativePath = ProjectPathPolicy.normalizeRelativePath(it.relativePath)) }
        require(normalized.map { it.relativePath }.distinct().size == normalized.size) {
            "В пакете обнаружены повторяющиеся пути файлов."
        }
        val originalBytes = normalized.sumOf { it.originalContent.toByteArray(Charsets.UTF_8).size.toLong() }
        val proposedBytes = normalized.sumOf { it.proposedContent.toByteArray(Charsets.UTF_8).size.toLong() }
        require(originalBytes + proposedBytes <= MAX_BATCH_BYTES) {
            "Пакет превышает общий лимит размера."
        }
        // Verify all inputs against the provider before the preview can be approved.
        normalized.forEach { change ->
            val current = provider.readText(workspace, change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            require(current.revision == change.expectedRevision && current.content == change.originalContent) {
                "Файл «${change.relativePath}» уже изменился. Обнови его контекст и подготовь пакет заново."
            }
        }
        return ProjectBatchPatchPreview(workspace.id, normalized, originalBytes, proposedBytes)
    }

    fun approve(preview: ProjectBatchPatchPreview, userConfirmed: Boolean): ProjectBatchPatchApproval {
        require(userConfirmed) { "Подтверждение пакетного изменения не получено." }
        require(preview.changes.isNotEmpty())
        val nonce = UUID.randomUUID().toString()
        grants[nonce] = Grant(digest(preview), clock() + APPROVAL_TTL_MILLIS)
        return ProjectBatchPatchApproval(nonce)
    }

    fun apply(
        workspace: ProjectWorkspace,
        preview: ProjectBatchPatchPreview,
        approval: ProjectBatchPatchApproval,
        excludedPaths: Set<String> = emptySet()
    ): ProjectBatchPatchResult {
        require(preview.workspaceId == workspace.id) { "Пакет относится к другому проекту." }
        val grant = grants.remove(approval.nonce)
            ?: throw IllegalStateException("Подтверждение уже использовано или недействительно.")
        require(grant.expiresAt >= clock() && grant.digest == digest(preview)) {
            "Подтверждение просрочено или пакет изменился после preview."
        }
        val excluded = excludedPaths.map { ProjectPathPolicy.normalizeRelativePath(it) }.toSet()
        require(excluded.all { path -> preview.changes.any { it.relativePath == path } }) {
            "Список исключений содержит файл вне этого пакета."
        }
        val selected = preview.changes.filterNot { it.relativePath in excluded }
        require(selected.isNotEmpty()) { "Все файлы исключены; записывать нечего." }

        // Re-check the entire selected set before creating any snapshot or writing anything.
        selected.forEach { change ->
            val current = provider.readText(workspace, change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            require(current.revision == change.expectedRevision && current.content == change.originalContent) {
                "Файл «${change.relativePath}» изменился после подтверждения. Весь пакет отменён."
            }
        }

        val saved = mutableListOf<SavedOriginal>()
        val operationId = UUID.randomUUID().toString()
        val operationCreatedAt = clock()
        try {
            selected.forEach { change ->
                val id = snapshotStore.save(
                    workspace.id,
                    ProjectPatchSnapshot(
                        relativePath = change.relativePath,
                        originalContent = change.originalContent,
                        appliedRevision = null,
                        originalRevision = change.expectedRevision,
                        operationId = operationId,
                        operationKind = "BATCH",
                        createdAtMillis = operationCreatedAt
                    )
                )
                saved += SavedOriginal(change, id)
            }
        } catch (error: Exception) {
            saved.forEach { runCatching { snapshotStore.remove(workspace.id, it.snapshotId) } }
            throw IllegalStateException(
                "Не удалось подготовить резервные копии. Изменения проекта не начинались.",
                error
            )
        }

        val applied = mutableListOf<SavedOriginal>()
        for (item in saved) {
            try {
                provider.writeText(
                    workspace, item.change.relativePath, item.change.proposedContent,
                    item.change.expectedRevision
                )
                applied += item
                val verified = provider.readText(
                    workspace, item.change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES
                )
                require(verified.content == item.change.proposedContent) {
                    "Записанное содержимое файла " + item.change.relativePath + " не совпало с предложенным."
                }
                snapshotStore.markApplied(workspace.id, item.snapshotId, verified.revision)
            } catch (error: Exception) {
                // A provider can fail after opening its output stream. Inspect the file
                // before deciding whether compensation is safe or even necessary.
                val observed = runCatching {
                    provider.readText(workspace, item.change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
                }.getOrNull()
                if (observed?.content == item.change.proposedContent) {
                    if (applied.none { it.snapshotId == item.snapshotId }) applied += item
                    runCatching { snapshotStore.markApplied(workspace.id, item.snapshotId, observed.revision) }
                } else if (observed?.content == item.change.originalContent) {
                    // This file remained untouched.
                } else {
                    val prior = rollback(workspace, applied)
                    saved.filterNot { it in applied || it.snapshotId == item.snapshotId }
                        .forEach { runCatching { snapshotStore.remove(workspace.id, it.snapshotId) } }
                    return ProjectBatchPatchResult(
                        ProjectBatchPatchStatus.RESTORATION_INCOMPLETE,
                        prior + ProjectBatchFileOutcome(
                            item.change.relativePath, "UNKNOWN",
                            "Поставщик не подтвердил ни исходное, ни предложенное содержимое. Файл не перезаписывался."
                        ),
                        saved.map { it.snapshotId },
                        "Пакет остановлен; состояние одного файла неопределённо. Снимки сохранены для ручного восстановления."
                    )
                }
                val rollback = rollback(workspace, applied)
                saved.filterNot { it in applied }
                    .forEach { runCatching { snapshotStore.remove(workspace.id, it.snapshotId) } }
                val restored = rollback.all { it.status == "RESTORED" }
                return ProjectBatchPatchResult(
                    if (restored) ProjectBatchPatchStatus.RESTORED else ProjectBatchPatchStatus.RESTORATION_INCOMPLETE,
                    rollback + ProjectBatchFileOutcome(item.change.relativePath, "FAILED", error.message ?: "Ошибка записи."),
                    saved.map { it.snapshotId },
                    if (restored) "Запись не завершена. Все затронутые файлы возвращены к исходному содержимому."
                    else "Запись не завершена; автоматическое восстановление удалось не полностью. Снимки сохранены."
                )
            }
        }

        return ProjectBatchPatchResult(
            ProjectBatchPatchStatus.APPLIED,
            saved.map { ProjectBatchFileOutcome(it.change.relativePath, "APPLIED", "Запись подтверждена чтением.") },
            saved.map { it.snapshotId },
            "Пакет применён. Файлов: ${saved.size}. Исключено: ${excluded.size}."
        )
    }

    private fun rollback(workspace: ProjectWorkspace, items: List<SavedOriginal>): List<ProjectBatchFileOutcome> =
        items.asReversed().map { item ->
            val current = runCatching {
                provider.readText(workspace, item.change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            }.getOrNull()
            when {
                current == null -> ProjectBatchFileOutcome(
                    item.change.relativePath, "UNKNOWN", "Не удалось прочитать файл для безопасного восстановления."
                )
                current.content == item.change.originalContent -> {
                    runCatching { snapshotStore.remove(workspace.id, item.snapshotId) }
                    ProjectBatchFileOutcome(item.change.relativePath, "RESTORED", "Исходное содержимое уже на месте.")
                }
                current.content != item.change.proposedContent -> ProjectBatchFileOutcome(
                    item.change.relativePath, "CONFLICT",
                    "Содержимое отличается от обеих известных версий; файл не перезаписывался."
                )
                else -> {
                    val restored = runCatching {
                        provider.writeText(
                            workspace, item.change.relativePath, item.change.originalContent, current.revision
                        )
                    }.getOrNull()
                    if (restored?.content == item.change.originalContent) {
                        runCatching { snapshotStore.remove(workspace.id, item.snapshotId) }
                        ProjectBatchFileOutcome(item.change.relativePath, "RESTORED", "Исходное содержимое восстановлено и проверено.")
                    } else {
                        ProjectBatchFileOutcome(
                            item.change.relativePath, "RESTORE_FAILED",
                            "Поставщик не подтвердил восстановление. Снимок сохранён."
                        )
                    }
                }
            }
        }

    private fun digest(preview: ProjectBatchPatchPreview): String {
        val value = buildString {
            append(preview.workspaceId).append('\u0000')
            preview.changes.forEach {
                append(it.relativePath).append('\u0000')
                append(it.expectedRevision).append('\u0000')
                append(it.originalContent).append('\u0000')
                append(it.proposedContent).append('\u0000')
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val MAX_FILES = 20
        const val MAX_BATCH_BYTES = 8 * 1024 * 1024
        const val APPROVAL_TTL_MILLIS = 90_000L
    }
}
