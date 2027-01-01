package com.rimermike.virus

import android.content.Context
import android.os.Build
import com.rimermike.virus.core.AssistantToolRegistry
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class SelfDiagnosticArchive(
    val bytes: ByteArray,
    val summary: String,
    val passed: Int,
    val failed: Int,
    val skipped: Int
)

/**
 * Runs only explicitly enumerated read-only probes. It never invokes app launch,
 * install/uninstall, settings-opening, file mutation, upload, or arbitrary network URL tools.
 */
object SystemSelfDiagnostics {
    private data class Probe(val id: String, val args: Map<String, String> = emptyMap(), val label: String = id)

    fun run(context: Context, registry: AssistantToolRegistry): SelfDiagnosticArchive {
        val started = System.currentTimeMillis()
        val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(Date(started))
        val descriptors = registry.descriptors().associateBy { it.id }
        val probes = listOf(
            Probe("android.device_info", label = "Device and VIRUS version"),
            Probe("android.app_info", mapOf("app" to context.packageName), "Installed VIRUS package metadata"),
            Probe("android.battery", label = "Battery"),
            Probe("android.memory", label = "RAM"),
            Probe("android.storage", label = "Internal storage"),
            Probe("android.cpu", label = "CPU and ABI"),
            Probe("android.thermal", label = "Thermal status"),
            Probe("android.sensors", label = "Sensor inventory"),
            Probe("android.network", label = "Android network state"),
            Probe("network.diagnostics", label = "Connectivity capabilities"),
            Probe("network.wifi", mapOf("action" to "get"), "Wi-Fi state"),
            Probe("android.volume", mapOf("action" to "get", "stream" to "media"), "Media volume read"),
            Probe("android.brightness", mapOf("action" to "get"), "Screen brightness read"),
            Probe("android.sound_mode", label = "Ringer mode read"),
            Probe("android.notifications", mapOf("action" to "get"), "Notification permission"),
            Probe("android.dnd", mapOf("mode" to "get"), "Do Not Disturb state"),
            Probe("terminal.read_only", mapOf("command" to "pwd"), "Terminal sandbox"),
            Probe("terminal.read_only", mapOf("command" to "uname"), "Terminal system command")
        )

        val lines = mutableListOf<String>()
        var passed = 0
        var failed = 0
        var skipped = 0
        lines += "VIRUS 2.0 — FULL SELF-DIAGNOSTICS"
        lines += "Started: ${Date(started)}"
        lines += "Device: ${Build.MANUFACTURER} ${Build.MODEL}"
        lines += "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        lines += "Package: ${context.packageName}"
        lines += ""

        probes.forEach { probe ->
            val descriptor = descriptors[probe.id]
            if (descriptor == null) {
                skipped++
                lines += "[SKIPPED] ${probe.label} (${probe.id}): tool is not registered"
            } else {
                val result = try {
                    registry.execute(probe.id, probe.args)
                } catch (e: Exception) {
                    com.rimermike.virus.core.ToolExecutionResult(false, e.message ?: e.javaClass.simpleName)
                }
                if (result.success) passed++ else failed++
                lines += "[${if (result.success) "PASS" else "FAIL"}] ${probe.label} (${probe.id})"
                lines += result.message
            }
            lines += ""
        }

        val inventory = descriptors.values.sortedBy { it.id }.joinToString("\n") {
            "${it.id} | risk=${it.risk} | ${it.description}"
        }
        val excluded = listOf(
            "Not executed for safety/privacy:",
            "• File read/write/delete/copy/move/search against user-selected storage",
            "• App launch, install, uninstall, and opening system settings",
            "• Clipboard contents, chat history, API credentials, and installed-app list",
            "• Network requests to external URLs and file uploads",
            "• Changes to volume, brightness, ringer, notification or DND settings",
            "",
            "These are deliberately excluded because they can expose personal data, cause side effects, or require user-selected targets.",
            "A PASS means the API call completed, not that the physical component is guaranteed healthy.",
            "A FAIL can mean an unsupported Android API, missing permission, or unavailable system service; inspect the detailed message."
        ).joinToString("\n")

        val summary = "Проверка завершена. Успешно: $passed; ошибок: $failed; пропущено: $skipped.\n\nАрхив содержит результаты безопасных проверок и перечень доступных инструментов."
        val report = lines.joinToString("\n") + "\n\n" + summary
        val metadata = buildString {
            appendLine("VIRUS 2.0 self-diagnostic")
            appendLine("Timestamp: $timestamp")
            appendLine("Duration: ${System.currentTimeMillis() - started} ms")
            appendLine("Passed: $passed")
            appendLine("Failed: $failed")
            appendLine("Skipped: $skipped")
            appendLine("Registered tools: ${descriptors.size}")
            appendLine("No API keys, chat messages, clipboard contents, or user file contents are included.")
        }

        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun add(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("summary.txt", summary)
            add("diagnostic-results.txt", report)
            add("tool-inventory.txt", inventory)
            add("scope-and-limitations.txt", excluded)
            add("metadata.txt", metadata)
        }
        return SelfDiagnosticArchive(output.toByteArray(), summary, passed, failed, skipped)
    }
}
