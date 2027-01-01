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
    val skipped: Int,
    val manual: Int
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
            Probe("terminal.read_only", mapOf("command" to "pwd"), "Terminal sandbox")
        ).associateBy { it.id }

        val manualReasons = mapOf(
            "android.file_read" to "Reads user-selected document contents; requires a user-selected test file.",
            "android.file_write" to "Writes a document; requires a disposable test document and explicit confirmation.",
            "android.file_delete" to "Deletes a document; requires a disposable test document and explicit confirmation.",
            "android.file_list" to "Reads names and metadata from the user's selected storage workspace.",
            "android.folder_create" to "Creates a folder in user storage; requires a disposable test location and confirmation.",
            "android.file_rename" to "Renames an object in user storage; requires a disposable test object and confirmation.",
            "android.file_copy" to "Copies user data; requires a disposable test object and confirmation.",
            "android.file_move" to "Moves user data; requires a disposable test object and confirmation.",
            "android.file_search" to "Searches user storage names; requires a user-selected workspace and target.",
            "android.file_batch_delete" to "Deletes user-selected objects; requires explicit object-specific confirmation.",
            "android.clipboard_read" to "Would read private clipboard contents.",
            "android.clipboard_write" to "Would replace the user's clipboard contents.",
            "android.share_text" to "Would open the Android sharing interface.",
            "android.share_file" to "Would open the Android sharing interface for a user document.",
            "android.app_list" to "Would enumerate installed applications and expose personal app inventory.",
            "android.app_launch" to "Would launch another application.",
            "android.settings" to "Would open a system settings screen.",
            "android.app_details" to "Would open another application's system details screen.",
            "android.app_install" to "Would open the package installer for an APK.",
            "android.app_uninstall" to "Would open the package uninstaller.",
            "network.browser" to "Would open an external URL in the browser.",
            "network.http_get" to "Would send a request to an external server.",
            "network.api_get" to "Would send a request to an external API.",
            "network.download" to "Would access the network and create a file in app storage.",
            "network.upload" to "Would transmit a user-selected file to an external server.",
            "android.screen_tree" to "Reads visible UI text and structure that may contain private information; requires explicit user confirmation.",
            "android.screen_screenshot" to "Captures potentially sensitive screen contents; requires explicit user confirmation.",
            "android.screen_tap" to "Performs a UI action that may submit, delete, purchase, or change data; requires explicit user confirmation.",
            "android.screen_swipe" to "Performs a UI gesture that may trigger an unknown action; requires explicit user confirmation.",
            "android.screen_analyze" to "Transmits the latest screenshot to the explicitly selected AI provider for image analysis; requires explicit confirmation."
        )

        val lines = mutableListOf<String>()
        var passed = 0
        var failed = 0
        var skipped = 0
        var manual = 0
        lines += "VIRUS 2.0 — FULL SELF-DIAGNOSTICS"
        lines += "Started: ${Date(started)}"
        lines += "Device: ${Build.MANUFACTURER} ${Build.MODEL}"
        lines += "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        lines += "Package: ${context.packageName}"
        lines += ""

        probes.values.forEach { probe ->
            if (probe.id !in descriptors) {
                skipped++
                lines += "[SKIPPED] ${probe.label} (${probe.id}): tool is not registered"
                lines += ""
            }
        }

        descriptors.values.sortedBy { it.id }.forEach { descriptor ->
            val probe = probes[descriptor.id]
            if (probe == null) {
                manual++
                val reason = manualReasons[descriptor.id]
                    ?: "No approved side-effect-free automated probe is defined for this tool."
                lines += "[MANUAL] ${descriptor.id} | risk=${descriptor.risk}"
                lines += reason
                if (descriptor.risk != com.rimermike.virus.core.ActionRisk.SAFE) {
                    // Registry rejects an unapproved confirmation-required call before tool execution.
                    val gateCheck = registry.execute(descriptor.id, emptyMap())
                    val blocked = !gateCheck.success &&
                        gateCheck.message.contains("подтверждение", ignoreCase = true)
                    if (blocked) {
                        lines += "[GUARD PASS] Confirmation-required action is blocked without explicit approval."
                    } else {
                        failed++
                        lines += "[GUARD FAIL] Confirmation-required action was not safely blocked: ${gateCheck.message}"
                    }
                }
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
            val status = if (it.id in probes) "AUTOMATED_READ_ONLY" else "MANUAL"
            "${it.id} | risk=${it.risk} | diagnostic=$status | ${it.description}"
        }
        val excluded = listOf(
            "Manual tests are registered tools deliberately not invoked automatically.",
            "They require user-selected targets, can reveal personal data, open another app, access the network, or cause side effects.",
            "",
            "Not executed for safety/privacy:",
            "• File read/write/delete/copy/move/search against user-selected storage",
            "• App launch, install, uninstall, and opening system settings",
            "• Clipboard contents, chat history, API credentials, and installed-app list",
            "• Network requests to external URLs and file uploads",
            "• Changes to volume, brightness, ringer, notification or DND settings",
            "• Reading screen contents, screenshots, taps and swipes through Accessibility Service",
            "",
            "These are deliberately excluded because they can expose personal data, cause side effects, or require user-selected targets.",
            "A PASS means the API call completed, not that the physical component is guaranteed healthy.",
            "A FAIL can mean an unsupported Android API, missing permission, or unavailable system service; inspect the detailed message."
        ).joinToString("\n")

        val summary = "Проверка завершена. Успешно: $passed; ошибок: $failed; ручной тест: $manual; пропущено: $skipped.\n\nАрхив содержит результаты безопасных проверок и перечень доступных инструментов."
        val report = lines.joinToString("\n") + "\n\n" + summary
        val metadata = buildString {
            appendLine("VIRUS 2.0 self-diagnostic")
            appendLine("Timestamp: $timestamp")
            appendLine("Duration: ${System.currentTimeMillis() - started} ms")
            appendLine("Passed: $passed")
            appendLine("Failed: $failed")
            appendLine("Skipped: $skipped")
            appendLine("Manual tests required: $manual")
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
        return SelfDiagnosticArchive(output.toByteArray(), summary, passed, failed, skipped, manual)
    }
}
