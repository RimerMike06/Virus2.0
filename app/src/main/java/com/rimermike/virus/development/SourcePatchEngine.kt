package com.rimermike.virus.development

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One exact textual replacement. The expected occurrence count prevents a broad or
 * ambiguous replacement from silently changing more code than the plan intended.
 */
data class ProjectTextReplacement(
    val oldText: String,
    val newText: String,
    val expectedOccurrences: Int = 1
) {
    init {
        require(oldText.isNotEmpty()) { "Текст для поиска не может быть пустым." }
        require(expectedOccurrences in 1..10_000) { "Недопустимое число ожидаемых совпадений." }
        require(oldText.length <= MAX_REPLACEMENT_CHARS && newText.length <= MAX_REPLACEMENT_CHARS) {
            "Один фрагмент изменения слишком большой."
        }
    }

    companion object {
        const val MAX_REPLACEMENT_CHARS = 256_000
    }
}

/** Immutable preview bound to one workspace, file revision and exact proposed content. */
data class ProjectPatchPreview internal constructor(
    val workspaceId: String,
    val relativePath: String,
    val expectedRevision: String,
    val originalContent: String,
    val proposedContent: String,
    val replacements: Int,
    val changed: Boolean,
    val summary: String
)

/** Durable recovery data. A null appliedRevision means the write outcome is not yet recorded. */
data class ProjectPatchSnapshot(
    val relativePath: String,
    val originalContent: String,
    val appliedRevision: String?,
    val originalRevision: String,
    val operationId: String = UUID.randomUUID().toString(),
    val operationKind: String = "SINGLE",
    val createdAtMillis: Long = System.currentTimeMillis(),
    val restoredAtMillis: Long? = null,
    val restoredRevision: String? = null,
    val operationFileCount: Int = 1,
    /** Exact content verified after apply; null for legacy or ambiguous snapshots. */
    val appliedContent: String? = null,
)

data class ProjectPatchApproval internal constructor(internal val nonce: String)

data class ProjectPatchRestorePreview internal constructor(
    val workspaceId: String,
    val snapshotId: String,
    val relativePath: String,
    val expectedCurrentRevision: String,
    val currentContent: String,
    val originalContent: String
)

data class ProjectPatchApplyResult(
    val document: ProjectTextDocument,
    val snapshotId: String,
    /** Null means the file write succeeded but finalizing the durable snapshot needs recovery. */
    val snapshot: ProjectPatchSnapshot?
)

data class ProjectPatchRestoreResult(
    val document: ProjectTextDocument,
    val snapshotRemoved: Boolean
)

/**
 * Safe textual patch workflow. Approval grants are one-use, short-lived and bound to
 * the workspace, path, source revision, exact proposed content and operation kind.
 */
