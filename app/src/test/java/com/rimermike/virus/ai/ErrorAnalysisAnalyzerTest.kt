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
    fun verifiedCauseUsesItsOwnEvidenceForClassification() {
        val entry = ErrorAnalysisEntry(
            taskId = "task-2",
            stage = ErrorStage.WORKER_ORCHESTRATION,
            kind = ErrorKind.EXECUTOR_EXCEPTION,
            evidence = "worker failed",
            cause = "HTTP timeout while contacting provider",
            causeVerified = true
        )
        val hypothesis = ErrorAnalysisAnalyzer.classify(entry)
        assertTrue(hypothesis.verified)
        assertEquals(ErrorCauseCategory.NETWORK_OR_PROVIDER, hypothesis.category)
        assertEquals(100, hypothesis.confidence)
        assertEquals("HTTP timeout while contacting provider", hypothesis.rationale)
    }

    @Test
    fun verifiedCauseTakesPrecedenceOverGenericStageAndKind() {
        val entry = ErrorAnalysisEntry(
            taskId = "task-verified",
            stage = ErrorStage.PLANNING,
            kind = ErrorKind.SIDE_EFFECT_UNKNOWN,
            evidence = "unknown",
            cause = "HTTP timeout was confirmed by provider response",
            causeVerified = true
        )
        val hypothesis = ErrorAnalysisAnalyzer.classify(entry)
        assertEquals(ErrorCauseCategory.NETWORK_OR_PROVIDER, hypothesis.category)
        assertTrue(hypothesis.verified)
    }

    @Test
    fun permissionAndNetworkEvidenceAreClassifiedSeparately() {
        val permission = ErrorAnalysisAnalyzer.classify(
            ErrorAnalysisEntry("p", "task-p", ErrorStage.TOOL_EXECUTION, ErrorKind.TOOL_REPORTED_FAILURE, "SecurityException: permission denied")
        )
        val network = ErrorAnalysisAnalyzer.classify(
            ErrorAnalysisEntry("n", "task-n", ErrorStage.WORKER_ORCHESTRATION, ErrorKind.EXECUTOR_EXCEPTION, "HTTP timeout")
        )
        assertEquals(ErrorCauseCategory.TOOL_OR_PERMISSION, permission.category)
        assertEquals(ErrorCauseCategory.NETWORK_OR_PROVIDER, network.category)
        assertFalse(permission.verified)
        assertFalse(network.verified)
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
