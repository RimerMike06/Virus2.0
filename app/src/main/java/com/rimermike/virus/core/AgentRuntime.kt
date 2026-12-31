package com.rimermike.virus.core

/**
 * Central orchestration boundary for VIRUS. User intent is parsed here before any
 * tool is called. Tool implementations remain isolated behind AssistantToolRegistry.
 *
 * This first runtime deliberately supports only explicit, read-only terminal requests.
 * Future planners, memory, voice and code-workshop modules attach through this boundary.
 */
/** One unified agent; assistant, execution, development and research are capabilities, not separate modes. */
enum class AgentMode { UNIFIED }

enum class AgentStage { RECEIVED, TOOL_EXECUTED, TOOL_REJECTED, NO_TOOL_REQUEST }

data class AgentRunResult(
    val stage: AgentStage,
    val toolId: String? = null,
    val output: String? = null
)

class AgentRuntime(private val tools: AssistantToolRegistry) {
    fun handleExplicitRequest(userText: String): AgentRunResult {
        val command = extractTerminalCommand(userText)
            ?: return AgentRunResult(AgentStage.NO_TOOL_REQUEST)

        val arguments = mapOf("command" to command)
        val result = tools.execute("terminal.read_only", arguments)
        return AgentRunResult(
            stage = if (result.success) AgentStage.TOOL_EXECUTED else AgentStage.TOOL_REJECTED,
            toolId = "terminal.read_only",
            output = result.message
        )
    }

    private fun extractTerminalCommand(text: String): String? {
        val match = Regex(
            "^(?:выполни команду(?: в терминале)?|терминал)\\s*[:：]\\s*(.+)$",
            RegexOption.IGNORE_CASE
        ).matchEntire(text.trim()) ?: return null
        return match.groupValues[1].trim().takeIf { it.isNotBlank() }
    }
}
