package com.rimermike.virus.ai

import com.rimermike.virus.core.AssistantToolRegistry
import org.json.JSONArray
import org.json.JSONObject

data class AssistantReply(val answer: String, val conversation: List<ChatMessage>)

/**
 * Coordinates provider-native function calling with the local tool registry.
 * Only explicitly allowlisted read-only tools are executable by the model.
 */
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
        val descriptors = tools?.descriptors().orEmpty()
        val toolCatalog = if (descriptors.isEmpty()) "" else ToolKnowledgeCatalog.render(descriptors)
        val systemPrompt = if (toolCatalog.isBlank()) VirusPersona.SYSTEM_PROMPT
            else VirusPersona.SYSTEM_PROMPT + "\n\n" + toolCatalog

        val answer = if (tools == null || descriptors.isEmpty()) {
            provider.sendConversation(systemPrompt, context)
        } else {
            runToolConversation(systemPrompt, context, tools, ToolKnowledgeCatalog.providerDefinitions(descriptors))
        }

        if (isProviderError(answer)) return AssistantReply(answer, previous)
        memory.append(ChatMessage("user", text))
        memory.append(ChatMessage("assistant", answer))
        return AssistantReply(answer, memory.load())
    }

    private fun runToolConversation(
        systemPrompt: String,
        context: List<ChatMessage>,
        registry: AssistantToolRegistry,
        definitions: List<ProviderToolDefinition>
    ): String {
        val messages = context.map { ProviderMessage(it.role, it.content) }.toMutableList()
        repeat(MAX_TOOL_ROUNDS) {
            val response = provider.sendWithTools(systemPrompt, messages, definitions)
            if (isProviderError(response.content) && response.toolCalls.isEmpty()) return response.content
            if (response.toolCalls.isEmpty()) return response.content.ifBlank { "Модель вернула пустой ответ." }

            val assistantCalls = JSONArray()
            response.toolCalls.forEach { call ->
                assistantCalls.put(JSONObject()
                    .put("id", call.id)
                    .put("type", "function")
                    .put("function", JSONObject()
                        .put("name", call.functionName)
                        .put("arguments", call.arguments.toString())))
            }
            messages += ProviderMessage(
                role = "assistant",
                content = response.content.takeIf { it.isNotBlank() },
                toolCalls = assistantCalls
            )

            response.toolCalls.take(MAX_TOOL_CALLS_PER_ROUND).forEach { call ->
                val toolId = ToolKnowledgeCatalog.toolIdForFunction(call.functionName)
                val args = call.arguments.toStringMap()
                val descriptor = toolId?.let { id -> registry.descriptors().firstOrNull { it.id == id } }
                val result = when {
                    call.id.isBlank() -> "Инструмент не запущен: провайдер не передал идентификатор вызова."
                    !call.argumentsValid -> "Инструмент не запущен: параметры вызова имеют неверный JSON-формат."
                    toolId == null || descriptor == null -> "Инструмент не запущен: неизвестное имя функции."
                    !ToolKnowledgeCatalog.mayAutoExecute(toolId, args, descriptor.risk) ->
                        "Инструмент $toolId не запускался. Автоматический режим пока разрешает только проверенные read-only операции; для остальных действий требуется отдельный пользовательский сценарий подтверждения."
                    else -> registry.execute(toolId, args).let {
                        if (it.success) "Успешно: ${it.message}" else "Ошибка: ${it.message}"
                    }
                }
                messages += ProviderMessage(
                    role = "tool",
                    content = result.take(MAX_TOOL_RESULT_CHARS),
                    toolCallId = call.id
                )
            }
            if (response.toolCalls.size > MAX_TOOL_CALLS_PER_ROUND) {
                return "Остановил выполнение: модель запросила слишком много инструментов за один шаг. Последние результаты не запускались."
            }
        }
        return "Остановил последовательность вызовов инструментов после достижения лимита. Могу продолжить по отдельному запросу."
    }

    private fun JSONObject.toStringMap(): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val iterator = keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            val value = opt(key)
            if (value == null || value == JSONObject.NULL) continue
            result[key] = value.toString()
        }
        return result
    }

    private fun isProviderError(value: String): Boolean =
        value.startsWith("Сначала настрой ИИ-провайдера") ||
            value.startsWith("Нет сохранённого API-ключа") ||
            value.startsWith("Ошибка подключения:")

    fun history(): List<ChatMessage> = memory.load()
    fun clearHistory() = memory.clear()

    companion object {
        private const val MAX_CONTEXT_MESSAGES = 24
        private const val MAX_TOOL_ROUNDS = 5
        private const val MAX_TOOL_CALLS_PER_ROUND = 4
        private const val MAX_TOOL_RESULT_CHARS = 12_000
    }
}
