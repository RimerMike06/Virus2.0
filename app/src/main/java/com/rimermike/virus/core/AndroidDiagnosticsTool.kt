package com.rimermike.virus.core

import android.content.Context
import android.os.Build

/** Read-only Android diagnostics. It does not enumerate or inspect personal files or app data. */
class AndroidDiagnosticsTool(private val context: Context) : AssistantTool {
    override val descriptor = AssistantToolDescriptor(
        id = "android.device_info",
        description = "Read basic Android device, OS and VIRUS app version information.",
        risk = ActionRisk.SAFE
    )

    override fun execute(
        arguments: Map<String, String>,
        context: ToolExecutionContext
    ): ToolExecutionResult {
        return try {
            val packageInfo = this.context.packageManager.getPackageInfo(this.context.packageName, 0)
            val appVersion = packageInfo.versionName ?: "неизвестна"
            val details = listOf(
                "Производитель: ${Build.MANUFACTURER}",
                "Модель: ${Build.MODEL}",
                "Устройство: ${Build.DEVICE}",
                "Версия Android: ${Build.VERSION.RELEASE}",
                "SDK: ${Build.VERSION.SDK_INT}",
                "Приложение: VIRUS ${appVersion}",
                "Пакет: ${this.context.packageName}"
            ).joinToString("\n")
            ToolExecutionResult(true, details)
        } catch (error: Exception) {
            ToolExecutionResult(false, "Не удалось получить сведения об устройстве: ${error.message ?: "ошибка"}")
        }
    }
}
