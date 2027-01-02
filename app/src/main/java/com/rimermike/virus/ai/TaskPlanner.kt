package com.rimermike.virus.ai

import org.json.JSONException
import org.json.JSONObject

data class TaskPlan(
    val title: String,
    val steps: List<String>,
    val cautions: List<String> = emptyList(),
    val successCriteria: String = "Все шаги выполнены и подтверждены результатами инструментов.",
    val chosenStrategy: String = "",
    val strategyRationale: String = "",
    val alternativesConsidered: List<String> = emptyList()
)

object TaskPlanParser {
    fun parse(raw: String): TaskPlan = parseInternal(raw, requireStrategyComparison = false)

    /** Strict entry point for newly generated and recovery plans. */
    fun parseStrategic(raw: String): TaskPlan = parseInternal(raw, requireStrategyComparison = true)

    private fun parseInternal(raw: String, requireStrategyComparison: Boolean): TaskPlan {
        val text = raw.trim()
        require(text.isNotBlank()) { "Модель вернула пустой план." }

        val json = extractJsonObject(text)
            ?: throw IllegalArgumentException("Модель не вернула JSON-объект плана. Получен обычный текст или неподдерживаемый формат.")

        val parsed = try {
            JSONObject(json)
        } catch (_: JSONException) {
            throw IllegalArgumentException("Модель вернула повреждённый JSON. План не принят.")
        }

        val title = parsed.optString("title").trim()
        require(title.isNotBlank()) { "В плане отсутствует название." }

        val array = parsed.optJSONArray("steps")
            ?: throw IllegalArgumentException("В плане отсутствует массив steps.")
        val steps = (0 until array.length()).mapNotNull { index ->
            when (val item = array.opt(index)) {
                is String -> item.trim().takeIf { it.isNotBlank() }
                is JSONObject -> sequenceOf("instruction", "description", "title", "step")
                    .map { key -> item.optString(key).trim() }
                    .firstOrNull { it.isNotBlank() }
                else -> null
            }
        }
        require(steps.isNotEmpty() && steps.size <= 8) {
            "План должен содержать от 1 до 8 непустых шагов."
        }

        val cautions = readTextArray(parsed.optJSONArray("cautions"))
        val successCriteria = parsed.optString("successCriteria").trim().ifBlank {
            "Все шаги выполнены и подтверждены результатами инструментов."
        }
        val chosenStrategy = parsed.optString("chosenStrategy").trim()
        val strategyRationale = parsed.optString("strategyRationale").trim()
        val alternativesConsidered = readTextArray(parsed.optJSONArray("alternativesConsidered"))
        if (requireStrategyComparison) {
            require(chosenStrategy.isNotBlank()) { "В плане не указана выбранная стратегия." }
            require(strategyRationale.isNotBlank()) { "В плане не объяснён выбор стратегии." }
            require(alternativesConsidered.size >= 2) {
                "Для сравнения стратегий нужны минимум две рассмотренные альтернативы."
            }
        }
        return TaskPlan(
            title = title,
            steps = steps,
            cautions = cautions,
            successCriteria = successCriteria,
            chosenStrategy = chosenStrategy,
            strategyRationale = strategyRationale,
            alternativesConsidered = alternativesConsidered
        )
    }

    private fun readTextArray(array: org.json.JSONArray?): List<String> =
        if (array == null) emptyList()
        else (0 until array.length()).mapNotNull { index ->
            array.optString(index).trim().takeIf { it.isNotBlank() }
        }

    private fun extractJsonObject(text: String): String? {
        // Prefer fenced JSON blocks, but also accept fences without a language label.
        val fencePattern = Regex("(?s)```(?:json)?\\s*(\\{.*?\\})\\s*```", RegexOption.IGNORE_CASE)
        fencePattern.find(text)?.groupValues?.getOrNull(1)?.let { return it.trim() }

        // Find the first complete top-level object, respecting braces inside JSON strings.
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false
        for (index in text.indices) {
            val char = text[index]
            if (start < 0) {
                if (char == '{') {
                    start = index
                    depth = 1
                }
                continue
            }
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return text.substring(start, index + 1).trim()
                }
            }
        }
        return null
    }
}

