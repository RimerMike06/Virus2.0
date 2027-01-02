package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskPlannerStrategyTest {
    @Test
    fun parserKeepsChosenStrategyAndAlternatives() {
        val raw = """
            {
              "title": "Проверка устройства",
              "chosenStrategy": "Сначала диагностика, затем точечные исправления",
              "strategyRationale": "Снижает риск и позволяет проверить причины до изменений",
              "alternativesConsidered": [
                "Сразу изменить настройки — выше риск без диагностики",
                "Сбросить настройки — чрезмерно и труднообратимо"
              ],
              "successCriteria": "Ошибки диагностированы и результат подтверждён",
              "steps": ["Собрать диагностику", "Проверить результаты"],
              "cautions": ["Изменения только после подтверждения"]
            }
        """.trimIndent()

        val plan = TaskPlanParser.parseStrategic(raw)

        assertEquals("Сначала диагностика, затем точечные исправления", plan.chosenStrategy)
        assertEquals(2, plan.alternativesConsidered.size)
    }

    @Test
    fun parserRejectsPlanWithoutStrategyComparison() {
        val raw = """
            {
              "title": "Проверка",
              "successCriteria": "Успех",
              "steps": ["Первый шаг", "Второй шаг"]
            }
        """.trimIndent()

        assertThrows(IllegalArgumentException::class.java) {
            TaskPlanParser.parse(raw)
        }
    }
}
