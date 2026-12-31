package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TaskPlanParserTest {
    @Test fun parsesValidPlan() {
        val plan = TaskPlanParser.parse("""{"title":"Подготовить проект","steps":["Изучить требования","Составить план"],"cautions":["Нужны исходные данные"]}""")
        assertEquals("Подготовить проект", plan.title)
        assertEquals(2, plan.steps.size)
        assertEquals("Нужны исходные данные", plan.cautions.single())
    }
    @Test fun acceptsJsonWrappedInText() {
        val plan = TaskPlanParser.parse("Результат: {\"title\":\"Проверка\",\"steps\":[\"Проверить сборку\"]} Готово.")
        assertEquals("Проверка", plan.title)
    }
    @Test fun rejectsEmptySteps() {
        assertThrows(IllegalArgumentException::class.java) { TaskPlanParser.parse("""{"title":"Пусто","steps":[]}""") }
    }
    @Test fun rejectsTooManySteps() {
        assertThrows(IllegalArgumentException::class.java) { TaskPlanParser.parse("""{"title":"Много","steps":["1","2","3","4","5","6","7","8","9"]}""") }
    }
}