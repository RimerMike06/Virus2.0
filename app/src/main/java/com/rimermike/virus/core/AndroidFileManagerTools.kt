package com.rimermike.virus.core

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.util.Locale

private class AndroidSafWorkspace(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("virus_selected_document_tree", Context.MODE_PRIVATE)
    fun root(): Uri? = prefs.getString("tree_uri", null)?.let { Uri.parse(it) }
    fun remember(uri: Uri, flags: Int) {
        val grants = flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try { app.contentResolver.takePersistableUriPermission(uri, grants) } catch (_: Exception) { }
        prefs.edit().putString("tree_uri", uri.toString()).apply()
    }
    fun rootDocument(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    fun children(parent: Uri, tree: Uri? = root()): List<Uri> {
        val activeTree = tree ?: throw IllegalStateException("Сначала выбери папку для файлового менеджера.")
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(activeTree, DocumentsContract.getDocumentId(parent))
        val result = mutableListOf<Uri>()
        app.contentResolver.query(childUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            while (cursor.moveToNext()) if (column >= 0) result += DocumentsContract.buildDocumentUriUsingTree(activeTree, cursor.getString(column))
        } ?: throw IllegalStateException("Источник не вернул список документов.")
        return result
    }
    fun name(uri: Uri): String {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index) ?: "без имени"
            }
        }
        return uri.lastPathSegment ?: "без имени"
    }
    fun mime(uri: Uri): String {
        app.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (index >= 0) return cursor.getString(index) ?: ""
            }
        }
        return app.contentResolver.getType(uri) ?: ""
    }
    fun find(path: String, tree: Uri? = root()): Uri {
        val activeTree = tree ?: throw IllegalStateException("Сначала выбери папку для файлового менеджера.")
        var current = rootDocument(activeTree)
        for (segment in path.trim().trim('/').split('/').filter { it.isNotBlank() }) {
            current = children(current, activeTree).firstOrNull { name(it).equals(segment, true) }
                ?: throw IllegalArgumentException("Не найден путь: " + path)
        }
        return current
    }
    fun rootName(): String = root()?.let { name(rootDocument(it)) } ?: "папка не выбрана"

    private fun lastModifiedMillis(uri: Uri): Long? {
        app.contentResolver.query(
            uri,
            arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null,
            null,
            null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return null
            val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            if (index < 0 || cursor.isNull(index)) return null
            return cursor.getLong(index).takeIf { it > 0L }
        }
        return null
    }

    private fun resourceIdentity(uri: Uri): String {
        val columns = arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        app.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                return columns.joinToString("") { column ->
                    val index = cursor.getColumnIndex(column)
                    val value = if (index < 0 || cursor.isNull(index)) "" else cursor.getString(index)
                    "${value.length}:$value"
                }
            }
        }
        throw IllegalStateException("Не удалось прочитать метаданные объекта: $uri")
    }

    private fun approvalTargetUris(arguments: Map<String, String>, operation: String, tree: Uri): List<Uri> =
        when (operation) {
            "folder_create" -> listOf(find(arguments["parent"].orEmpty(), tree))
            "file_rename" -> listOf(find(arguments["path"].orEmpty(), tree))
            "file_copy", "file_move" -> listOf(
                find(arguments["source"].orEmpty(), tree),
                find(arguments["destination"].orEmpty(), tree)
            )
            "file_batch_delete" -> arguments["paths"].orEmpty()
                .split('\n').map { it.trim() }.filter { it.isNotEmpty() }
                .sortedByDescending { it.count { ch -> ch == '/' } }
                .map { find(it, tree) }
            else -> throw IllegalArgumentException("Неизвестная операция файлового менеджера.")
        }

    fun bindApprovalArguments(arguments: Map<String, String>, operation: String): Map<String, String> {
        val tree = root() ?: error("Сначала выбери рабочую папку файлового менеджера.")
        val targets = approvalTargetUris(arguments, operation, tree)
        if (operation == "folder_create") {
            val requestedName = arguments["name"].orEmpty()
            require(validName(requestedName)) { "Недопустимое имя новой папки." }
            require(children(targets.single(), tree).none { name(it).equals(requestedName, ignoreCase = true) }) {
                "Папка с таким именем уже существует; создание не требуется."
            }
        }
        val label = when (operation) {
            "folder_create" -> "${name(targets.single())} / ${arguments["name"].orEmpty()} (новая папка)"
            "file_rename" -> "${name(targets.single())} → ${arguments["name"].orEmpty()}"
            "file_copy" -> "${name(targets[0])} → ${name(targets[1])} (копирование)"
            "file_move" -> "${name(targets[0])} → ${name(targets[1])} (перемещение)"
            "file_batch_delete" -> targets.joinToString(", ") { name(it) }
            else -> "объект файлового менеджера"
        }
        return arguments + mapOf(
            "__virus_workspace_tree" to tree.toString(),
            "__virus_target_uris" to targets.joinToString("\n") { it.toString() },
            "__virus_target_identities" to targets.joinToString("\n") {
                java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(resourceIdentity(it).toByteArray(Charsets.UTF_8))
            },
            "__virus_resource_name" to label,
            "__virus_resource_source" to name(rootDocument(tree))
        )
    }

    fun verifyApprovalArguments(
        arguments: Map<String, String>,
        operation: String,
        verifyIdentities: Boolean = true
    ): Uri {
        val expectedTree = arguments["__virus_workspace_tree"]
            ?: error("Рабочая папка не была зафиксирована при подтверждении.")
        require(root()?.toString() == expectedTree) {
            "Рабочая папка изменилась после подтверждения. Ничего не выполнено; повтори запрос."
        }
        val pinnedTree = Uri.parse(expectedTree)
        val expectedTargets = arguments["__virus_target_uris"]?.split('\n').orEmpty()
        val currentTargets = approvalTargetUris(arguments, operation, pinnedTree)
        require(expectedTargets.isNotEmpty() && currentTargets.map { it.toString() } == expectedTargets) {
            "Файловый объект или папка назначения изменились после подтверждения. Ничего не выполнено; повтори запрос."
        }
        if (verifyIdentities) {
            val expectedIdentities = arguments["__virus_target_identities"]?.split('\n').orEmpty()
                .map { encoded ->
                    runCatching {
                        String(java.util.Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
                    }.getOrElse { throw IllegalStateException("Не удалось прочитать зафиксированные метаданные объекта.") }
                }
            val currentIdentities = currentTargets.map { resourceIdentity(it) }
            require(expectedIdentities.isNotEmpty() && currentIdentities == expectedIdentities) {
                "Метаданные файла или папки изменились после подтверждения. Ничего не выполнено; повтори запрос."
            }
        }
        return pinnedTree
    }
    /**
     * Reconciles folder creation after a process interruption. The pinned workspace
     * and parent must still match. An exact child folder means the operation applied;
     * absence means the same previously approved operation can safely be retried.
     */
    fun recoverFolderCreate(arguments: Map<String, String>, claimedAtMillis: Long): ToolExecutionResult? = try {
        val pinnedTree = verifyApprovalArguments(arguments, "folder_create", verifyIdentities = false)
        val parentPath = arguments["parent"].orEmpty()
        val requestedName = arguments["name"].orEmpty()
        val parent = find(parentPath, pinnedTree)
        val matches = children(parent, pinnedTree).filter { name(it).equals(requestedName, ignoreCase = true) }
        when {
            matches.size > 1 -> null
            matches.size == 1 && isDirectory(matches.single()) -> {
                val createdOrModifiedAt = lastModifiedMillis(matches.single())
                if (createdOrModifiedAt == null || createdOrModifiedAt < claimedAtMillis) {
                    null
                } else {
                    ToolExecutionResult(true, "Папка «${name(matches.single())}» обнаружена после подтверждения. VIRUS проверил результат и не повторял действие.")
                }
            }
            matches.isNotEmpty() -> null
            else -> {
                val created = createFolder(parentPath, requestedName, pinnedTree)
                if (!isDirectory(created) || !name(created).equals(requestedName, ignoreCase = true)) {
                    null
                } else {
                    ToolExecutionResult(true, "Папка «${name(created)}» не была создана ранее; VIRUS безопасно повторил подтверждённое действие.")
                }
            }
        }
    } catch (_: Exception) {
        // Missing permission, changed workspace, stale parent or provider errors
        // are not evidence that the operation did not happen.
        null
    }

    fun createFolder(parentPath: String, folderName: String, tree: Uri? = root()): Uri {
        require(validName(folderName)) { "Недопустимое имя папки." }
        val parent = find(parentPath, tree)
        require(isDirectory(parent)) { "Указанный путь не является папкой." }
        require(children(parent, tree).none { name(it).equals(folderName, true) }) { "Объект с таким именем уже существует." }
        return DocumentsContract.createDocument(app.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, folderName)
            ?: throw IllegalStateException("Источник не создал папку.")
    }
    fun rename(path: String, newName: String, tree: Uri? = root()): Uri {
        require(validName(newName)) { "Недопустимое имя." }
        val target = find(path, tree)
        require(children(parentOf(target, tree), tree).none { it != target && name(it).equals(newName, true) }) { "Объект с таким именем уже существует." }
        return DocumentsContract.renameDocument(app.contentResolver, target, newName)
            ?: throw IllegalStateException("Источник не поддерживает переименование или операция не выполнена.")
    }
    fun copy(sourcePath: String, destinationFolderPath: String, newName: String?, tree: Uri? = root()): Uri {
        val source = find(sourcePath, tree)
        val destination = find(destinationFolderPath, tree)
        val sourcePathNormalized = sourcePath.trim().trim('/')
        val destinationPathNormalized = destinationFolderPath.trim().trim('/')
        require(sourcePathNormalized.isNotEmpty()) { "Корневую папку нельзя копировать." }
        require(!destinationPathNormalized.equals(sourcePathNormalized, true) &&
            !destinationPathNormalized.startsWith(sourcePathNormalized + "/", true)) {
            "Нельзя копировать папку внутрь самой себя."
        }
        require(isDirectory(destination)) { "Папка назначения не найдена." }
        val copied = DocumentsContract.copyDocument(app.contentResolver, source, destination)
            ?: throw IllegalStateException("Источник не поддерживает копирование.")
        if (!newName.isNullOrBlank() && name(copied) != newName) {
            require(validName(newName)) { "Недопустимое имя копии." }
            return DocumentsContract.renameDocument(app.contentResolver, copied, newName)
                ?: throw IllegalStateException("Копия создана, но переименовать её не удалось.")
        }
        return copied
    }
    fun move(sourcePath: String, destinationFolderPath: String, tree: Uri? = root()): Uri {
        val source = find(sourcePath, tree)
        val destination = find(destinationFolderPath, tree)
        require(isDirectory(destination)) { "Папка назначения не найдена." }
        val sourcePathNormalized = sourcePath.trim().trim('/')
        val destinationPathNormalized = destinationFolderPath.trim().trim('/')
        require(sourcePathNormalized.isNotEmpty()) { "Корневую папку нельзя переместить." }
        require(!destinationPathNormalized.equals(sourcePathNormalized, true) &&
            !destinationPathNormalized.startsWith(sourcePathNormalized + "/", true)) {
            "Нельзя переместить папку внутрь самой себя."
        }
        return DocumentsContract.moveDocument(app.contentResolver, source, parentOf(source, tree), destination)
            ?: throw IllegalStateException("Источник не поддерживает перемещение.")
    }
    fun search(query: String): List<String> {
        require(query.isNotBlank()) { "Укажи часть имени для поиска." }
        val tree = root() ?: throw IllegalStateException("Сначала выбери папку для файлового менеджера.")
        val results = mutableListOf<String>()
        var visited = 0
        fun walk(folder: Uri, prefix: String, depth: Int) {
            if (depth > 8 || visited >= 500 || results.size >= 100) return
            for (child in children(folder, tree)) {
                visited++
                val childName = name(child)
                val path = if (prefix.isEmpty()) childName else prefix + "/" + childName
                if (childName.contains(query, true)) results += path
                if (isDirectory(child)) walk(child, path, depth + 1)
                if (visited >= 500 || results.size >= 100) break
            }
        }
        walk(rootDocument(tree), "", 0)
        return results
    }
    fun list(path: String): List<String> {
        val folder = find(path)
        require(isDirectory(folder)) { "Указанный путь не является папкой." }
        return children(folder).map { (if (isDirectory(it)) "[ПАПКА] " else "[ФАЙЛ] ") + name(it) }
            .sortedBy { it.lowercase(Locale.ROOT) }
    }
    fun deleteMany(paths: List<String>, tree: Uri? = root()): Int {
        require(paths.isNotEmpty() && paths.size <= 50) { "Можно удалить от 1 до 50 объектов за операцию." }
        require(paths.map { it.trim().lowercase(Locale.ROOT) }.distinct().size == paths.size) {
            "Список содержит повторяющиеся пути."
        }
        val targets = paths.sortedByDescending { it.count { ch -> ch == '/' } }.map { find(it, tree) }
        require(targets.distinct().size == targets.size) { "Список содержит повторяющиеся объекты." }
        var deleted = 0
        for (uri in targets) {
            if (!DocumentsContract.deleteDocument(app.contentResolver, uri))
                throw IllegalStateException("Не удалось удалить «" + name(uri) + "». Удалено объектов: " + deleted + ".")
            deleted++
        }
        return deleted
    }
    private fun parentOf(uri: Uri, tree: Uri? = root()): Uri {
        val activeTree = tree ?: throw IllegalStateException("Папка не выбрана.")
        val targetId = DocumentsContract.getDocumentId(uri)
        fun locate(folder: Uri, depth: Int): Uri? {
            if (depth > 8) return null
            for (child in children(folder, activeTree)) {
                if (DocumentsContract.getDocumentId(child) == targetId) return folder
                if (isDirectory(child)) locate(child, depth + 1)?.let { return it }
            }
            return null
        }
        return locate(rootDocument(activeTree), 0)
            ?: throw IllegalArgumentException("Не удалось определить родительскую папку выбранного объекта.")
    }
    private fun isDirectory(uri: Uri): Boolean = mime(uri) == DocumentsContract.Document.MIME_TYPE_DIR
    private fun validName(name: String): Boolean = name.isNotBlank() && name.length <= 180 &&
        name != "." && name != ".." && !name.contains('/') && !name.contains('\\') && name.none { it.isISOControl() }
}

