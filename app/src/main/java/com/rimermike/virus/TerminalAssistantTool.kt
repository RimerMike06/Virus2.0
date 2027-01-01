package com.rimermike.virus

import com.rimermike.virus.core.ActionRisk
import com.rimermike.virus.core.AssistantTool
import com.rimermike.virus.core.AssistantToolDescriptor
import com.rimermike.virus.core.ToolExecutionContext
import com.rimermike.virus.core.ToolExecutionResult
import java.io.File

/**
 * Read-only bridge from AI Core to the existing isolated terminal runner.
 * The runner executes as the VIRUS app UID; no shell or destructive command is exposed.
 */
class TerminalAssistantTool(filesDirectory: File) : AssistantTool {
    private val runner = TerminalCommandRunner(filesDirectory)

    override val descriptor = AssistantToolDescriptor(
        id = "terminal.read_only",
        description = "Run a single read-only command in the isolated VIRUS app terminal. Allowed: pwd, ls, find, cat, head, tail, grep, stat, wc, du, echo, date, whoami, uname, getprop, df, ps, id, help.",
        risk = ActionRisk.SAFE
    )

    override fun execute(
        arguments: Map<String, String>,
        context: ToolExecutionContext
    ): ToolExecutionResult {
        val command = arguments["command"]?.trim().orEmpty()
        if (command.isBlank()) return ToolExecutionResult(false, "Не указана команда терминала.")
        if (command.length > 512) return ToolExecutionResult(false, "Команда слишком длинная.")
        val commandName = command.substringBefore(' ').lowercase()
        val allowed = setOf("help", "pwd", "ls", "find", "cat", "head", "tail", "grep", "stat", "wc", "du", "echo", "date", "whoami", "uname", "getprop", "df", "ps", "id")
        if (commandName !in allowed) {
            return ToolExecutionResult(false, "Команда '$commandName' не разрешена для вызова из AI Core.")
        }
        val result = runner.run(command)
        val rejected = result.contains("не разрешена") ||
            result.contains("отключены") ||
            result.startsWith("Ошибка:")
        return ToolExecutionResult(!rejected, result)
    }
}
