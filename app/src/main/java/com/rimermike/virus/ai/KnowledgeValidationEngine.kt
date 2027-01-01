package com.rimermike.virus.ai

/** A conservative gate for deciding whether stored knowledge may enter model context. */
enum class KnowledgeValidationStatus {
    INVALID_CONTENT,
    DRAFT_UNCONFIRMED,
    OBSERVED_NEEDS_REVIEW,
    PROVENANCE_MISSING,
    USER_CONFIRMED
}

data class KnowledgeValidationResult(
    val status: KnowledgeValidationStatus,
    val canUseAsContext: Boolean,
    val explanation: String
)

object KnowledgeValidationEngine {
    fun evaluate(entry: LearningMemoryEntry): KnowledgeValidationResult {
        if (entry.title.isBlank() || entry.content.isBlank() ||
            entry.title.length > 160 || entry.content.length > 4_000
        ) {
            return KnowledgeValidationResult(
                KnowledgeValidationStatus.INVALID_CONTENT,
                false,
                "Запись не прошла проверку структуры или допустимого размера."
            )
        }
        return when (entry.trust) {
            LearningMemoryTrust.PROVISIONAL -> KnowledgeValidationResult(
                KnowledgeValidationStatus.DRAFT_UNCONFIRMED,
                false,
                "Черновик не подтверждён пользователем."
            )
            LearningMemoryTrust.OBSERVED -> KnowledgeValidationResult(
                KnowledgeValidationStatus.OBSERVED_NEEDS_REVIEW,
                false,
                "Наблюдение требует отдельной проверки перед использованием как знания."
            )
            LearningMemoryTrust.CONFIRMED -> {
                if (entry.source.isBlank() || entry.source.equals("legacy", ignoreCase = true)) {
                    KnowledgeValidationResult(
                        KnowledgeValidationStatus.PROVENANCE_MISSING,
                        false,
                        "Не удалось установить происхождение подтверждения."
                    )
                } else {
                    KnowledgeValidationResult(
                        KnowledgeValidationStatus.USER_CONFIRMED,
                        true,
                        "Запись явно подтверждена источником '${entry.source}', но независимо не проверена."
                    )
                }
            }
        }
    }
}
