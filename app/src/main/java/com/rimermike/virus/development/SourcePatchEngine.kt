package com.rimermike.virus.development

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

/** Immutable preview bound to the exact file revision from which it was prepared. */
data class ProjectPatchPreview internal constructor(
    val relativePath: String,
    val expectedRevision: String,
    val originalContent: String,
    val proposedContent: String,
    val replacements: Int,
    val changed: Boolean,
    val summary: String
)

/** Recoverable original text plus the revision produced by the applied patch. */
data class ProjectPatchSnapshot(
    val relativePath: String,
    val originalContent: String,
    val appliedRevision: String,
    val originalRevision: String
)

/** Result of a successful, revision-checked source write. */
data class ProjectPatchApplyResult(
    val document: ProjectTextDocument,
    val snapshot: ProjectPatchSnapshot
)

/**
 * Safe textual patch workflow. Preview is side-effect free. Apply requires an
 * explicit approval flag from the caller and re-reads the target before writing.
 *
 * The provider remains responsible for its own revision check. Providers such as
 * Android SAF cannot guarantee atomic compare-and-swap, so an error after opening
 * a write stream remains an unknown outcome and must never be auto-retried.
 */
class SourcePatchEngine(
    private val provider: ProjectWorkspaceProvider,
    private val maxDocumentBytes: Int = DEFAULT_MAX_DOCUMENT_BYTES
) {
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
        val changed = proposed != current.content
        return ProjectPatchPreview(
            relativePath = path,
            expectedRevision = current.revision,
            originalContent = current.content,
            proposedContent = proposed,
            replacements = replacements.size,
            changed = changed,
            summary = buildSummary(current.content, proposed, replacements.size)
        )
    }

    /**
     * Call only after the central approval gate has approved this exact preview.
     * Passing false guarantees that no provider write is attempted.
     */
    fun apply(
        workspace: ProjectWorkspace,
        preview: ProjectPatchPreview,
        userApproved: Boolean
    ): ProjectPatchApplyResult {
        require(userApproved) { "Запись отменена: пользователь не подтвердил предварительный просмотр." }
        require(preview.changed) { "Изменение не содержит отличий; запись не требуется." }

        val latest = provider.readText(workspace, preview.relativePath, maxDocumentBytes)
        require(latest.revision == preview.expectedRevision) {
            "Файл изменился после предварительного просмотра. Запись отменена; подготовь новый preview."
        }
        require(latest.content == preview.originalContent) {
            "Содержимое файла не совпадает с исходным снимком. Запись отменена."
        }

        // If a provider reports an exception after opening its output stream, the
        // caller must report an unknown outcome and must not replay this operation.
        val written = provider.writeText(
            workspace = workspace,
            relativePath = preview.relativePath,
            content = preview.proposedContent,
            expectedRevision = preview.expectedRevision
        )
        val snapshot = ProjectPatchSnapshot(
            relativePath = preview.relativePath,
            originalContent = preview.originalContent,
            appliedRevision = written.revision,
            originalRevision = preview.expectedRevision
        )
        return ProjectPatchApplyResult(written, snapshot)
    }

    /**
     * Restores snapshot content only if the file still has the revision created by
     * the corresponding patch. A later user edit therefore blocks restoration.
     */
    fun restore(
        workspace: ProjectWorkspace,
        snapshot: ProjectPatchSnapshot,
        expectedCurrentRevision: String
    ): ProjectTextDocument {
        require(expectedCurrentRevision == snapshot.appliedRevision) {
            "Для восстановления требуется ревизия, созданная исходным изменением."
        }
        val latest = provider.readText(workspace, snapshot.relativePath, maxDocumentBytes)
        require(latest.revision == snapshot.appliedRevision) {
            "Файл изменился после применения патча. Автоматическое восстановление отменено."
        }
        return provider.writeText(
            workspace = workspace,
            relativePath = snapshot.relativePath,
            content = snapshot.originalContent,
            expectedRevision = snapshot.appliedRevision
        )
    }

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
        return "Файл: изменяется; операций замены: $replacementCount; ориентировочно затронуто строк: $changedBefore."
    }

    companion object {
        const val DEFAULT_MAX_DOCUMENT_BYTES = 1_048_576
        const val MAX_DOCUMENT_BYTES = 1_048_576
        const val MAX_REPLACEMENTS = 128
    }
}
