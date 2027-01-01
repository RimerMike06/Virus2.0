package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskPlanParserTest {
    @Test fun parsesValidPlan() {
        val plan = TaskPlanParser.parse("""{"title":"Подготовить проект","steps":["Изучить требования","Составить план"],"cautions":["Нужны данные"]}""")
        assertEquals("Подготовить проект", plan.title)
        assertEquals(2, plan.steps.size)
        assertEquals(listOf("Нужны данные"), plan.cautions)
    }

    @Test fun parsesExplicitSuccessCriteriaAndProvidesSafeDefault() {
        val explicit = TaskPlanParser.parse(
            """{"title":"Проверка","successCriteria":"Все проверки прошли","steps":["Проверить состояние"]}"""
        )
        assertEquals("Все проверки прошли", explicit.successCriteria)

        val legacy = TaskPlanParser.parse(
            """{"title":"Старая схема","steps":["Проверить состояние"]}"""
        )
        assertEquals("Все шаги выполнены и подтверждены результатами инструментов.", legacy.successCriteria)
    }

    @Test fun acceptsJsonInPlainText() {
        assertEquals("Проверка", TaskPlanParser.parse("""Ответ: {"title":"Проверка","steps":["Шаг"]}""").title)
    }

    @Test fun acceptsMarkdownJsonFence() {
        val raw = """
            Вот план:
            ```json
            {"title":"Проверка","steps":["Собрать сведения","Проверить результат"]}
            ```
        """.trimIndent()
        assertEquals(2, TaskPlanParser.parse(raw).steps.size)
    }

    @Test fun handlesBracesInsideJsonString() {
        val raw = """{"title":"Проверка {Android}","steps":["Открыть настройки"]}"""
        assertEquals("Проверка {Android}", TaskPlanParser.parse(raw).title)
    }

    @Test fun acceptsObjectSteps() {
        val raw = """{"title":"Проверка","steps":[{"instruction":"Проверить батарею"},{"description":"Проверить память"}]}"""
        assertEquals(listOf("Проверить батарею", "Проверить память"), TaskPlanParser.parse(raw).steps)
    }

    @Test fun rejectsEmptySteps() {
        assertThrows(IllegalArgumentException::class.java) {
            TaskPlanParser.parse("""{"title":"Пусто","steps":[]}""")
        }
    }

    @Test fun rejectsTooManySteps() {
        assertThrows(IllegalArgumentException::class.java) {
            TaskPlanParser.parse("""{"title":"Много","steps":["1","2","3","4","5","6","7","8","9"]}""")
        }
    }

    @Test fun rejectsPlainTextWithoutPlan() {
        assertThrows(IllegalArgumentException::class.java) {
            TaskPlanParser.parse("Я не могу составить план сейчас.")
        }
    }
}
