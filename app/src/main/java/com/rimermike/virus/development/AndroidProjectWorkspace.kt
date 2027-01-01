package com.rimermike.virus.development

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * Keystore-encrypted persistence for project metadata.
 *
 * The stored tree URI is a reference to a user-granted SAF location. Removing a
 * record never deletes the referenced directory or its contents.
 */
class AndroidProjectWorkspaceStore(context: Context) : ProjectWorkspaceStore {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private val encryption = ApiCredentialStore(app)

    @Synchronized
    override fun get(projectId: String): ProjectWorkspace? =
        readAll().firstOrNull { it.id == projectId }

    @Synchronized
    override fun list(): List<ProjectWorkspace> = readAll().sortedBy { it.name.lowercase() }

    @Synchronized
    override fun save(workspace: ProjectWorkspace) {
        val updated = readAll().filterNot { it.id == workspace.id } + workspace
        persist(updated)
    }

    @Synchronized
    override fun removeMetadata(projectId: String): Boolean {
        val current = readAll()
        if (current.none { it.id == projectId }) return false
        persist(current.filterNot { it.id == projectId })
        return true
    }

    private fun readAll(): List<ProjectWorkspace> {
        val stored = preferences.getString(KEY_PROJECTS, null) ?: return emptyList()
        val plaintext = try {
            if (stored.startsWith(ENCRYPTED_PREFIX)) {
                encryption.decryptLocalData(stored.removePrefix(ENCRYPTED_PREFIX))
            } else {
                // Legacy plaintext is migrated immediately to encrypted storage.
                persistRaw(stored)
                stored
            }
        } catch (error: Exception) {
            throw IllegalStateException("Не удалось расшифровать список проектов; данные не перезаписаны.", error)
        }
        return try {
            val array = JSONArray(plaintext)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    runCatching {
                        ProjectWorkspace(
                            id = item.getString("id"),
                            name = item.getString("name"),
                            providerId = item.getString("providerId"),
                            rootReference = item.getString("rootReference"),
                            projectKind = runCatching {
                                ProjectKind.valueOf(item.optString("projectKind"))
                            }.getOrDefault(ProjectKind.UNKNOWN),
                            createdAtMillis = item.getLong("createdAtMillis"),
                            updatedAtMillis = item.getLong("updatedAtMillis"),
                            lastInspectedAtMillis = if (item.isNull("lastInspectedAtMillis")) null
                                else item.getLong("lastInspectedAtMillis")
                        )
                    }.getOrNull()?.let(::add)
                }
            }
        } catch (error: Exception) {
            throw IllegalStateException("Не удалось прочитать список проектов; данные не перезаписаны.", error)
        }
    }

    private fun persist(workspaces: List<ProjectWorkspace>) {
        val array = JSONArray()
        workspaces.forEach { workspace ->
            array.put(JSONObject()
                .put("id", workspace.id)
                .put("name", workspace.name)
                .put("providerId", workspace.providerId)
                .put("rootReference", workspace.rootReference)
                .put("projectKind", workspace.projectKind.name)
                .put("createdAtMillis", workspace.createdAtMillis)
                .put("updatedAtMillis", workspace.updatedAtMillis)
                .put("lastInspectedAtMillis", workspace.lastInspectedAtMillis ?: JSONObject.NULL))
        }
        persistRaw(array.toString())
    }

    private fun persistRaw(raw: String) {
        val encrypted = encryption.encryptLocalData(raw)
        check(preferences.edit().putString(KEY_PROJECTS, ENCRYPTED_PREFIX + encrypted).commit()) {
            "Не удалось сохранить список проектов."
        }
    }

    companion object {
        private const val PREFERENCES = "virus_project_workspaces"
        private const val KEY_PROJECTS = "projects"
        private const val ENCRYPTED_PREFIX = "keystore:v1:"
    }
}

/**
 * SAF tree provider for a project explicitly granted by the user.
 *
 * All lookups are resolved relative to the persisted tree URI. The provider does
 * not accept arbitrary filesystem paths or URIs from model-generated arguments.
 */