class TaskPlanner(
    private val provider: AiProviderClient,
    private val learningMemory: LearningMemoryStore? = null,
    private val learningFeedback: LearningFeedbackStore? = null,
    private val strategyMemory: StrategyMemoryStore? = null
) {
    /**
     * Produces a replacement for the failed and not-yet-run tail only.
     * Completed checkpoints are context, not instructions to execute again.
     */
    fun createRecoveryPlan(task: com.rimermike.virus.core.AutonomousTask): TaskPlan {
        require(task.status == com.rimermike.virus.core.AutonomousTaskStatus.FAILED)
        val completed = task.steps.take(task.currentStep)
            .filter { it.status == com.rimermike.virus.core.AutonomousStepStatus.SUCCEEDED }
            .joinToString("\n") { "- ${it.instruction}: ${it.lastResult.orEmpty()}" }
        val failedTail = task.steps.drop(task.currentStep)
            .joinToString("\n") { "- ${it.instruction}: ${it.lastResult.orEmpty()}" }
        val prompt = """
Цель исходной задачи: ${task.goal}
Критерий успеха: ${task.successCriteria}
Уже завершённые и сохранённые шаги (НЕ повторять):
${completed.ifBlank { "Нет" }}
Неудавшийся и оставшийся хвост старого плана:
${failedTail.ifBlank { "Нет подробностей" }}

Создай новый план только для достижения исходной цели с учётом уже выполненных шагов.
Не повторяй завершённые действия и не предполагай, что неудавшееся действие точно ничего не изменило.
Если причина сбоя не позволяет безопасно продолжить, верни план с единственным шагом проверки состояния, а не повторяй изменение.
Сравни минимум две стратегии и выбери наиболее безопасную и проверяемую.
Верни только JSON с полями title, chosenStrategy, strategyRationale,
alternativesConsidered (минимум две), successCriteria, steps и cautions.
От 1 до 6 конкретных шагов. Не утверждай, что что-либо уже выполнено.
""".trimIndent()
        val response = provider.sendConversation(
            listOf("Ты — механизм безопасного перепланирования VIRUS. Не выполняй инструменты.", learningMemory?.renderForPrompt(task.goal + " " + failedTail).orEmpty(), learningFeedback?.renderForPrompt().orEmpty(), strategyMemory?.renderForPrompt(task.goal + " " + failedTail).orEmpty()).filter { it.isNotBlank() }.joinToString("\n\n"),
            listOf(ChatMessage("user", prompt)),
            jsonMode = true
        )
        if (response.startsWith("Сначала настрой ИИ-провайдера") ||
            response.startsWith("Нет сохранённого API-ключа") ||
            response.startsWith("Ошибка подключения:")
        ) throw IllegalStateException(response)
        return TaskPlanParser.parseStrategic(response)
    }

    fun createPlan(task: String): TaskPlan {
        val normalized = task.trim()
        require(normalized.isNotBlank()) { "Опиши задачу для планирования." }
        val instructions = """
Ты — планировщик задач VIRUS. Составь реалистичный план, но ничего не выполняй.
Сначала самостоятельно сравни не менее двух реально применимых стратегий решения задачи.
Оцени их по безопасности, вероятности достижения цели, требуемым разрешениям,
обратимости действий, сложности и проверяемости результата. Выбери одну стратегию
и построй план именно по ней. Не выбирай стратегию только потому, что она быстрее,
если она заметно рискованнее. Не выдумывай доступные инструменты или гарантии.

Верни только один JSON-объект без Markdown и пояснений в формате:
{"title":"Краткое название","chosenStrategy":"Выбранная стратегия","strategyRationale":"Почему она лучше альтернатив","alternativesConsidered":["Альтернатива 1 и причина отказа","Альтернатива 2 и причина отказа"],"successCriteria":"Как проверить итог","steps":["Шаг 1","Шаг 2"],"cautions":["Ограничение или риск"]}
От 2 до 6 конкретных шагов. Добавь конкретный successCriteria, по которому можно проверить результат.
chosenStrategy, strategyRationale и alternativesConsidered обязательны: укажи минимум две альтернативы.
Не утверждай, что действия уже выполнены.
Если требуются недоступные инструменты, явно укажи это в cautions.
Любое удаление или необратимое действие обозначь как требующее отдельного явного подтверждения пользователя.
""".trimIndent()
        val systemContext = listOf(instructions, learningMemory?.renderForPrompt(normalized).orEmpty(), learningFeedback?.renderForPrompt().orEmpty(), strategyMemory?.renderForPrompt(normalized).orEmpty())
            .filter { it.isNotBlank() }.joinToString("\n\n")
        val response = provider.sendConversation(systemContext, listOf(ChatMessage("user", normalized)), jsonMode = true)
        if (response.startsWith("Сначала настрой ИИ-провайдера") ||
            response.startsWith("Нет сохранённого API-ключа") ||
            response.startsWith("Ошибка подключения:")
        ) throw IllegalStateException(response)

        try {
            return TaskPlanParser.parseStrategic(response)
        } catch (firstError: IllegalArgumentException) {
            // Some OpenAI-compatible models ignore JSON mode or return explanatory prose.
            // Ask the same configured provider to repair only the format, then validate again.
            val repairPrompt = """
Преобразуй исходный ответ в корректный JSON-объект плана VIRUS.
Верни только JSON без Markdown и пояснений, строго с полями:
{"title":"Краткое название","chosenStrategy":"Выбранная стратегия","strategyRationale":"Причина выбора","alternativesConsidered":["Альтернатива 1","Альтернатива 2"],"successCriteria":"Как проверить итог","steps":["Шаг 1","Шаг 2"],"cautions":[]}
Сохрани смысл исходного ответа и стратегическое сравнение. Если сравнения нет, сформируй его заново. Если из него нельзя извлечь конкретный план,
создай краткий безопасный план на основе исходной задачи. Не утверждай, что действия выполнены.
Исходная задача: $normalized
Исходный ответ модели:
$response
""".trimIndent()
            val repaired = provider.sendConversation(
                "Ты — преобразователь формата. Верни только валидный JSON-объект.",
                listOf(ChatMessage("user", repairPrompt))
            )
            if (repaired.startsWith("Сначала настрой ИИ-провайдера") ||
                repaired.startsWith("Нет сохранённого API-ключа") ||
                repaired.startsWith("Ошибка подключения:")
            ) throw IllegalStateException(repaired)
            return try {
                TaskPlanParser.parseStrategic(repaired)
            } catch (repairError: IllegalArgumentException) {
                throw IllegalArgumentException(
                    "Модель дважды вернула неподдерживаемый формат. План не принят. " +
                        "Первичный ответ: ${firstError.message} Повторный ответ: ${repairError.message}"
                )
            }
        }
    }
}
