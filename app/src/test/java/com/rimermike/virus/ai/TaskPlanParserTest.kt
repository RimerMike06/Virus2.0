package com.rimermike.virus.ai
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
class TaskPlanParserTest {
 @Test fun parsesValidPlan() { val p=TaskPlanParser.parse("""{"title":"Подготовить проект","steps":["Изучить требования","Составить план"],"cautions":["Нужны данные"]}"""); assertEquals("Подготовить проект",p.title); assertEquals(2,p.steps.size) }
 @Test fun acceptsJsonInText() { assertEquals("Проверка",TaskPlanParser.parse("Ответ: {\"title\":\"Проверка\",\"steps\":[\"Шаг\"]}").title) }
 @Test fun rejectsEmptySteps() { assertThrows(IllegalArgumentException::class.java) { TaskPlanParser.parse("""{"title":"Пусто","steps":[]}""") } }
 @Test fun rejectsTooManySteps() { assertThrows(IllegalArgumentException::class.java) { TaskPlanParser.parse("""{"title":"Много","steps":["1","2","3","4","5","6","7","8","9"]}""") } }
}