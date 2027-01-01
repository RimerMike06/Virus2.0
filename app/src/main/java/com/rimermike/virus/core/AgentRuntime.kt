package com.rimermike.virus.core

import java.util.Locale

/** Unified request router for explicitly requested read-only Android diagnostics and terminal commands. */
enum class AgentMode { UNIFIED }
enum class AgentStage { RECEIVED, TOOL_EXECUTED, TOOL_REJECTED, NO_TOOL_REQUEST }

data class AgentRunResult(
    val stage: AgentStage,
    val toolId: String? = null,
    val output: String? = null
)

class AgentRuntime(private val tools: AssistantToolRegistry) {
    fun handleExplicitRequest(userText: String): AgentRunResult {
        val terminalCommand = extractTerminalCommand(userText)
        if (terminalCommand != null) {
            val result = tools.execute("terminal.read_only", mapOf("command" to terminalCommand))
            return AgentRunResult(
                if (result.success) AgentStage.TOOL_EXECUTED else AgentStage.TOOL_REJECTED,
                "terminal.read_only",
                result.message
            )
        }

        val requestedTools = resolveAndroidDiagnostics(userText)
        if (requestedTools.isEmpty()) return AgentRunResult(AgentStage.NO_TOOL_REQUEST)

        val results = requestedTools.map { id -> id to tools.execute(id, emptyMap()) }
        val success = results.all { it.second.success }
        val output = results.joinToString("\n\n") { (id, result) ->
            "[$id] " + result.message
        }
        return AgentRunResult(
            if (success) AgentStage.TOOL_EXECUTED else AgentStage.TOOL_REJECTED,
            requestedTools.joinToString(","),
            output
        )
    }

    /** Conservative phrase matching: only clearly diagnostic read requests trigger tools. */
    private fun resolveAndroidDiagnostics(text: String): List<String> {
        val value = text.lowercase(Locale.ROOT)
        val ids = linkedSetOf<String>()
        if (listOf("батаре", "заряд", "аккумулятор").any(value::contains)) ids += "android.battery"
        if (listOf("оперативн", "озу", "ram", "памят").any(value::contains)) ids += "android.memory"
        if (listOf("накопител", "свободное место", "хранилищ", "storage").any(value::contains)) ids += "android.storage"
        if (listOf("процессор", "cpu", "ядра процессора").any(value::contains)) ids += "android.cpu"
        if (listOf("температур", "перегрев", "thermal").any(value::contains)) ids += "android.thermal"
        if (listOf("датчик", "сенсор").any(value::contains)) ids += "android.sensors"
        if (listOf("сеть", "подключен", "интернет", "wi-fi", "wifi").any(value::contains)) ids += "android.network"
        if (listOf("модель телефона", "версия android", "информация об устройстве").any(value::contains)) ids += "android.device_info"
        return ids.toList()
    }

    private fun extractTerminalCommand(text: String): String? {
        val normalized = text.trim()
        val lower = normalized.lowercase(Locale.ROOT)
        val prefixes = listOf("выполни команду в терминале:", "выполни команду:", "терминал:")
        val prefix = prefixes.firstOrNull { lower.startsWith(it) } ?: return null
        return normalized.substring(prefix.length).trim().takeIf { it.isNotEmpty() }
    }
}