class AndroidFileListTool(context: Context) : AssistantTool {
    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_list", "List files and folders inside the user-selected SAF workspace. Optional path is relative to its root.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val path = arguments["path"].orEmpty()
        val entries = workspace.list(path)
        val heading = "Содержимое «" + (if (path.isBlank()) workspace.rootName() else path) + "» (" + entries.size + "):\n"
        ToolExecutionResult(true, heading + if (entries.isEmpty()) "Папка пуста." else entries.take(200).joinToString("\n") + if (entries.size > 200) "\n…показаны первые 200 объектов." else "")
    } catch (e: Exception) {
        ToolExecutionResult(false, "Не удалось показать папку: " + (e.message ?: e.javaClass.simpleName))
    }
}

class AndroidFolderCreateTool(context: Context) : AssistantTool {
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
        workspace.bindApprovalArguments(arguments, "folder_create")

    override fun recoverInterruptedExecution(arguments: Map<String, String>, claimedAtMillis: Long): ToolExecutionResult? =
        workspace.recoverFolderCreate(arguments, claimedAtMillis)

    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.folder_create", "Create a folder in the selected SAF workspace. Requires explicit confirmation.", ActionRisk.DESTRUCTIVE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Создание папки требует подтверждения.")
        return try {
            val pinnedTree = workspace.verifyApprovalArguments(arguments, "folder_create")
            val uri = workspace.createFolder(arguments["parent"].orEmpty(), arguments["name"].orEmpty(), pinnedTree)
            ToolExecutionResult(true, "Папка создана: " + workspace.name(uri) + ".")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось создать папку: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

class AndroidFileRenameTool(context: Context) : AssistantTool {
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
        workspace.bindApprovalArguments(arguments, "file_rename")

    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_rename", "Rename one object inside the selected SAF workspace. Requires explicit confirmation.", ActionRisk.DESTRUCTIVE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Переименование требует подтверждения.")
        return try {
            val pinnedTree = workspace.verifyApprovalArguments(arguments, "file_rename")
            val uri = workspace.rename(arguments["path"].orEmpty(), arguments["name"].orEmpty(), pinnedTree)
            ToolExecutionResult(true, "Объект переименован: " + workspace.name(uri) + ".")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось переименовать объект: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

class AndroidFileCopyTool(context: Context) : AssistantTool {
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
        workspace.bindApprovalArguments(arguments, "file_copy")

    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_copy", "Copy one file or folder inside the selected SAF workspace. Requires explicit confirmation.", ActionRisk.DESTRUCTIVE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Копирование требует подтверждения.")
        return try {
            val pinnedTree = workspace.verifyApprovalArguments(arguments, "file_copy")
            val uri = workspace.copy(arguments["source"].orEmpty(), arguments["destination"].orEmpty(), arguments["name"], pinnedTree)
            ToolExecutionResult(true, "Копия создана: " + workspace.name(uri) + ".")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось скопировать объект: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

class AndroidFileMoveTool(context: Context) : AssistantTool {
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
        workspace.bindApprovalArguments(arguments, "file_move")

    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_move", "Move one file or folder inside the selected SAF workspace. Requires explicit confirmation.", ActionRisk.DESTRUCTIVE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Перемещение требует подтверждения.")
        return try {
            val pinnedTree = workspace.verifyApprovalArguments(arguments, "file_move")
            val uri = workspace.move(arguments["source"].orEmpty(), arguments["destination"].orEmpty(), pinnedTree)
            ToolExecutionResult(true, "Объект перемещён: " + workspace.name(uri) + ".")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось переместить объект: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

class AndroidFileSearchTool(context: Context) : AssistantTool {
    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_search", "Search names recursively in the selected SAF workspace, with bounded traversal.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val matches = workspace.search(arguments["query"].orEmpty())
        ToolExecutionResult(true, if (matches.isEmpty()) "Совпадений не найдено." else "Найдено: " + matches.size + "\n" + matches.joinToString("\n"))
    } catch (e: Exception) {
        ToolExecutionResult(false, "Ошибка поиска: " + (e.message ?: e.javaClass.simpleName))
    }
}

class AndroidFileBatchDeleteTool(context: Context) : AssistantTool {
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
        workspace.bindApprovalArguments(arguments, "file_batch_delete")

    private val workspace = AndroidSafWorkspace(context)
    override val descriptor = AssistantToolDescriptor("android.file_batch_delete", "Delete 1 to 50 exact relative paths from the selected SAF workspace. Requires explicit one-time approval.", ActionRisk.DESTRUCTIVE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Пакетное удаление требует подтверждения.")
        return try {
            val paths = arguments["paths"].orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            val pinnedTree = workspace.verifyApprovalArguments(arguments, "file_batch_delete")
            val count = workspace.deleteMany(paths, pinnedTree)
            ToolExecutionResult(true, "Удалено объектов: " + count + ".")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Пакетное удаление завершилось ошибкой: " + (e.message ?: e.javaClass.simpleName))
        }
    }
}

object AndroidFileManagerToolPack {
    fun rememberTree(context: Context, uri: Uri, flags: Int) {
        AndroidSafWorkspace(context).remember(uri, flags)
    }

    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidFileListTool(context))
        registry.register(AndroidFolderCreateTool(context))
        registry.register(AndroidFileRenameTool(context))
        registry.register(AndroidFileCopyTool(context))
        registry.register(AndroidFileMoveTool(context))
        registry.register(AndroidFileSearchTool(context))
        registry.register(AndroidFileBatchDeleteTool(context))
    }
}