class AndroidSafProjectWorkspaceProvider(context: Context) : ProjectWorkspaceProvider {
    private val app = context.applicationContext
    override val providerId: String = PROVIDER_ID

    fun createWorkspace(
        id: String,
        name: String,
        treeUri: Uri,
        projectKind: ProjectKind = ProjectKind.UNKNOWN,
        nowMillis: Long = System.currentTimeMillis()
    ): ProjectWorkspace {
        require(DocumentsContract.isTreeUri(treeUri)) { "Нужно выбрать папку через системный выбор Android." }
        require(hasPersistedReadWriteGrant(treeUri)) {
            "Для выбранной папки не сохранены разрешения чтения и записи. Выбери её повторно."
        }
        val root = rootDocument(treeUri)
        require(isDirectory(root)) { "Выбранный объект не является папкой." }
        return ProjectWorkspace(
            id = id,
            name = name.trim(),
            providerId = providerId,
            rootReference = treeUri.toString(),
            projectKind = projectKind,
            createdAtMillis = nowMillis,
            updatedAtMillis = nowMillis
        )
    }

    override fun listEntries(
        workspace: ProjectWorkspace,
        relativeDirectory: String
    ): List<ProjectEntry> {
        val tree = treeFor(workspace)
        val parent = find(workspace, relativeDirectory, tree, allowRoot = true)
        require(isDirectory(parent)) { "Указанный путь не является папкой проекта." }
        return queryChildren(tree, parent).map { child ->
            ProjectEntry(
                relativePath = joinPath(relativeDirectory, child.name),
                isDirectory = child.mimeType == DocumentsContract.Document.MIME_TYPE_DIR,
                sizeBytes = child.size,
                modifiedAtMillis = child.modifiedAtMillis,
                revision = child.revision
            )
        }.sortedWith(compareBy<ProjectEntry> { !it.isDirectory }.thenBy { it.relativePath.lowercase() })
    }