class SourcePatchEngine(
    private val provider: ProjectWorkspaceProvider,
    private val snapshotStore: ProjectPatchSnapshotStore,
    private val maxDocumentBytes: Int = DEFAULT_MAX_DOCUMENT_BYTES,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Grant(
        val digest: String,
        val expiresAtMillis: Long,
        val operation: String
    )

    private val grants = ConcurrentHashMap<String, Grant>()

    init {
        require(maxDocumentBytes in 1..MAX_DOCUMENT_BYTES)
    }

    fun preview(
        workspace: ProjectWorkspace,
        relativePath: String,
        expectedRevision: String,
        replacements: List<ProjectTextReplacement>
    ): ProjectPatchPreview {
        require(expectedRevision.isNotBlank()) { "Для подготовки изменения нужна ревизия файла." }
        require(replacements.isNotEmpty()) { "План изменения не содержит замен." }
        require(replacements.size <= MAX_REPLACEMENTS) { "Слишком много замен в одном изменении." }

        val path = ProjectPathPolicy.normalizeRelativePath(relativePath)
        val current = provider.readText(workspace, path, maxDocumentBytes)
        require(current.revision == expectedRevision) {
            "Файл изменился после чтения. Обнови контекст и подготовь изменение заново."
        }

        var proposed = current.content
        replacements.forEachIndexed { index, replacement ->
            val occurrences = countOccurrences(proposed, replacement.oldText)
            require(occurrences == replacement.expectedOccurrences) {
                "Замена ${index + 1}: найдено совпадений $occurrences, ожидалось ${replacement.expectedOccurrences}. Изменение не подготовлено."
            }
            proposed = proposed.replace(replacement.oldText, replacement.newText)
            require(proposed.toByteArray(Charsets.UTF_8).size <= maxDocumentBytes) {
                "Результат изменения превышает допустимый размер файла."
            }
        }
        return ProjectPatchPreview(
            workspaceId = workspace.id,
            relativePath = path,
            expectedRevision = current.revision,
            originalContent = current.content,
            proposedContent = proposed,
            replacements = replacements.size,
            changed = proposed != current.content,
            summary = buildSummary(current.content, proposed, replacements.size)
        )
    }

    /** Prepares an exact-content replacement, used to restore any retained historical version. */
    fun previewContent(
        workspace: ProjectWorkspace,
        relativePath: String,
        expectedRevision: String,
        targetContent: String
    ): ProjectPatchPreview {
        require(expectedRevision.isNotBlank()) { "Для подготовки изменения нужна ревизия файла." }
        require(targetContent.toByteArray(Charsets.UTF_8).size <= maxDocumentBytes) {
            "Выбранная историческая версия превышает допустимый размер файла."
        }
        val path = ProjectPathPolicy.normalizeRelativePath(relativePath)
        val current = provider.readText(workspace, path, maxDocumentBytes)
        require(current.revision == expectedRevision) {
            "Файл изменился. Обнови его состояние и подготовь восстановление заново."
        }
        return ProjectPatchPreview(
            workspaceId = workspace.id,
            relativePath = path,
            expectedRevision = current.revision,
            originalContent = current.content,
            proposedContent = targetContent,
            replacements = 1,
            changed = current.content != targetContent,
            summary = buildSummary(current.content, targetContent, 1)
        )
    }

    /** Called only by the explicit confirmation UI after displaying this exact preview. */
    fun approve(preview: ProjectPatchPreview, userConfirmed: Boolean): ProjectPatchApproval {
        require(userConfirmed) { "Подтверждение не получено." }
        require(preview.changed) { "Нет изменений для подтверждения." }
        return issueGrant("apply", patchDigest(preview))
    }

    fun apply(
        workspace: ProjectWorkspace,
        preview: ProjectPatchPreview,
        approval: ProjectPatchApproval
    ): ProjectPatchApplyResult {
        require(preview.workspaceId == workspace.id) { "Предварительный просмотр относится к другому проекту." }
        consumeGrant(approval, "apply", patchDigest(preview))
        require(preview.changed) { "Изменение не содержит отличий; запись не требуется." }

        val latest = provider.readText(workspace, preview.relativePath, maxDocumentBytes)
        require(latest.revision == preview.expectedRevision && latest.content == preview.originalContent) {
            "Файл изменился после предварительного просмотра. Запись отменена; подготовь новый preview."
        }

        // Persist the original before opening the provider's write stream. If the
        // provider then fails ambiguously, the pending snapshot remains available.
        val snapshotId = snapshotStore.save(
            workspace.id,
            ProjectPatchSnapshot(
                relativePath = preview.relativePath,
                originalContent = preview.originalContent,
                appliedRevision = null,
                originalRevision = preview.expectedRevision
            )
        )
        val written = provider.writeText(
            workspace = workspace,
            relativePath = preview.relativePath,
            content = preview.proposedContent,
            expectedRevision = preview.expectedRevision
        )
        val verified = provider.readText(workspace, preview.relativePath, maxDocumentBytes)
        require(verified.content == preview.proposedContent) {
            "Поставщик не подтвердил точное содержимое после записи. Снимок сохранён для восстановления."
        }
        val finalized = runCatching {
            snapshotStore.markApplied(workspace.id, snapshotId, verified.revision, verified.content)
        }.getOrNull()
        return ProjectPatchApplyResult(verified, snapshotId, finalized)
    }

    /** Loads a stored snapshot and verifies that the patched revision is still current. */
    fun prepareRestore(workspace: ProjectWorkspace, snapshotId: String): ProjectPatchRestorePreview {
        val snapshot = requireNotNull(snapshotStore.get(workspace.id, snapshotId)) {
            "Снимок восстановления не найден."
        }
        require(snapshot.restoredAtMillis == null) { "Эта операция уже отменена. Повторное восстановление запрещено." }
        val appliedRevision = requireNotNull(snapshot.appliedRevision) {
            "Снимок сохранён до записи, но результат применения ещё не подтверждён. Сначала проверь состояние файла."
        }
        val latest = provider.readText(workspace, snapshot.relativePath, maxDocumentBytes)
        require(latest.revision == appliedRevision) {
            "Файл изменился после применения патча. Автоматическое восстановление отменено."
        }
        return ProjectPatchRestorePreview(
            workspaceId = workspace.id,
            snapshotId = snapshotId,
            relativePath = snapshot.relativePath,
            expectedCurrentRevision = appliedRevision,
            currentContent = latest.content,
            originalContent = snapshot.originalContent
        )
    }

    /** Called only after the user has reviewed and confirmed this exact restoration. */
    fun approveRestore(
        preview: ProjectPatchRestorePreview,
        userConfirmed: Boolean
    ): ProjectPatchApproval {
        require(userConfirmed) { "Подтверждение восстановления не получено." }
        return issueGrant("restore", restoreDigest(preview))
    }

    fun restore(
        workspace: ProjectWorkspace,
        preview: ProjectPatchRestorePreview,
        approval: ProjectPatchApproval
    ): ProjectPatchRestoreResult {
        require(preview.workspaceId == workspace.id) { "Предпросмотр восстановления относится к другому проекту." }
        consumeGrant(approval, "restore", restoreDigest(preview))
        val snapshot = requireNotNull(snapshotStore.get(workspace.id, preview.snapshotId)) {
            "Снимок восстановления больше не существует."
        }
        require(snapshot.appliedRevision == preview.expectedCurrentRevision &&
            snapshot.relativePath == preview.relativePath &&
            snapshot.originalContent == preview.originalContent) {
            "Снимок изменился после подтверждения. Подготовь восстановление заново."
        }
        val latest = provider.readText(workspace, preview.relativePath, maxDocumentBytes)
        require(latest.revision == preview.expectedCurrentRevision &&
            latest.content == preview.currentContent) {
            "Файл изменился после подтверждения восстановления. Запись отменена."
        }
        provider.writeText(
            workspace = workspace,
            relativePath = preview.relativePath,
            content = preview.originalContent,
            expectedRevision = preview.expectedCurrentRevision
        )
        // Keep the recovery snapshot unless a fresh read confirms the exact original bytes.
        val restored = provider.readText(workspace, preview.relativePath, maxDocumentBytes)
        require(restored.content == preview.originalContent) {
            "Поставщик не подтвердил восстановленное содержимое. Резервный снимок сохранён."
        }
        val retained = runCatching {
            snapshotStore.markRestored(workspace.id, preview.snapshotId, restored.revision)
            true
        }.getOrDefault(false)
        return ProjectPatchRestoreResult(restored, !retained)
    }

    private fun issueGrant(operation: String, digest: String): ProjectPatchApproval {
        val nonce = UUID.randomUUID().toString()
        grants[nonce] = Grant(digest, clock() + APPROVAL_TTL_MILLIS, operation)
        return ProjectPatchApproval(nonce)
    }

    private fun consumeGrant(approval: ProjectPatchApproval, operation: String, digest: String) {
        val grant = grants.remove(approval.nonce)
            ?: throw IllegalStateException("Подтверждение уже использовано или недействительно.")
        require(grant.operation == operation && grant.digest == digest && grant.expiresAtMillis >= clock()) {
            "Подтверждение просрочено или не соответствует этому изменению."
        }
    }

    private fun patchDigest(preview: ProjectPatchPreview): String = sha256(buildString {
        append("patch\u0000").append(preview.workspaceId).append('\u0000')
        append(preview.relativePath).append('\u0000').append(preview.expectedRevision).append('\u0000')
        append(preview.originalContent).append('\u0000').append(preview.proposedContent)
    })

    private fun restoreDigest(preview: ProjectPatchRestorePreview): String = sha256(buildString {
        append("restore\u0000").append(preview.workspaceId).append('\u0000')
        append(preview.snapshotId).append('\u0000').append(preview.relativePath).append('\u0000')
        append(preview.expectedCurrentRevision).append('\u0000')
        append(preview.currentContent).append('\u0000').append(preview.originalContent)
    })

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun countOccurrences(source: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val index = source.indexOf(needle, from)
            if (index < 0) return count
            count++
            from = index + needle.length
        }
    }

    private fun buildSummary(before: String, after: String, replacementCount: Int): String {
        val beforeLines = before.lines()
        val afterLines = after.lines()
        val changedBefore = beforeLines.zip(afterLines).count { (left, right) -> left != right } +
            kotlin.math.abs(beforeLines.size - afterLines.size)
        return "Операций замены: $replacementCount; ориентировочно затронуто строк: $changedBefore."
    }

    companion object {
        const val DEFAULT_MAX_DOCUMENT_BYTES = 1_048_576
        const val MAX_DOCUMENT_BYTES = 1_048_576
        const val MAX_REPLACEMENTS = 128
        const val APPROVAL_TTL_MILLIS = 90_000L
    }
}
