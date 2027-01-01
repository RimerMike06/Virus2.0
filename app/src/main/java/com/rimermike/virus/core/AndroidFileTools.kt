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
            val mime = app.contentResolver.getType(uri) ?: "неизвестный тип"
            val text = app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                val buffer = CharArray(12_001)
                val count = it.read(buffer, 0, buffer.size)
                String(buffer, 0, if (count < 0) 0 else count)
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
    }
}
