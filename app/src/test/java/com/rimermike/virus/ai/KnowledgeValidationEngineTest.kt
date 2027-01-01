package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeValidationEngineTest {
    private fun entry(
        trust: LearningMemoryTrust,
        source: String = "explicit_user_lesson",
        title: String = "Правило",
        content: String = "Проверенное пользователем содержание"
    ) = LearningMemoryEntry(
        title = title,
        content = content,
        trust = trust,
        source = source,
        createdAtMillis = 1L
    )

    @Test
    fun provisionalAndObservedKnowledgeAreNotInjectedIntoPrompt() {
        assertEquals(
            KnowledgeValidationStatus.DRAFT_UNCONFIRMED,
            KnowledgeValidationEngine.evaluate(entry(LearningMemoryTrust.PROVISIONAL)).status
        )
        val observed = KnowledgeValidationEngine.evaluate(entry(LearningMemoryTrust.OBSERVED))
        assertEquals(KnowledgeValidationStatus.OBSERVED_NEEDS_REVIEW, observed.status)
        assertFalse(observed.canUseAsContext)
    }

    @Test
    fun explicitlyConfirmedKnowledgeCanBeUsedButIsNotClaimedAsIndependentlyVerified() {
        val result = KnowledgeValidationEngine.evaluate(entry(LearningMemoryTrust.CONFIRMED))
        assertEquals(KnowledgeValidationStatus.USER_CONFIRMED, result.status)
        assertTrue(result.canUseAsContext)
        assertTrue(result.explanation.contains("независимо не проверена"))
    }

    @Test
    fun confirmedKnowledgeWithMissingOrLegacyProvenanceIsBlocked() {
        val missing = KnowledgeValidationEngine.evaluate(entry(LearningMemoryTrust.CONFIRMED, source = ""))
        val legacy = KnowledgeValidationEngine.evaluate(entry(LearningMemoryTrust.CONFIRMED, source = "legacy"))
        assertEquals(KnowledgeValidationStatus.PROVENANCE_MISSING, missing.status)
        assertEquals(KnowledgeValidationStatus.PROVENANCE_MISSING, legacy.status)
        assertFalse(missing.canUseAsContext)
        assertFalse(legacy.canUseAsContext)
    }

    @Test
    fun malformedKnowledgeIsAlwaysBlocked() {
        val result = KnowledgeValidationEngine.evaluate(
            entry(LearningMemoryTrust.CONFIRMED, title = " ", content = " ")
        )
        assertEquals(KnowledgeValidationStatus.INVALID_CONTENT, result.status)
        assertFalse(result.canUseAsContext)
    }
}
