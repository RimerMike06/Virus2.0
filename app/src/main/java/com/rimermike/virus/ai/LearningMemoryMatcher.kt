package com.rimermike.virus.ai

import java.util.Locale

/** Deterministic relevance ranking; it does not infer or validate truth. */
object LearningMemoryMatcher {
    private val ignored = setOf(
        "это", "как", "для", "или", "что", "при", "над", "под", "the", "and", "for", "with",
        "from", "that", "this", "into", "when", "then", "тебя", "меня", "чтобы", "если", "надо"
    )

    fun score(query: String, entry: LearningMemoryEntry): Int {
        val queryTokens = tokens(query)
        if (queryTokens.isEmpty()) return 0
        val titleTokens = tokens(entry.title)
        val contentTokens = tokens(entry.content)
        val tagTokens = entry.tags.flatMap(::tokens).toSet()
        val overlap = queryTokens.intersect(titleTokens + contentTokens + tagTokens)
        if (overlap.isEmpty()) return 0
        val titleBonus = queryTokens.intersect(titleTokens).size * 3
        val tagBonus = queryTokens.intersect(tagTokens).size * 2
        return overlap.size + titleBonus + tagBonus
    }

    private fun tokens(value: String): Set<String> =
        Regex("[\\p{L}\\p{N}]{3,}")
            .findAll(value.lowercase(Locale.ROOT))
            .map { it.value }
            .filterNot { it in ignored }
            .toSet()
}
