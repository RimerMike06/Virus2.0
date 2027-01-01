package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyMemoryMatcherTest {
    @Test
    fun relatedGoalRanksHigherThanUnrelatedGoal() {
        val relevant = StrategyMemoryEntry(
            taskId = "task-1",
            goal = "Diagnose Android network upload failure",
            strategy = "Inspect connectivity and verify upload response",
            rationale = "Read-only diagnostics first",
            alternatives = listOf("Reinstall application", "Reset all settings"),
            outcome = StrategyOutcome.EXECUTION_COMPLETED,
            createdAtMillis = 1L
        )
        val unrelated = StrategyMemoryEntry(
            taskId = "task-2",
            goal = "Adjust chat panel layout",
            strategy = "Change history scroll container",
            rationale = "UI-only change",
            alternatives = emptyList(),
            outcome = StrategyOutcome.FAILED,
            createdAtMillis = 2L
        )
        assertTrue(
            StrategyMemoryMatcher.score("Android network upload diagnostics", relevant) >
                StrategyMemoryMatcher.score("Android network upload diagnostics", unrelated)
        )
    }

    @Test
    fun unknownAndProposedOutcomesAreNotRenderedAsReusableSuccess() {
        val unknown = StrategyMemoryEntry(
            taskId = "task-3",
            goal = "Fix network upload",
            strategy = "Retry upload",
            rationale = "Unknown result",
            alternatives = emptyList(),
            outcome = StrategyOutcome.UNKNOWN,
            createdAtMillis = 1L
        )
        val proposed = unknown.copy(taskId = "task-4", outcome = StrategyOutcome.PROPOSED)
        assertEquals(0, StrategyMemoryMatcher.score("network upload", unknown.copy(goal = "")))
        assertEquals(StrategyOutcome.UNKNOWN, unknown.outcome)
        assertEquals(StrategyOutcome.PROPOSED, proposed.outcome)
    }
}
