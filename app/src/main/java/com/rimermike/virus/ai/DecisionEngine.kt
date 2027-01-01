package com.rimermike.virus.ai

/**
 * First-stage routing for the automatic Decision Engine.
 *
 * The classifier is deliberately local and deterministic: it does not add a
 * provider round-trip to ordinary chat and cannot execute tools. Complex
 * multi-step requests are handed to TaskPlanner; simple requests stay in chat.
 */
enum class DecisionMode {
    CHAT,
    AUTONOMOUS_TASK
}

data class DecisionRoute(
    val mode: DecisionMode,
    val score: Int,
    val reasons: List<String>
)

object DecisionEngine {
    private val explicitTaskPhrases = listOf(
        "составь план", "создай план", "спланируй", "выполни задачу",
        "запусти задачу", "выполни автономную", "запусти автономную"
    )

    private val actionPatterns = listOf(
        Regex("\\b(проверь|диагностируй|проанализируй|исправь|устрани|настрой|оптимизируй|найди|собери|подготовь|создай|обнови|перенеси|организуй|сравни|проведи)\\b"),
        Regex("\\b(check|diagnose|analy[sz]e|fix|configure|optimi[sz]e|find|prepare|create|update|move|organize|compare|investigate)\\b")
    )

    private val sequencePatterns = listOf(
        "затем", "после этого", "потом", "дальше", "сначала", "в конце",
        "поэтапно", "шаг за шагом", "несколько этапов", "до результата",
        "и проверь", "и исправь", "и настрой", "и подготовь",
        "then", "after that", "step by step", "finally", "and verify"
    )

    private val complexityPatterns = listOf(
        "комплексно", "полностью", "под ключ", "самостоятельно", "автономно",
        "все необходимые", "всё необходимое", "найди причину", "устрани причину",
        "проверь результат", "если не получится", "если возникнет ошибка",
        "с учётом", "с учетом", "несколько", "взаимосвяз"
    )

    fun classify(request: String): DecisionRoute {
        val text = request.trim().lowercase()
        if (text.isBlank()) return DecisionRoute(DecisionMode.CHAT, 0, listOf("Пустой запрос"))

        val reasons = mutableListOf<String>()
        var score = 0

        if (explicitTaskPhrases.any { text.contains(it) }) {
            score += 4
            reasons += "Явный запрос на план или выполнение задачи"
        }
        if (actionPatterns.any { it.containsMatchIn(text) }) {
            score += 1
            reasons += "Обнаружено действие, требующее работы с системой или несколькими данными"
        }
        val sequenceHits = sequencePatterns.count { text.contains(it) }
        if (sequenceHits > 0) {
            score += minOf(3, sequenceHits + 1)
            reasons += "Есть признаки последовательности этапов"
        }
        val complexityHits = complexityPatterns.count { text.contains(it) }
        if (complexityHits > 0) {
            score += minOf(2, complexityHits)
            reasons += "Есть признаки комплексной цели или проверки результата"
        }
        if (text.length >= 240) {
            score += 1
            reasons += "Запрос содержит развёрнутые требования"
        }

        // A single short imperative remains a chat/tool request. Routing to an
        // autonomous plan requires either an explicit task request or multiple
        // independent complexity signals.
        val mode = if (score >= 3) DecisionMode.AUTONOMOUS_TASK else DecisionMode.CHAT
        if (reasons.isEmpty()) reasons += "Признаков многошаговой задачи не обнаружено"
        return DecisionRoute(mode, score, reasons)
    }
}
