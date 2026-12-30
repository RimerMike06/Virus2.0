package com.rimermike.virus.ai

data class AssistantReply(val answer: String, val conversation: List<ChatMessage>)

/** Combines persona, bounded local memory and the provider gateway. */
class AiAssistantEngine(
    private val provider: AiProviderClient,
    private val memory: ChatMemoryStore
) {
    @Synchronized
    fun reply(userText: String): AssistantReply {
        val text = userText.trim()
        require(text.isNotBlank()) { "Сообщение пустое." }
        val previous = memory.load()
        val context = (previous + ChatMessage("user", text)).takeLast(MAX_CONTEXT_MESSAGES)
        val answer = provider.sendConversation(VirusPersona.SYSTEM_PROMPT, context)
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