    override fun readText(
        workspace: ProjectWorkspace,
        relativePath: String,
        maxBytes: Int
    ): ProjectTextDocument {
        require(maxBytes in 1..MAX_DOCUMENT_BYTES) { "Недопустимый лимит чтения документа." }
        val tree = treeFor(workspace)
        val path = ProjectPathPolicy.normalizeRelativePath(relativePath)
        val document = find(workspace, path, tree)
        require(!isDirectory(document)) { "Нельзя читать папку как текстовый файл." }
        val mime = mimeType(document)
        require(isSupportedText(path, mime)) {
            "Тип файла не распознан как исходный текст: ${mime.ifBlank { "неизвестный MIME" }}."
        }
        val bytes = readBounded(document, maxBytes)
        require(bytes.none { it == 0.toByte() }) { "Файл содержит нулевые байты и не считается текстовым." }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            throw IllegalArgumentException("Файл не является корректным UTF-8 текстом.")
        }
        return ProjectTextDocument(path, text, revision(document, bytes))
    }

    /**
     * SAF providers do not expose a portable atomic compare-and-swap operation.
     * We verify the expected revision immediately before opening the write stream,
     * but callers must treat provider failures during writing as potentially
     * ambiguous and must not automatically replay the operation.
     */
    override fun writeText(
        workspace: ProjectWorkspace,
        relativePath: String,
        content: String,
        expectedRevision: String?
    ): ProjectTextDocument {
        val path = ProjectPathPolicy.normalizeRelativePath(relativePath)
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_DOCUMENT_BYTES) { "Файл превышает лимит записи 1 МиБ." }
        require(bytes.none { it == 0.toByte() }) { "Нулевые байты в текстовых файлах запрещены." }
        val tree = treeFor(workspace)
        val existing = findOrNull(workspace, path, tree)

        val target = if (expectedRevision == null) {
            require(existing == null) { "Файл уже существует. Обновление требует актуальной ревизии." }
            val parentPath = path.substringBeforeLast('/', "")
            val fileName = path.substringAfterLast('/')
            val parent = find(workspace, parentPath, tree, allowRoot = true)
            require(isDirectory(parent)) { "Родительский путь не является папкой." }
            DocumentsContract.createDocument(app.contentResolver, parent, mimeFor(path), fileName)
                ?: throw IllegalStateException("Android не создал файл.")
        } else {
            val current = existing ?: throw IllegalStateException("Файл для обновления не найден.")
            require(!isDirectory(current)) { "Нельзя перезаписать папку." }
            val currentBytes = readBounded(current, MAX_DOCUMENT_BYTES)
            require(revision(current, currentBytes) == expectedRevision) {
                "Файл изменился после чтения. Запись отменена; перечитай его перед изменением."
            }
            current
        }

        app.contentResolver.openOutputStream(target, "wt")?.use { output ->
            output.write(bytes)
            output.flush()
        } ?: throw IllegalStateException("Источник Android не предоставил поток записи.")
        val writtenBytes = readBounded(target, MAX_DOCUMENT_BYTES)
        require(writtenBytes.contentEquals(bytes)) {
            "Источник не подтвердил полное совпадение записанного содержимого."
        }
        return ProjectTextDocument(path, content, revision(target, writtenBytes))
    }

    override fun createDirectory(workspace: ProjectWorkspace, relativePath: String): ProjectEntry {
        val path = ProjectPathPolicy.normalizeRelativePath(relativePath)
        val tree = treeFor(workspace)
        require(findOrNull(workspace, path, tree) == null) {
            "Объект с таким путём уже существует."
        }
        val parentPath = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val parent = find(workspace, parentPath, tree, allowRoot = true)
        require(isDirectory(parent)) { "Родительский путь не является папкой." }
        val created = DocumentsContract.createDocument(
            app.contentResolver,
            parent,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name
        ) ?: throw IllegalStateException("Android не создал папку.")
        // SAF does not guarantee immediate metadata visibility from every provider.
        // The created URI is confirmed; later listing will retrieve provider metadata.
        return ProjectEntry(path, true)
    }

    private data class ChildMetadata(
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val size: Long?,
        val modifiedAtMillis: Long?,
        val revision: String?
    )

    private fun treeFor(workspace: ProjectWorkspace): Uri {
        require(workspace.providerId == providerId) { "Для проекта выбран другой поставщик рабочей папки." }
        val tree = Uri.parse(workspace.rootReference)
        require(DocumentsContract.isTreeUri(tree)) { "Некорректная ссылка на рабочую папку." }
        require(hasPersistedReadWriteGrant(tree)) {
            "Разрешение на рабочую папку больше недоступно. Выбери её повторно."
        }
        return tree
    }

    private fun hasPersistedReadWriteGrant(tree: Uri): Boolean =
        app.contentResolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && it.isWritePermission
        }

    private fun rootDocument(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun find(
        workspace: ProjectWorkspace,
        relativePath: String,
        tree: Uri,
        allowRoot: Boolean = false
    ): Uri {
        val normalized = ProjectPathPolicy.normalizeRelativePath(relativePath, allowWorkspaceRoot = allowRoot)
        var current = rootDocument(tree)
        if (normalized.isEmpty()) return current
        for (segment in normalized.split('/')) {
            val matches = queryChildren(tree, current).filter { it.name == segment }
            require(matches.size == 1) {
                if (matches.isEmpty()) "Путь не найден в проекте: $normalized"
                else "В папке обнаружены неоднозначные имена: $segment"
            }
            current = matches.single().uri
        }
        return current
    }

    private fun findOrNull(workspace: ProjectWorkspace, relativePath: String, tree: Uri): Uri? {
        val normalized = ProjectPathPolicy.normalizeRelativePath(relativePath)
        var current = rootDocument(tree)
        for (segment in normalized.split('/')) {
            val matches = queryChildren(tree, current).filter { it.name == segment }
            if (matches.isEmpty()) return null
            require(matches.size == 1) { "В папке обнаружены неоднозначные имена: $segment" }
            current = matches.single().uri
        }
        return current
    }

    private fun queryChildren(tree: Uri, parent: Uri): List<ChildMetadata> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree,
            DocumentsContract.getDocumentId(parent)
        )
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val result = mutableListOf<ChildMetadata>()
        app.contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
            val idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            val modifiedColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            require(idColumn >= 0 && nameColumn >= 0 && mimeColumn >= 0) {
                "Поставщик документов вернул неполные метаданные."
            }
            while (cursor.moveToNext()) {
                require(result.size < MAX_DIRECTORY_ENTRIES) {
                    "В папке слишком много элементов для одного просмотра."
                }
                val id = cursor.getString(idColumn) ?: continue
                val name = cursor.getString(nameColumn) ?: continue
                val mime = cursor.getString(mimeColumn).orEmpty()
                val size = if (sizeColumn >= 0 && !cursor.isNull(sizeColumn)) cursor.getLong(sizeColumn).takeIf { it >= 0L } else null
                val modified = if (modifiedColumn >= 0 && !cursor.isNull(modifiedColumn)) cursor.getLong(modifiedColumn).takeIf { it > 0L } else null
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                result += ChildMetadata(uri, name, mime, size, modified, null)
            }
        } ?: throw IllegalStateException("Поставщик документов не вернул содержимое папки.")
        return result
    }

    private fun isDirectory(document: Uri): Boolean =
        mimeType(document) == DocumentsContract.Document.MIME_TYPE_DIR

    private fun mimeType(document: Uri): String {
        app.contentResolver.query(
            document,
            arrayOf(DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                if (index >= 0) return cursor.getString(index).orEmpty()
            }
        }
        return app.contentResolver.getType(document).orEmpty()
    }

    private fun readBounded(document: Uri, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
        app.contentResolver.openInputStream(document)?.use { input ->
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= maxBytes) { "Документ превышает разрешённый лимит чтения." }
                output.write(buffer, 0, count)
            }
        } ?: throw IllegalStateException("Не удалось открыть документ для чтения.")
        return output.toByteArray()
    }

    private fun revision(document: Uri, bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val id = DocumentsContract.getDocumentId(document)
        val idBytes = id.toByteArray(Charsets.UTF_8)
        val combined = ByteArray(idBytes.size + digest.size)
        idBytes.copyInto(combined)
        digest.copyInto(combined, idBytes.size)
        return MessageDigest.getInstance("SHA-256").digest(combined)
            .joinToString("") { "%02x".format(it) }
    }

    private fun isSupportedText(path: String, mime: String): Boolean {
        val normalizedMime = mime.substringBefore(';').trim().lowercase()
        if (normalizedMime.startsWith("text/")) return true
        if (normalizedMime in setOf(
                "application/json", "application/xml", "application/javascript",
                "application/x-yaml", "application/yaml", "application/toml"
            )) return true
        return path.substringAfterLast('.', "").lowercase() in SOURCE_EXTENSIONS
    }

    private fun mimeFor(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "kt", "java", "py", "js", "ts", "sh", "cpp", "c", "h", "hpp", "kts", "gradle",
        "css", "html", "xml", "json", "yaml", "yml", "toml", "properties", "md", "txt" -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun joinPath(parent: String, child: String): String =
        if (parent.isBlank()) ProjectPathPolicy.normalizeRelativePath(child)
        else ProjectPathPolicy.normalizeRelativePath("$parent/$child")

    companion object {
        const val PROVIDER_ID = "android.saf.tree.v1"
        const val MAX_DOCUMENT_BYTES = 1_048_576
        private const val MAX_DIRECTORY_ENTRIES = 5_000
        private val SOURCE_EXTENSIONS = setOf(
            "kt", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "scss",
            "json", "xml", "yaml", "yml", "toml", "gradle", "kts", "properties",
            "md", "txt", "sh", "bash", "c", "h", "cpp", "hpp", "cmake", "make",
            "gitignore", "sql", "rs", "go", "rb", "php"
        )
    }
}
