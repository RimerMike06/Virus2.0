package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorAnalysisAnalyzerTest {
    @Test
    fun unknownSideEffectIsNeverPresentedAsVerifiedCause() {
        val entry = ErrorAnalysisEntry(
            taskId = "task-1",
            stage = ErrorStage.TOOL_EXECUTION,
            kind = ErrorKind.SIDE_EFFECT_UNKNOWN,
            evidence = "Executor threw after tool call"
        )
        val hypothesis = ErrorAnalysisAnalyzer.classify(entry)
        assertEquals(ErrorCauseCategory.PARTIAL_SIDE_EFFECT, hypothesis.category)
        assertFalse(hypothesis.verified)
        assertTrue(hypothesis.confidence > 0)
    }

    @Test
    fun explicitVerifiedCauseIsPreserved() {
        val entry = ErrorAnalysisEntry(
            taskId = "task-2",
            stage = ErrorStage.TOOL_EXECUTION,
            kind = ErrorKind.TOOL_REPORTED_FAILURE,
            evidence = "operation failed",
            cause = "Permission denied",
            causeVerified = true
        )
        val hypothesis = ErrorAnalysisAnalyzer.classify(entry)
        assertTrue(hypothesis.verified)
        assertEquals(100, hypothesis.confidence)
        assertEquals("Permission denied", hypothesis.rationale)
    }

    @Test
    fun recurringPatternsRequireAtLeastTwoObservations() {
        val one = ErrorAnalysisEntry(
            taskId = "task-1",
            stage = ErrorStage.PLANNING,
            kind = ErrorKind.PLAN_REJECTED,
            evidence = "plan rejected"
        )
        assertTrue(ErrorAnalysisAnalyzer.recurringPatterns(listOf(one)).isEmpty())

        val two = one.copy(taskId = "task-2")
        val patterns = ErrorAnalysisAnalyzer.recurringPatterns(listOf(one, two))
        assertEquals(1, patterns.size)
        assertEquals(2, patterns.single().occurrences)
        assertEquals(2, patterns.single().taskIds.size)
    }
}
