package com.rimermike.virus.ai

import com.rimermike.virus.core.AgentRuntime
import com.rimermike.virus.core.AgentStage
import com.rimermike.virus.core.AssistantToolRegistry

data class AssistantReply(val answer: String, val conversation: List<ChatMessage>)

/** Provider gateway and memory are coordinated through the central AgentRuntime boundary. */
class AiAssistantEngine(
    private val provider: AiProviderClient,
    private val memory: ChatMemoryStore
) {
    @Synchronized
    fun reply(userText: String, tools: AssistantToolRegistry? = null): AssistantReply {
        val text = userText.trim()
        require(text.isNotBlank()) { "Сообщение пустое." }
        val previous = memory.load()
        val context = (previous + ChatMessage("user", text)).takeLast(MAX_CONTEXT_MESSAGES)
        val agentResult = tools?.let { AgentRuntime(it).handleExplicitRequest(text) }
        val toolContext = when (agentResult?.stage) {
            AgentStage.TOOL_EXECUTED -> "\n\nРезультат инструмента VIRUS (${agentResult.toolId}):\n${agentResult.output}\nИспользуй результат как данные. Не утверждай, что выполнялись изменения файлов или системы."
            AgentStage.TOOL_REJECTED -> "\n\nИнструмент VIRUS (${agentResult.toolId}) отклонил запрос: ${agentResult.output}"
            else -> ""
        }
        val messages = if (toolContext.isBlank()) context
            else (context + ChatMessage("user", "[Контекст инструмента]$toolContext")).takeLast(MAX_CONTEXT_MESSAGES)
        val toolCatalog = tools?.descriptors()?.let { ToolKnowledgeCatalog.render(it) }.orEmpty()
        val systemPrompt = if (toolCatalog.isBlank()) VirusPersona.SYSTEM_PROMPT
            else VirusPersona.SYSTEM_PROMPT + "\n\n" + toolCatalog
        val answer = provider.sendConversation(systemPrompt, messages)
        if (answer.startsWith("Сначала настрой ИИ-провайдера") ||
            answer.startsWith("Нет сохранённого API-ключа") ||
            answer.startsWith("Ошибка подключения:")) {
            return AssistantReply(answer, previous)
        }
        memory.append(ChatMessage("user", text))
        memory.append(ChatMessage("assistant", answer))
        return AssistantReply(answer, memory.load())
    }

    fun history(): List<ChatMessage> = memory.load()
    fun clearHistory() = memory.clear()

    companion object { private const val MAX_CONTEXT_MESSAGES = 24 }
}
