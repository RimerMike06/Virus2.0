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

/** One member of a reviewed whole-operation undo, bound to its current revision. */
data class ProjectBatchUndoFile(
    val snapshotId: String,
    val snapshot: ProjectPatchSnapshot,
    val expectedCurrentRevision: String,
    val currentContent: String,
    val alreadyOriginal: Boolean = false
)

data class ProjectBatchUndoPreview internal constructor(
    val workspaceId: String,
    val operationId: String,
    val files: List<ProjectBatchUndoFile>
)

data class ProjectBatchUndoApproval internal constructor(internal val nonce: String)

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
    private val undoGrants = ConcurrentHashMap<String, Grant>()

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
                        createdAtMillis = operationCreatedAt,
                        operationFileCount = selected.size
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
                snapshotStore.markApplied(workspace.id, item.snapshotId, verified.revision, item.change.proposedContent)
            } catch (error: Exception) {
                // A provider can fail after opening its output stream. Inspect the file
                // before deciding whether compensation is safe or even necessary.
                val observed = runCatching {
                    provider.readText(workspace, item.change.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
                }.getOrNull()
                if (observed?.content == item.change.proposedContent) {
                    if (applied.none { it.snapshotId == item.snapshotId }) applied += item
                    runCatching { snapshotStore.markApplied(workspace.id, item.snapshotId, observed.revision, item.change.proposedContent) }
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

    /**
     * Builds one whole-operation undo preview. Every member must still be exactly at
     * the revision recorded after the original batch; no partial selection is allowed.
     */
    fun previewUndo(workspace: ProjectWorkspace, operationId: String): ProjectBatchUndoPreview {
        require(operationId.isNotBlank()) { "Не указан ID пакетной операции." }
        val matching = snapshotStore.listIds(workspace.id).mapNotNull { id ->
            val snapshot = snapshotStore.get(workspace.id, id) ?: return@mapNotNull null
            if (snapshot.operationId == operationId) id to snapshot else null
        }
        require(matching.isNotEmpty()) { "Не найдены снимки этой пакетной операции." }
        require(matching.all { it.second.operationKind == "BATCH" }) { "Запись не является пакетной операцией." }
        val expectedCount = matching.first().second.operationFileCount
        require(expectedCount in 1..MAX_FILES && matching.all { it.second.operationFileCount == expectedCount } && matching.size == expectedCount) {
            "История пакетной операции неполная или повреждена. Общая отмена заблокирована."
        }
        val pending = matching.filter { it.second.restoredAtMillis == null }
        require(pending.isNotEmpty()) { "Все файлы этой пакетной операции уже отменены." }
        require(pending.size <= MAX_FILES) { "Пакетная операция превышает допустимое число файлов." }
        val files = pending.map { (id, snapshot) ->
            val appliedRevision = requireNotNull(snapshot.appliedRevision) {
                "Для файла «${snapshot.relativePath}» не подтверждена ревизия применения. Общая отмена заблокирована."
            }
            val current = provider.readText(workspace, snapshot.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            val alreadyOriginal = current.content == snapshot.originalContent
            require(alreadyOriginal || current.revision == appliedRevision) {
                "Файл «${snapshot.relativePath}» изменился после пакетной операции. Ни один файл не был восстановлен."
            }
            ProjectBatchUndoFile(id, snapshot, current.revision, current.content, alreadyOriginal)
        }.sortedBy { it.snapshot.relativePath }
        return ProjectBatchUndoPreview(workspace.id, operationId, files)
    }
    fun approveUndo(preview: ProjectBatchUndoPreview, userConfirmed: Boolean): ProjectBatchUndoApproval {
        require(userConfirmed) { "Подтверждение общей отмены не получено." }
        require(preview.files.isNotEmpty())
        val nonce = UUID.randomUUID().toString()
        undoGrants[nonce] = Grant(undoDigest(preview), clock() + APPROVAL_TTL_MILLIS)
        return ProjectBatchUndoApproval(nonce)
    }

    /** Revalidates the complete group before the first write, then restores sequentially. */
    fun undo(
        workspace: ProjectWorkspace,
        preview: ProjectBatchUndoPreview,
        approval: ProjectBatchUndoApproval
    ): ProjectBatchPatchResult {
        require(preview.workspaceId == workspace.id) { "Операция относится к другому проекту." }
        val grant = undoGrants.remove(approval.nonce)
            ?: throw IllegalStateException("Подтверждение уже использовано или недействительно.")
        require(grant.expiresAt >= clock() && grant.digest == undoDigest(preview)) {
            "Подтверждение просрочено или данные операции изменились."
        }
        // All snapshots and all current revisions are checked before any file is written.
        preview.files.forEach { item ->
            val stored = requireNotNull(snapshotStore.get(workspace.id, item.snapshotId)) {
                "Резервная копия файла «${item.snapshot.relativePath}» недоступна. Отмена всей группы остановлена."
            }
            require(stored.operationId == preview.operationId && stored.restoredAtMillis == null &&
                stored.appliedRevision == item.snapshot.appliedRevision &&
                stored.operationFileCount == item.snapshot.operationFileCount &&
                stored.originalContent == item.snapshot.originalContent) {
                "Запись истории для «${item.snapshot.relativePath}» изменилась. Отмена остановлена."
            }
            val latest = provider.readText(workspace, item.snapshot.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            require(latest.revision == item.expectedCurrentRevision && latest.content == item.currentContent &&
                (item.alreadyOriginal && latest.content == stored.originalContent ||
                    !item.alreadyOriginal && latest.revision == stored.appliedRevision)) {
                "Файл «${item.snapshot.relativePath}» изменился после предпросмотра. Ни один файл не был восстановлен."
            }
        }
        val outcomes = mutableListOf<ProjectBatchFileOutcome>()
        for (item in preview.files) {
            try {
                if (item.alreadyOriginal) {
                    snapshotStore.markRestored(workspace.id, item.snapshotId, item.expectedCurrentRevision)
                    outcomes += ProjectBatchFileOutcome(item.snapshot.relativePath, "RESTORED", "Исходное содержимое уже на месте; состояние операции зафиксировано.")
                    continue
                }
                provider.writeText(
                    workspace, item.snapshot.relativePath, item.snapshot.originalContent, item.expectedCurrentRevision
                )
                val restored = provider.readText(workspace, item.snapshot.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
                require(restored.content == item.snapshot.originalContent) {
                    "Проверка восстановленного содержимого не пройдена."
                }
                snapshotStore.markRestored(workspace.id, item.snapshotId, restored.revision)
                outcomes += ProjectBatchFileOutcome(item.snapshot.relativePath, "RESTORED", "Исходное содержимое восстановлено и проверено.")
            } catch (error: Exception) {
                val observed = runCatching {
                    provider.readText(workspace, item.snapshot.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
                }.getOrNull()
                val recovered = if (observed?.content == item.snapshot.originalContent) {
                    runCatching { snapshotStore.markRestored(workspace.id, item.snapshotId, observed.revision) }.isSuccess
                } else false
                outcomes += ProjectBatchFileOutcome(
                    item.snapshot.relativePath, if (recovered) "RESTORED" else "RESTORE_FAILED",
                    if (recovered) "Исходное содержимое обнаружено после неоднозначной ошибки записи и подтверждено."
                    else error.message ?: "Ошибка при восстановлении файла."
                )
                preview.files.drop(outcomes.size).forEach { pending ->
                    outcomes += ProjectBatchFileOutcome(
                        pending.snapshot.relativePath, "NOT_ATTEMPTED",
                        "Не записывался: предыдущий файл не удалось безопасно восстановить."
                    )
                }
                val complete = outcomes.all { it.status == "RESTORED" }
                return ProjectBatchPatchResult(
                    if (complete) ProjectBatchPatchStatus.RESTORED else ProjectBatchPatchStatus.RESTORATION_INCOMPLETE,
                    outcomes, preview.files.map { it.snapshotId },
                    if (complete) "Все файлы операции восстановлены и проверены, несмотря на неоднозначную ошибку записи."
                    else "Общая отмена прервана. Часть файлов могла быть восстановлена; оставшиеся снимки сохранены. Проверь состояние каждого файла."
                )
            }
        }
        return ProjectBatchPatchResult(
            ProjectBatchPatchStatus.RESTORED, outcomes, preview.files.map { it.snapshotId },
            "Пакетная операция отменена. Восстановлены и проверены все файлы: ${outcomes.size}."
        )
    }

    private fun undoDigest(preview: ProjectBatchUndoPreview): String = sha256(buildString {
        append(preview.workspaceId).append('\u0000').append(preview.operationId).append('\u0000')
        preview.files.forEach { item ->
            append(item.snapshotId).append('\u0000').append(item.snapshot.relativePath).append('\u0000')
            append(item.snapshot.appliedRevision).append('\u0000').append(item.expectedCurrentRevision).append('\u0000')
            append(item.currentContent).append('\u0000').append(item.snapshot.originalContent).append('\u0000')
        }
    })

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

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
