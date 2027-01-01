package com.rimermike.virus.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Clipboard access is invoked from an explicit foreground user action. */
class AndroidClipboardReadTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.clipboard_read",
        "Read plain text from the current Android clipboard after the user explicitly requests it.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = manager.primaryClip ?: return ToolExecutionResult(false, "Буфер обмена пуст.")
            if (clip.itemCount == 0) return ToolExecutionResult(false, "Буфер обмена пуст.")
            val item = clip.getItemAt(0)
            val text = item.coerceToText(app)?.toString()
                ?: return ToolExecutionResult(false, "В буфере обмена нет текстовых данных.")
            ToolExecutionResult(true, "Текст из буфера обмена:\n" + text.take(20_000) +
                if (text.length > 20_000) "\n…обрезано до 20 000 символов." else "")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось прочитать буфер обмена: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidClipboardWriteTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.clipboard_write",
        "Replace the current Android clipboard with user-provided plain text.",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val text = arguments["text"] ?: return ToolExecutionResult(false, "Не передан текст для копирования.")
        if (text.length > 100_000) return ToolExecutionResult(false, "Максимум 100 000 символов.")
        return try {
            val manager = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.setPrimaryClip(ClipData.newPlainText("VIRUS", text))
            ToolExecutionResult(true, "Текст скопирован в буфер обмена (${text.length} символов).")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось записать буфер обмена: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidShareTextTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.share_text",
        "Open Android Sharesheet for plain text; the user chooses the destination and confirms sending.",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val text = arguments["text"]?.takeIf { it.isNotBlank() }
            ?: return ToolExecutionResult(false, "Нет текста для отправки.")
        return try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(Intent.createChooser(send, "Поделиться через").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "Открыто системное меню «Поделиться». Ничего не отправлено автоматически — выбери приложение и подтверди отправку.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось открыть меню «Поделиться»: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidShareSelectedFileTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("virus_selected_document", Context.MODE_PRIVATE)
    override val descriptor = AssistantToolDescriptor(
        "android.share_file",
        "Open Android Sharesheet for the document most recently selected by the user.",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val raw = prefs.getString("uri", null)
            ?: error("Сначала выбери документ для отправки. Подтверждать нечего.")
        val uri = Uri.parse(raw)
        val bytes = app.contentResolver.openInputStream(uri)?.use {
            ApprovalResourceFingerprint.readBounded(it)
        } ?: error("Не удалось прочитать выбранный документ для подтверждения.")
        val name = uri.lastPathSegment?.substringAfterLast('/')?.take(160) ?: "Документ"
        return arguments + mapOf(
            "__virus_resource_uri" to raw,
            "__virus_resource_name" to name,
            "__virus_resource_size" to bytes.size.toString(),
            "__virus_resource_sha256" to ApprovalResourceFingerprint.sha256(bytes)
        )
    }

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val allowedKeys = setOf("__virus_resource_uri", "__virus_resource_name", "__virus_resource_size", "__virus_resource_sha256")
        if (arguments.keys.any { it !in allowedKeys }) {
            return ToolExecutionResult(false, "Переданы неизвестные параметры отправки файла.")
        }
        val raw = arguments["__virus_resource_uri"]
            ?: return ToolExecutionResult(false, "Файл не был зафиксирован при подготовке подтверждения. Повтори запрос.")
        val expectedHash = arguments["__virus_resource_sha256"]
            ?: return ToolExecutionResult(false, "Контрольная сумма файла не зафиксирована. Повтори запрос.")
        if (prefs.getString("uri", null) != raw) {
            return ToolExecutionResult(false, "Выбранный файл изменился после подтверждения. Ничего не отправлено; повтори запрос.")
        }
        return try {
            val uri = Uri.parse(raw)
            val currentBytes = app.contentResolver.openInputStream(uri)?.use {
                ApprovalResourceFingerprint.readBounded(it)
            } ?: error("Не удалось прочитать выбранный документ.")
            require(ApprovalResourceFingerprint.sha256(currentBytes) == expectedHash) {
                "Содержимое файла изменилось после подтверждения. Ничего не отправлено; повтори запрос."
            }
            val mime = app.contentResolver.getType(uri) ?: "*/*"
            val shareDirectory = java.io.File(app.cacheDir, ApprovedShareFileProvider.SHARE_DIRECTORY)
            require(shareDirectory.exists() || shareDirectory.mkdirs()) { "Не удалось создать временную папку для отправки." }
            shareDirectory.listFiles()?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 24L * 60L * 60L * 1000L }?.forEach { it.delete() }
            val token = java.util.UUID.randomUUID().toString()
            val pinnedCopy = java.io.File(shareDirectory, token)
            pinnedCopy.writeBytes(currentBytes)
            val shareUri = Uri.Builder()
                .scheme("content")
                .authority(app.packageName + ".approvedfiles")
                .appendPath(token)
                .appendPath(arguments["__virus_resource_name"] ?: "document")
                .build()
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, shareUri)
                clipData = ClipData.newUri(app.contentResolver, "Документ VIRUS", shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                app.startActivity(Intent.createChooser(send, "Поделиться документом").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (error: Exception) {
                pinnedCopy.delete()
                throw error
            }
            ToolExecutionResult(true, "Открыто системное меню отправки неизменяемой копии документа. Передача возможна только после выбора приложения и получателя.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось открыть меню отправки файла: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

object AndroidClipboardShareToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidClipboardReadTool(context))
        registry.register(AndroidClipboardWriteTool(context))
        registry.register(AndroidShareTextTool(context))
        registry.register(AndroidShareSelectedFileTool(context))
    }
}
