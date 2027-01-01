package com.rimermike.virus.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningMemoryMatcherTest {
    @Test
    fun matchingTitleAndTagsRanksAboveGenericContent() {
        val relevant = LearningMemoryEntry(
            title = "SAF file upload verification",
            content = "Verify selected file hash before uploading.",
            tags = listOf("android", "network", "upload"),
            trust = LearningMemoryTrust.CONFIRMED,
            createdAtMillis = 1L
        )
        val unrelated = LearningMemoryEntry(
            title = "Chat layout",
            content = "Keep the history area scrollable.",
            tags = listOf("ui"),
            trust = LearningMemoryTrust.CONFIRMED,
            createdAtMillis = 2L
        )
        assertTrue(LearningMemoryMatcher.score("verify Android network upload file", relevant) >
            LearningMemoryMatcher.score("verify Android network upload file", unrelated))
    }

    @Test
    fun emptyOrUnrelatedQueryHasNoMatch() {
        val entry = LearningMemoryEntry(
            title = "Voice wake word",
            content = "The wake word is configurable.",
            createdAtMillis = 1L
        )
        assertEquals(0, LearningMemoryMatcher.score("", entry))
        assertEquals(0, LearningMemoryMatcher.score("quantum astronomy", entry))
    }
}
