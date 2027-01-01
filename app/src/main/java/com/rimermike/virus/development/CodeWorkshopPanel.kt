package com.rimermike.virus.development

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rimermike.virus.VirusApplication
import java.text.DateFormat
import java.util.Date

/**
 * Embedded, collapsible Code Workshop surface for the main VIRUS screen.
 *
 * The first usable slice provides project selection, SAF-backed directory
 * navigation, bounded text-file editing, and revision-aware explicit saves.
 * It never executes project content.
 */
/** Complete original and proposed text for one member of a multi-file AI change. */
data class ProjectBatchFileProposal(
    val relativePath: String,
    val originalContent: String,
    val proposedContent: String
)

data class ProjectBatchProposal(
    val workspaceId: String,
    val files: List<ProjectBatchFileProposal>
)
class CodeWorkshopPanel(
    context: Context,
    private val onAddProject: () -> Unit,
    private val onActiveDocumentChanged: (ProjectWorkspace?, ProjectTextDocument?) -> Unit = { _, _ -> }
) : LinearLayout(context) {

    private val app = context.applicationContext as VirusApplication
    private val secondary = Color.rgb(166, 180, 199)
    private val primary = Color.rgb(240, 244, 250)
    private val surface = Color.rgb(18, 25, 38)
    private val body = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
    }
    private val projectLabel = text("Проект не выбран", 14, primary, true)
    private val pathLabel = text("Корень проекта", 12, secondary)
    private val entries = LinearLayout(context).apply { orientation = VERTICAL }
    private val editorTitle = text("Редактор", 13, primary, true)
    private val editor = EditText(context).apply {
        setTextColor(primary)
        setHintTextColor(secondary)
        setBackgroundColor(Color.rgb(10, 15, 24))
        gravity = Gravity.TOP or Gravity.START
        textSize = 13f
        typeface = android.graphics.Typeface.MONOSPACE
        inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        minLines = 8
        maxLines = 18
        isVerticalScrollBarEnabled = true
    }
    private var expanded = false
    private var selectedProject: ProjectWorkspace? = null
    private var currentDirectory = ""
    private var openedDocument: ProjectTextDocument? = null

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        setBackgroundColor(Color.rgb(25, 33, 47))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            addView(text("CODE WORKSHOP", 14, primary, true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(text("⌄", 22, secondary, true))
            setOnClickListener { setExpanded(!expanded) }
        }
        addView(header)
        addView(text("Рабочая область разработки VIRUS", 12, secondary))
        body.visibility = View.GONE
        addView(body)
        buildBody()
        editor.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) { publishActiveDocument() }
        })
    }

    private fun publishActiveDocument() {
        val project = selectedProject
        val document = openedDocument
        onActiveDocumentChanged(project, if (project != null && document != null)
            document.copy(content = editor.text?.toString().orEmpty()) else null)
    }

    private fun buildBody() {
        body.removeAllViews()
        body.addView(projectLabel)
        val projectActions = LinearLayout(context).apply { orientation = HORIZONTAL }
        projectActions.addView(actionButton("Выбрать проект") { chooseProject() },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        projectActions.addView(actionButton("＋ Добавить") { onAddProject() },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        body.addView(projectActions)
        body.addView(pathLabel)
        body.addView(actionButton("← В корень проекта") {
            currentDirectory = ""
            refreshEntries()
        })
        body.addView(entries)
        body.addView(editorTitle)
        body.addView(editor, LayoutParams(LayoutParams.MATCH_PARENT, dp(210)))
        body.addView(actionButton("Сохранить изменения") { saveDocument() })
        body.addView(actionButton("История изменений и восстановление") { showRecoveryCenter() })
        body.addView(text(
            "Файлы открываются как текст. Сохранение проверяет ревизию, чтобы не перезаписать незамеченные внешние изменения.",
            11, secondary
        ))
    }

    private fun setExpanded(value: Boolean) {
        expanded = value
        body.visibility = if (value) View.VISIBLE else View.GONE
        if (value) {
            if (selectedProject == null) refreshProjectSummary()
            if (selectedProject != null) refreshEntries()
        }
    }

    private fun chooseProject() {
        if (hasUnsavedChanges()) {
            AlertDialog.Builder(context)
                .setTitle("Есть несохранённые изменения")
                .setMessage("Сначала сохрани открытый файл или откажись от изменений.")
                .setPositiveButton("Отказаться") { _, _ -> showProjectChooser() }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        showProjectChooser()
    }

    private fun showProjectChooser() {
        val projects = runCatching { app.projectWorkspaceStore.list() }.getOrElse {
            showMessage("Не удалось получить проекты: ${it.message ?: it.javaClass.simpleName}")
            return
        }
        if (projects.isEmpty()) {
            showMessage("Проектов пока нет. Нажми «Добавить», чтобы выбрать папку проекта.")
            return
        }
        AlertDialog.Builder(context)
            .setTitle("Проекты Code Workshop")
            .setItems(projects.map { it.name }.toTypedArray()) { _, index ->
                selectedProject = projects[index]
                currentDirectory = ""
                openedDocument = null
                editor.setText("")
                publishActiveDocument()
                refreshProjectSummary()
                refreshEntries()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun refreshProjectSummary() {
        projectLabel.text = selectedProject?.let { "Проект: ${it.name}  •  ${it.projectKind}" }
            ?: "Проект не выбран"
    }

    private fun refreshEntries() {
        val project = selectedProject ?: return
        pathLabel.text = if (currentDirectory.isBlank()) "Путь: /" else "Путь: /$currentDirectory"
        entries.removeAllViews()
        val result = runCatching { app.projectWorkspaceProvider.listEntries(project, currentDirectory) }
        val files = result.getOrElse {
            entries.addView(text("Не удалось прочитать папку: ${it.message ?: it.javaClass.simpleName}", 12, secondary))
            return
        }
        if (files.isEmpty()) {
            entries.addView(text("Папка пуста.", 12, secondary))
            return
        }
        files.forEach { entry ->
            val name = entry.relativePath.substringAfterLast('/')
            val prefix = if (entry.isDirectory) "📁  " else "📄  "
            entries.addView(actionButton(prefix + name) {
                if (entry.isDirectory) {
                    currentDirectory = entry.relativePath
                    refreshEntries()
                } else {
                    openDocument(project, entry.relativePath)
                }
            })
        }
    }

    private fun openDocument(project: ProjectWorkspace, path: String) {
        if (hasUnsavedChanges()) {
            AlertDialog.Builder(context)
                .setTitle("Есть несохранённые изменения")
                .setMessage("Открыть другой файл без сохранения текущих изменений?")
                .setPositiveButton("Открыть без сохранения") { _, _ -> readDocument(project, path) }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        readDocument(project, path)
    }

    private fun readDocument(project: ProjectWorkspace, path: String) {
        val document = runCatching {
            app.projectWorkspaceProvider.readText(project, path, MAX_EDITOR_BYTES)
        }.getOrElse {
            showMessage("Не удалось открыть файл: ${it.message ?: it.javaClass.simpleName}")
            return
        }
        selectedProject = project
        openedDocument = document
        editorTitle.text = "Редактор • ${document.relativePath}"
        editor.setText(document.content)
        editor.setSelection(editor.text.length)
        publishActiveDocument()
    }

    private fun hasUnsavedChanges(): Boolean =
        openedDocument?.content != null && editor.text?.toString() != openedDocument?.content

    /**
     * Displays a complete-file proposal from the assistant. Nothing is written
     * until the user explicitly confirms against the document's original revision.
     */
    fun offerAiProposal(relativePath: String, expectedContent: String, proposedContent: String) {
        val project = selectedProject
        val original = openedDocument
        if (project == null || original == null || original.relativePath != relativePath ||
            editor.text?.toString() != expectedContent) {
            showMessage("Предложение относится к другому файлу. Открой исходный файл и повтори запрос.")
            return
        }
        if (proposedContent == original.content) {
            showMessage("ИИ не предложил изменений: содержимое совпадает с исходным файлом.")
            return
        }
        val preview = buildProposalPreview(original.content, proposedContent)
        AlertDialog.Builder(context)
            .setTitle("Предложение VIRUS • " + original.relativePath)
            .setMessage(preview)
            .setPositiveButton("Применить в редактор") { _, _ ->
                editor.setText(proposedContent)
                editor.setSelection(editor.text.length)
                showMessage("Изменения загружены в редактор, но ещё не сохранены. Проверь их и нажми «Сохранить изменения».")
            }
            .setNegativeButton("Отклонить", null)
            .show()
    }

    /** Reviews and applies one multi-file proposal with one explicit confirmation. */
    fun offerAiBatchProposal(proposal: ProjectBatchProposal) {
        val proposals = proposal.files
        val project = selectedProject
        if (project == null) {
            showMessage("Сначала выбери проект в Code Workshop.")
            return
        }
        if (project.id != proposal.workspaceId) {
            showMessage("Предложение подготовлено для другого проекта. Выбери соответствующий проект и повтори запрос.")
            return
        }
        if (hasUnsavedChanges()) {
            showMessage("Сначала сохрани или отмени изменения открытого файла. Пакетное изменение работает с версиями файлов на диске.")
            return
        }
        val prepared = runCatching {
            require(proposals.isNotEmpty() && proposals.size <= ProjectBatchPatchEngine.MAX_FILES) {
                "Недопустимое количество файлов в предложении."
            }
            require(proposals.map { ProjectPathPolicy.normalizeRelativePath(it.relativePath) }.distinct().size == proposals.size) {
                "В предложении повторяются пути файлов."
            }
            proposals.map { proposal ->
                val path = ProjectPathPolicy.normalizeRelativePath(proposal.relativePath)
                require(proposal.originalContent != proposal.proposedContent) { "В файле " + path + " нет изменений." }
                val current = app.projectWorkspaceProvider.readText(project, path, ProjectBatchFileChange.MAX_FILE_BYTES)
                require(current.content == proposal.originalContent) {
                    "Файл " + path + " изменился после подготовки предложения. Запроси обновлённый вариант."
                }
                ProjectBatchFileChange(path, current.revision, current.content, proposal.proposedContent)
            }
        }.getOrElse {
            showMessage("Пакет не подготовлен: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val preview = runCatching { app.batchPatchEngine.preview(project, prepared) }.getOrElse {
            showMessage("Не удалось проверить весь пакет: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val excluded = linkedSetOf<String>()
        val scroll = ScrollView(context)
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        content.addView(text(
            "Проект: " + project.name + "\nФайлов в пакете: " + preview.fileCount +
                "\nСними отметку с файлов, которые нужно исключить. Ни один файл не будет записан до подтверждения всего пакета.",
            13, primary, true
        ))
        preview.changes.forEach { change ->
            val check = CheckBox(context).apply {
                text = change.relativePath
                isChecked = true
                setTextColor(primary)
                textSize = 13f
                setOnCheckedChangeListener { _, checked ->
                    if (checked) excluded.remove(change.relativePath) else excluded.add(change.relativePath)
                }
            }
            content.addView(check)
            val diff = buildProposalPreview(change.originalContent, change.proposedContent)
            val visibleDiff = diff.take(MAX_BATCH_FILE_PREVIEW_CHARS)
            content.addView(text(
                visibleDiff + if (diff.length > visibleDiff.length) "\n… preview сокращён; полное содержимое файла будет проверено перед записью." else "",
                11, secondary
            ))
        }
        content.addView(text(
            "При ошибке записи VIRUS попытается восстановить уже изменённые файлы. Android SAF не гарантирует атомарность; при конфликте исходные снимки сохраняются для восстановления.",
            11, secondary
        ))
        scroll.addView(content)
        AlertDialog.Builder(context)
            .setTitle("Единый preview • " + preview.fileCount + " файлов")
            .setView(scroll)
            .setPositiveButton("Применить пакет") { _, _ ->
                val result = runCatching {
                    val approval = app.batchPatchEngine.approve(preview, userConfirmed = true)
                    app.batchPatchEngine.apply(project, preview, approval, excluded)
                }
                result.onSuccess { outcome ->
                    val details = outcome.outcomes.joinToString("\n") {
                        it.relativePath + ": " + it.status + " — " + it.detail
                    }
                    showMessage(outcome.message + if (details.isBlank()) "" else "\n\n" + details)
                    if (outcome.status == ProjectBatchPatchStatus.APPLIED) {
                        val activePath = openedDocument?.relativePath
                        if (activePath != null && outcome.outcomes.any { it.relativePath == activePath }) {
                            readDocument(project, activePath)
                        }
                        refreshEntries()
                    }
                }.onFailure {
                    showMessage("Пакет не применён: " + (it.message ?: it.javaClass.simpleName))
                }
            }
            .setNegativeButton("Отменить", null)
            .show()
    }
    private fun buildProposalPreview(before: String, after: String): String {
        val oldLines = before.lines()
        val newLines = after.lines()
        var prefix = 0
        while (prefix < oldLines.size && prefix < newLines.size &&
            oldLines[prefix] == newLines[prefix]) prefix++
        var suffix = 0
        while (suffix < oldLines.size - prefix && suffix < newLines.size - prefix &&
            oldLines[oldLines.lastIndex - suffix] == newLines[newLines.lastIndex - suffix]) suffix++
        val removed = oldLines.subList(prefix, oldLines.size - suffix)
        val added = newLines.subList(prefix, newLines.size - suffix)
        return buildString {
            append("Изменения с ").append(prefix + 1).append("-й строки.\n")
            append("− Удалено строк: ").append(removed.size).append("\n")
            append("+ Добавлено строк: ").append(added.size).append("\n\n")
            removed.take(MAX_PREVIEW_LINES).forEach { append("− ").append(it).append("\n") }
            if (removed.size > MAX_PREVIEW_LINES) append("… ещё строк: ").append(removed.size - MAX_PREVIEW_LINES).append("\n")
            added.take(MAX_PREVIEW_LINES).forEach { append("+ ").append(it).append("\n") }
            if (added.size > MAX_PREVIEW_LINES) append("… ещё строк: ").append(added.size - MAX_PREVIEW_LINES).append("\n")
            append("\nПолный текст будет помещён в редактор только после подтверждения. Сохранение на диск — отдельным действием.")
        }
    }

    /** Lists durable patch snapshots and only offers restore when the recorded applied revision is still current. */
    private fun showRecoveryCenter() {
        val project = selectedProject ?: run {
            showMessage("Сначала выбери проект в Code Workshop.")
            return
        }
        val ids = runCatching { app.projectPatchSnapshotStore.listIds(project.id) }.getOrElse {
            showMessage("Не удалось прочитать резервные копии: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val scroll = ScrollView(context)
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        content.addView(text(
            "Проект: " + project.name + "\nРезервные копии хранят исходное содержимое в зашифрованном виде. Восстановление доступно только при совпадении текущей ревизии с ревизией, записанной после изменения.",
            12, secondary
        ))
        if (ids.isEmpty()) {
            content.addView(text("Сохранённых резервных копий нет.", 13, primary))
        }
        val orderedIds = ids.sortedByDescending { id ->
            runCatching { app.projectPatchSnapshotStore.get(project.id, id)?.createdAtMillis ?: 0L }.getOrDefault(0L)
        }
        val shownOperations = linkedSetOf<String>()
        orderedIds.forEach { id ->
            val snapshot = runCatching { app.projectPatchSnapshotStore.get(project.id, id) }.getOrNull()
            if (snapshot == null) {
                content.addView(text("Снимок " + id + ": не удалось расшифровать или прочитать.", 12, secondary))
                return@forEach
            }
            if (shownOperations.add(snapshot.operationId)) {
                val date = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date(snapshot.createdAtMillis))
                content.addView(text(
                    "Операция • " + date + " • " + if (snapshot.operationKind == "BATCH") "пакетное изменение" else if (snapshot.operationKind == "SINGLE") "изменение файла" else "старая резервная копия",
                    12, primary, true
                ))
                if (snapshot.operationKind == "BATCH") {
                    val groupHasPendingFiles = ids.any { candidateId ->
                        runCatching {
                            app.projectPatchSnapshotStore.get(project.id, candidateId)?.let {
                                it.operationId == snapshot.operationId && it.restoredAtMillis == null
                            } == true
                        }.getOrDefault(false)
                    }
                    if (groupHasPendingFiles) {
                        content.addView(actionButton("Отменить всю пакетную операцию") {
                            prepareBatchUndo(project, snapshot.operationId)
                        })
                    }
                }
            }
            val current = runCatching {
                app.projectWorkspaceProvider.readText(project, snapshot.relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
            }.getOrNull()
            val state = when {
                snapshot.restoredAtMillis != null -> if (current?.revision == snapshot.restoredRevision) "Операция отменена: исходная версия всё ещё на месте." else "Операция ранее отменена, но файл после этого снова изменился."
                current == null -> "Файл недоступен. Автоматическое восстановление заблокировано."
                current.content == snapshot.originalContent && snapshot.operationKind == "BATCH" -> "Исходное содержимое уже на месте. Оно будет учтено при общей отмене пакетной операции." 
                current.content == snapshot.originalContent -> "Исходное содержимое уже на месте. Снимок можно удалить."
                snapshot.appliedRevision == null -> "Результат записи не был зафиксирован. Состояние неоднозначно; автоматический откат запрещён."
                current.revision == snapshot.appliedRevision -> "Ревизия совпадает. Можно безопасно подготовить восстановление."
                else -> "После применения файл изменился. Конфликт; автоматическое восстановление запрещено."
            }
            val item = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            item.addView(text(snapshot.relativePath, 13, primary, true))
            item.addView(text(state, 11, secondary))
            item.addView(actionButton("История версий и сравнение") {
                showFileVersionHistory(project, snapshot.relativePath)
            })
            item.addView(text("ID снимка: " + id.take(8) + " • Исходная ревизия: " + snapshot.originalRevision.take(16), 10, secondary))
            when {
                snapshot.restoredAtMillis != null -> {
                    item.addView(actionButton("Просмотреть сохранённую исходную версию") {
                        AlertDialog.Builder(context)
                            .setTitle("Исходная версия • " + snapshot.relativePath)
                            .setMessage(snapshot.originalContent.take(12_000) +
                                if (snapshot.originalContent.length > 12_000) "\n… показана только часть текста." else "")
                            .setPositiveButton("Закрыть", null)
                            .show()
                    })
                }
                current != null && current.content == snapshot.originalContent && snapshot.operationKind == "BATCH" -> {
                    item.addView(text("Исходное содержимое уже на месте. Снимок сохранён как часть общей пакетной операции.", 11, secondary))
                    item.addView(actionButton("Просмотреть сохранённую исходную версию") {
                        AlertDialog.Builder(context)
                            .setTitle("Исходная версия • " + snapshot.relativePath)
                            .setMessage(snapshot.originalContent.take(12_000) +
                                if (snapshot.originalContent.length > 12_000) "\n… показана только часть текста." else "")
                            .setPositiveButton("Закрыть", null)
                            .show()
                    })
                }
                current != null && current.content == snapshot.originalContent -> {
                    item.addView(actionButton("Удалить уже не нужный снимок") {
                        val removed = runCatching { app.projectPatchSnapshotStore.remove(project.id, id) }.getOrDefault(false)
                        showMessage(if (removed) "Снимок удалён. Файл не изменялся." else "Не удалось удалить снимок.")
                        showRecoveryCenter()
                    })
                }
                current != null && snapshot.appliedRevision != null && current.revision == snapshot.appliedRevision -> {
                    item.addView(actionButton("Просмотреть и восстановить") {
                        prepareSnapshotRestore(project, id, snapshot.relativePath)
                    })
                }
                else -> {
                    item.addView(actionButton("Показать сохранённый оригинал") {
                        AlertDialog.Builder(context)
                            .setTitle("Резервная копия • " + snapshot.relativePath)
                            .setMessage(snapshot.originalContent.take(12_000) +
                                if (snapshot.originalContent.length > 12_000) "\n… показана только часть текста." else "")
                            .setPositiveButton("Закрыть", null)
                            .show()
                    })
                }
            }
            content.addView(item)
        }
        scroll.addView(content)
        AlertDialog.Builder(context)
            .setTitle("Восстановление проекта")
            .setView(scroll)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private data class HistoricalFileVersion(
        val label: String,
        val revision: String,
        val content: String,
        val createdAtMillis: Long,
        val operationKind: String,
        val operationId: String,
        val snapshotId: String,
        val restoredAtMillis: Long?
    )

    /** Displays every retained historical version; live file content is never mislabeled as history. */
    private fun showFileVersionHistory(project: ProjectWorkspace, relativePath: String) {
        val versions = runCatching {
            app.projectPatchSnapshotStore.listIds(project.id).mapNotNull { id ->
                app.projectPatchSnapshotStore.get(project.id, id)?.let { id to it }
            }.filter { it.second.relativePath == relativePath }.flatMap { (snapshotId, snapshot) ->
                buildList {
                    add(HistoricalFileVersion(
                        "Исходная",
                        snapshot.originalRevision,
                        snapshot.originalContent,
                        snapshot.createdAtMillis,
                        snapshot.operationKind,
                        snapshot.operationId,
                        snapshotId,
                        snapshot.restoredAtMillis
                    ))
                    val applied = snapshot.appliedContent
                    val appliedRevision = snapshot.appliedRevision
                    if (applied != null && appliedRevision != null) {
                        add(HistoricalFileVersion(
                            "После изменения",
                            appliedRevision,
                            applied,
                            snapshot.createdAtMillis,
                            snapshot.operationKind,
                            snapshot.operationId,
                            snapshotId,
                            snapshot.restoredAtMillis
                        ))
                    }
                }
            }.distinctBy { it.revision + "\u0000" + it.content }
                .sortedWith(compareByDescending<HistoricalFileVersion> { it.createdAtMillis }.thenByDescending { it.revision })
        }.getOrElse {
            showMessage("Не удалось прочитать историю файла: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        if (versions.isEmpty()) {
            showMessage("Для этого файла пока нет сохранённых исторических версий.")
            return
        }
        val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val scroll = ScrollView(context)
        val list = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        list.addView(text("Исторических состояний: " + versions.size, 12, secondary, true))
        versions.forEachIndexed { index, version ->
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(8), dp(9), dp(8), dp(9))
                setBackgroundColor(if (index % 2 == 0) surface else Color.rgb(23, 31, 46))
            }
            val status = if (version.restoredAtMillis != null) " • операция впоследствии отменена" else ""
            card.addView(text(
                (index + 1).toString() + ". " + version.label + status,
                13, primary, true
            ))
            val operationLabel = when (version.operationKind) {
                "SINGLE" -> "Изменение одного файла"
                "BATCH" -> "Пакетное изменение"
                "LEGACY" -> "Старая запись истории"
                else -> version.operationKind
            }
            val restoredLabel = version.restoredAtMillis?.let {
                "\nОтменена: " + dateFormat.format(Date(it))
            }.orEmpty()
            card.addView(text(
                dateFormat.format(Date(version.createdAtMillis)) +
                    " • " + operationLabel +
                    "\nРевизия: " + version.revision.take(20) +
                    "\nОперация: " + version.operationId.take(12) + restoredLabel,
                10, secondary
            ))
            card.addView(actionButton("Просмотреть содержимое") {
                val content = version.content
                AlertDialog.Builder(context)
                    .setTitle(version.label + " • " + relativePath)
                    .setMessage(content.take(20_000) +
                        if (content.length > 20_000) "\n… показана только часть текста." else "")
                    .setPositiveButton("Закрыть", null)
                    .show()
            })
            if (versions.size > 1) {
                card.addView(actionButton("Сравнить с другой версией") {
                    val candidates = versions.filterIndexed { otherIndex, _ -> otherIndex != index }
                    AlertDialog.Builder(context)
                        .setTitle("Выбери вторую версию")
                        .setItems(candidates.map {
                            dateFormat.format(Date(it.createdAtMillis)) + " • " + it.label +
                                " • " + it.revision.take(10)
                        }.toTypedArray()) { _, selected ->
                            showVersionComparison(project, relativePath, version, candidates[selected])
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                })
            }
            card.addView(actionButton("Восстановить эту версию") {
                prepareHistoricalVersionRestore(project, relativePath, version)
            })
            list.addView(card)
        }
        scroll.addView(list)
        AlertDialog.Builder(context)
            .setTitle("История файла • " + relativePath)
            .setView(scroll)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun showVersionComparison(
        project: ProjectWorkspace,
        relativePath: String,
        first: HistoricalFileVersion,
        second: HistoricalFileVersion
    ) {
        val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val diff = buildProposalPreview(first.content, second.content)
        AlertDialog.Builder(context)
            .setTitle("Сравнение версий • " + relativePath)
            .setMessage(
                "Первая: " + first.label + " • " + dateFormat.format(Date(first.createdAtMillis)) +
                    "\nВторая: " + second.label + " • " + dateFormat.format(Date(second.createdAtMillis)) +
                    "\n\n" + diff
            )
            .setPositiveButton("Восстановить вторую") { _, _ ->
                prepareHistoricalVersionRestore(project, relativePath, second)
            }
            .setNeutralButton("Восстановить первую") { _, _ ->
                prepareHistoricalVersionRestore(project, relativePath, first)
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    /** Restores a retained version by creating a new, separately recoverable patch operation. */
    private fun prepareHistoricalVersionRestore(
        project: ProjectWorkspace,
        relativePath: String,
        version: HistoricalFileVersion
    ) {
        val current = runCatching {
            app.projectWorkspaceProvider.readText(project, relativePath, ProjectBatchFileChange.MAX_FILE_BYTES)
        }.getOrElse {
            showMessage("Не удалось прочитать текущий файл: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val preview = runCatching {
            app.sourcePatchEngine.previewContent(project, relativePath, current.revision, version.content)
        }.getOrElse {
            showMessage("Не удалось подготовить восстановление версии: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        if (!preview.changed) {
            showMessage("Выбранная версия уже совпадает с текущим содержимым файла.")
            return
        }
        val diff = buildProposalPreview(preview.originalContent, preview.proposedContent)
        AlertDialog.Builder(context)
            .setTitle("Восстановить выбранную версию?")
            .setMessage(
                "Файл: " + relativePath + "\nВерсия: " + version.label +
                    "\n\n" + diff +
                    "\n\nТекущее содержимое будет сохранено как новая запись истории. " +
                    "Существующие версии не удаляются. Перед записью ревизия будет проверена повторно."
            )
            .setPositiveButton("Подтвердить восстановление") { _, _ ->
                val result = runCatching {
                    val approval = app.sourcePatchEngine.approve(preview, userConfirmed = true)
                    app.sourcePatchEngine.apply(project, preview, approval)
                }
                result.onSuccess { applied ->
                    val message = if (applied.snapshot != null)
                        "Выбранная версия восстановлена и проверена. Текущее содержимое сохранено в истории."
                    else
                        "Файл записан и проверен, но финализация новой записи истории не удалась. Резервный снимок сохранён."
                    showMessage(message)
                    if (openedDocument?.relativePath == relativePath) readDocument(project, relativePath)
                    showRecoveryCenter()
                }.onFailure {
                    showMessage("Восстановление версии остановлено: " + (it.message ?: it.javaClass.simpleName))
                    showRecoveryCenter()
                }
            }
            .setNegativeButton("Не восстанавливать", null)
            .show()
    }

    private fun prepareBatchUndo(project: ProjectWorkspace, operationId: String) {
        val preview = runCatching { app.batchPatchEngine.previewUndo(project, operationId) }.getOrElse {
            showMessage("Общая отмена недоступна: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val diff = buildString {
            append("Файлов к восстановлению: ").append(preview.files.size).append("\n")
            preview.files.forEachIndexed { index, item ->
                append("\n").append(index + 1).append(". ").append(item.snapshot.relativePath).append("\n")
                append(buildProposalPreview(item.currentContent, item.snapshot.originalContent)).append("\n")
            }
        }.let { if (it.length > 28_000) it.take(28_000) + "\n… общий diff усечён для отображения." else it }
        AlertDialog.Builder(context)
            .setTitle("Отменить пакетную операцию целиком?")
            .setMessage(
                diff + "\nПеред записью VIRUS повторно проверит ревизии всех файлов. " +
                    "Если хотя бы один файл изменился, отмена будет остановлена до первой записи. " +
                    "SAF не гарантирует атомарную запись: при системной ошибке часть файлов может успеть восстановиться."
            )
            .setPositiveButton("Отменить всю операцию") { _, _ ->
                val result = runCatching {
                    val approval = app.batchPatchEngine.approveUndo(preview, userConfirmed = true)
                    app.batchPatchEngine.undo(project, preview, approval)
                }
                result.onSuccess { undoResult ->
                    showMessage(undoResult.message)
                    openedDocument?.relativePath?.let { openPath ->
                        if (preview.files.any { it.snapshot.relativePath == openPath }) readDocument(project, openPath)
                    }
                    showRecoveryCenter()
                }.onFailure {
                    showMessage("Общая отмена остановлена: " + (it.message ?: it.javaClass.simpleName))
                    showRecoveryCenter()
                }
            }
            .setNegativeButton("Не отменять", null)
            .show()
    }
    private fun prepareSnapshotRestore(project: ProjectWorkspace, snapshotId: String, path: String) {
        val preview = runCatching { app.sourcePatchEngine.prepareRestore(project, snapshotId) }.getOrElse {
            showMessage("Восстановление недоступно: " + (it.message ?: it.javaClass.simpleName))
            return
        }
        val diff = buildProposalPreview(preview.currentContent, preview.originalContent)
        AlertDialog.Builder(context)
            .setTitle("Восстановить исходную версию?")
            .setMessage("Файл: " + path + "\n\n" + diff +
                "\nБудет заменена только эта версия файла. Если ревизия изменится до подтверждения, операция будет отменена.")
            .setPositiveButton("Восстановить файл") { _, _ ->
                val result = runCatching {
                    val approval = app.sourcePatchEngine.approveRestore(preview, userConfirmed = true)
                    app.sourcePatchEngine.restore(project, preview, approval)
                }
                result.onSuccess { restored ->
                    val message = if (!restored.snapshotRemoved) "Исходное содержимое восстановлено. Запись об операции сохранена в истории."
                        else "Содержимое восстановлено, но не удалось обновить статус истории. Резервный снимок сохранён."
                    showMessage(message)
                    if (openedDocument?.relativePath == path) readDocument(project, path)
                    showRecoveryCenter()
                }.onFailure {
                    showMessage("Восстановление отменено: " + (it.message ?: it.javaClass.simpleName))
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
    private fun saveDocument() {
        val project = selectedProject ?: run {
            showMessage("Сначала выбери проект.")
            return
        }
        val original = openedDocument ?: run {
            showMessage("Сначала открой текстовый файл.")
            return
        }
        val updatedContent = editor.text?.toString().orEmpty()
        if (updatedContent == original.content) {
            showMessage("Изменений для сохранения нет.")
            return
        }
        AlertDialog.Builder(context)
            .setTitle("Сохранить файл?")
            .setMessage(
                "Будет изменён файл «" + original.relativePath + "». " +
                    "Текущее содержимое и новая версия будут сохранены в истории изменений."
            )
            .setPositiveButton("Сохранить") { _, _ ->
                val result = runCatching {
                    val preview = app.sourcePatchEngine.previewContent(
                        project,
                        original.relativePath,
                        original.revision,
                        updatedContent
                    )
                    val approval = app.sourcePatchEngine.approve(preview, userConfirmed = true)
                    app.sourcePatchEngine.apply(project, preview, approval)
                }
                result.onSuccess { applied ->
                    openedDocument = applied.document
                    editor.setText(applied.document.content)
                    publishActiveDocument()
                    showMessage(
                        if (applied.snapshot != null)
                            "Файл сохранён и проверен. Обе версии добавлены в историю."
                        else
                            "Файл записан и проверен, но финализация истории не удалась. Предварительный снимок сохранён."
                    )
                }.onFailure {
                    showMessage(
                        "Не удалось сохранить файл: " +
                            (it.message ?: it.javaClass.simpleName) +
                            ". Проверь состояние файла перед повторной попыткой."
                    )
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun actionButton(caption: String, action: () -> Unit) = Button(context).apply {
        text = caption
        isAllCaps = false
        textSize = 13f
        setOnClickListener { action() }
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(3), dp(5), dp(3), dp(5))
        }

    private fun showMessage(message: String) {
        AlertDialog.Builder(context).setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_EDITOR_BYTES = 256 * 1024
        private const val MAX_PREVIEW_LINES = 80
        private const val MAX_BATCH_FILE_PREVIEW_CHARS = 5_000
    }
}
