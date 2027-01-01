package com.rimermike.virus.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/** SAF-backed tools operate only on a document explicitly selected by the user. */
class AndroidSelectedFileTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("virus_selected_document", Context.MODE_PRIVATE)

    override val descriptor = AssistantToolDescriptor(
        "android.file_read",
        "Read text from the document most recently selected by the user through Android's Storage Access Framework.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val raw = prefs.getString("uri", null)
            ?: return ToolExecutionResult(false, "Сначала выбери файл через системную кнопку «Выбрать файл и прочитать».")
        return try {
            val uri = Uri.parse(raw)
            val name = queryName(uri)
            val mime = app.contentResolver.getType(uri)
                ?: return ToolExecutionResult(false, "Не удалось определить тип файла. Для безопасности чтение неизвестных и бинарных форматов запрещено.")
            val normalizedMime = mime.substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
            val supportedMimeTypes = setOf(
                "application/json",
                "application/xml",
                "application/yaml",
                "application/x-yaml",
                "application/csv",
                "text/csv"
            )
            if (!normalizedMime.startsWith("text/") && normalizedMime !in supportedMimeTypes) {
                return ToolExecutionResult(
                    false,
                    "Файл «$name» имеет тип $mime. Сейчас поддерживается только текст: text/*, JSON, XML, YAML и CSV. Бинарные файлы и PDF не читаются."
                )
            }
            val text = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val output = StringBuilder()
                val buffer = CharArray(2_048)
                while (output.length <= 12_000) {
                    val remaining = 12_001 - output.length
                    val count = reader.read(buffer, 0, minOf(buffer.size, remaining))
                    if (count < 0) break
                    output.append(buffer, 0, count)
                }
                output.toString()
            } ?: return ToolExecutionResult(false, "Не удалось открыть выбранный документ.")
            val truncated = text.length > 12_000
            ToolExecutionResult(true, buildString {
                append("Файл: ").append(name)
                append("\nТип: ").append(mime)
                append("\nСодержимое (UTF-8):\n").append(text.take(12_000))
                if (truncated) append("\n…текст обрезан до 12 000 символов.")
            })
        } catch (e: Exception) {
            ToolExecutionResult(false, "Ошибка чтения выбранного файла: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun queryName(uri: Uri): String {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index) ?: "без имени"
            }
        }
        return uri.lastPathSegment ?: "без имени"
    }

    companion object {
        fun rememberSelection(context: Context, uri: Uri, flags: Int) {
            val app = context.applicationContext
            val persisted = flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            try { app.contentResolver.takePersistableUriPermission(uri, persisted) } catch (_: Exception) { }
            app.getSharedPreferences("virus_selected_document", Context.MODE_PRIVATE)
                .edit().putString("uri", uri.toString()).apply()
        }
    }
}

object AndroidFileToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidSelectedFileTool(context))
        registry.register(AndroidCreateTextFileTool(context))
        registry.register(AndroidDeleteSelectedFileTool(context))
        AndroidClipboardShareToolPack.registerInto(registry, context)
        AndroidFileManagerToolPack.registerInto(registry, context)
    }
}

/** Writes text only to a destination URI returned by the user's ACTION_CREATE_DOCUMENT flow. */
class AndroidCreateTextFileTool(context: Context) : AssistantTool {
    private val app = context.applicationContext

    override val descriptor = AssistantToolDescriptor(
        "android.file_write",
        "Create a new UTF-8 text document at a destination explicitly chosen by the user.",
        ActionRisk.DESTRUCTIVE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) {
            return ToolExecutionResult(false, "Сохранение отменено: требуется подтверждение выбранного документа.")
        }
        val rawUri = arguments["uri"]?.takeIf { it.isNotBlank() }
            ?: return ToolExecutionResult(false, "Не указан документ для сохранения.")
        val text = arguments["content"]
            ?: return ToolExecutionResult(false, "Нет содержимого для сохранения.")
        if (text.length > 100_000) {
            return ToolExecutionResult(false, "Текст слишком большой: максимум 100 000 символов за одно сохранение.")
        }
        return try {
            val uri = Uri.parse(rawUri)
            app.contentResolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use {
                it.write(text)
            } ?: return ToolExecutionResult(false, "Android не предоставил поток для записи документа.")
            ToolExecutionResult(true, "Текстовый документ успешно сохранён (${text.length} символов).")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Ошибка сохранения документа: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}



/** Deletes only the exact SAF document URI passed after an object-specific user confirmation. */
class AndroidDeleteSelectedFileTool(context: Context) : AssistantTool {
    private val app = context.applicationContext

    override val descriptor = AssistantToolDescriptor(
        "android.file_delete",
        "Delete one document explicitly selected and confirmed by the user through Android's document picker.",
        ActionRisk.DESTRUCTIVE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) {
            return ToolExecutionResult(false, "Удаление отменено: требуется подтверждение именно этого документа.")
        }
        val rawUri = arguments["uri"]?.takeIf { it.isNotBlank() }
            ?: return ToolExecutionResult(false, "Не указан документ для удаления.")
        return try {
            val uri = Uri.parse(rawUri)
            val deleted = android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri)
            if (deleted) ToolExecutionResult(true, "Выбранный документ удалён.")
            else ToolExecutionResult(false, "Поставщик документов Android не подтвердил удаление.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось удалить документ: ${e.message ?: e.javaClass.simpleName}. Возможно, этот источник не поддерживает удаление через SAF.")
        }
    }
}
