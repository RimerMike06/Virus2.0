package com.rimermike.virus.ai

import org.json.JSONObject

data class TaskPlan(val title: String, val steps: List<String>, val cautions: List<String> = emptyList())

object TaskPlanParser {
    fun parse(raw: String): TaskPlan {
        val text = raw.trim()
        require(text.isNotBlank()) { "Модель вернула пустой план." }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        require(start >= 0 && end > start) { "Не удалось разобрать структурированный план." }
        val json = JSONObject(text.substring(start, end + 1))
        val title = json.optString("title").trim()
        val stepsJson = json.optJSONArray("steps") ?: throw IllegalArgumentException("В плане отсутствует список шагов.")
        val steps = (0 until stepsJson.length()).map { stepsJson.optString(it).trim() }.filter { it.isNotBlank() }
        require(title.isNotBlank()) { "В плане отсутствует название." }
        require(steps.isNotEmpty() && steps.size <= 8) { "План должен содержать от 1 до 8 шагов." }
        val cautionsJson = json.optJSONArray("cautions")
        val cautions = if (cautionsJson == null) emptyList() else (0 until cautionsJson.length()).map { cautionsJson.optString(it).trim() }.filter { it.isNotBlank() }
        return TaskPlan(title, steps, cautions)
    }
}

class TaskPlanner(private val provider: AiProviderClient) {
    fun createPlan(task: String): TaskPlan {
        val normalized = task.trim()
        require(normalized.isNotBlank()) { "Опиши задачу для планирования." }
        val instructions = """
Ты — планировщик задач VIRUS. Составь реалистичный план, но ничего не выполняй.
Верни только один JSON-объект без Markdown и пояснений в формате:
{"title":"Краткое название","steps":["Шаг 1","Шаг 2"],"cautions":["Ограничение или риск"]}
От 2 до 6 конкретных шагов. Не утверждай, что действия уже выполнены.
Если требуются недоступные инструменты, явно укажи это в cautions.
Любое удаление или необратимое действие обозначь как требующее отдельного
явного подтверждения пользователя. Не включай такие действия как разрешённые.
""".trimIndent()
        val response = provider.sendConversation(instructions, listOf(ChatMessage("user", normalized)))
        if (response.startsWith("Сначала настрой ИИ-провайдера") || response.startsWith("Нет сохранённого API-ключа") || response.startsWith("Ошибка подключения:")) throw IllegalStateException(response)
        return TaskPlanParser.parse(response)
    }
}