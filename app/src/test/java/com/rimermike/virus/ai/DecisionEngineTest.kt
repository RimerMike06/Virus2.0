package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionEngineTest {
    @Test
    fun simpleQuestionStaysInChat() {
        val route = DecisionEngine.classify("Что такое автономные задачи?")
        assertEquals(DecisionMode.CHAT, route.mode)
    }

    @Test
    fun shortSingleActionStaysInChat() {
        val route = DecisionEngine.classify("Проверь уровень заряда телефона")
        assertEquals(DecisionMode.CHAT, route.mode)
    }

    @Test
    fun multiStepRequestUsesAutonomousTaskMode() {
        val route = DecisionEngine.classify(
            "Сначала проверь состояние телефона, затем найди причины ошибок и после этого подготовь рекомендации"
        )
        assertEquals(DecisionMode.AUTONOMOUS_TASK, route.mode)
        assertTrue(route.reasons.isNotEmpty())
    }

    @Test
    fun explicitExecutionRequestUsesAutonomousTaskMode() {
        val route = DecisionEngine.classify("Выполни задачу: проверь настройки и исправь найденные проблемы")
        assertEquals(DecisionMode.AUTONOMOUS_TASK, route.mode)
    }

    @Test
    fun planOnlyRequestDoesNotForceExecutionMode() {
        val route = DecisionEngine.classify("Составь план резервного копирования")
        assertEquals(DecisionMode.CHAT, route.mode)
    }
}
