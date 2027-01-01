package com.rimermike.virus.ai

/** Produces cautious diagnostic hypotheses; heuristic matches are never verified causes. */
enum class ErrorCauseCategory {
    PLANNING_OR_CONSTRAINTS, TOOL_OR_PERMISSION, NETWORK_OR_PROVIDER,
    PARTIAL_SIDE_EFFECT, RESULT_VERIFICATION, UNKNOWN
}

data class ErrorCauseHypothesis(
    val category: ErrorCauseCategory,
    val confidence: Int,
    val rationale: String,
    val verified: Boolean = false
)

data class ErrorPattern(
    val stage: ErrorStage,
    val kind: ErrorKind,
    val occurrences: Int,
    val taskIds: List<String>,
    val recommendation: String
)

object ErrorAnalysisAnalyzer {
    fun classify(entry: ErrorAnalysisEntry): ErrorCauseHypothesis {
        val explicitCause = entry.cause?.takeIf { entry.causeVerified }
        if (explicitCause != null) {
            val category = categoryForExplicitCause(entry, explicitCause)
            return ErrorCauseHypothesis(category, 100, explicitCause, true)
        }
        val category = categoryFor(entry, entry.evidence)
        val rationale = when (category) {
            ErrorCauseCategory.PLANNING_OR_CONSTRAINTS -> "Сбой связан с планированием или отклонением плана; точная причина не доказана."
            ErrorCauseCategory.TOOL_OR_PERMISSION -> "Есть признаки проблемы инструмента или разрешений; требуется проверить доступ и параметры."
            ErrorCauseCategory.NETWORK_OR_PROVIDER -> "Есть признаки сетевого сбоя или ошибки провайдера; причина не подтверждена."
            ErrorCauseCategory.PARTIAL_SIDE_EFFECT -> "Побочный эффект мог произойти частично; автоматический повтор небезопасен."
            ErrorCauseCategory.RESULT_VERIFICATION -> "Сбой возник при проверке результата; фактическое состояние требует отдельной сверки."
            ErrorCauseCategory.UNKNOWN -> "Недостаточно признаков для классификации причины."
        }
        val confidence = when (category) {
            ErrorCauseCategory.PARTIAL_SIDE_EFFECT -> 90
            ErrorCauseCategory.PLANNING_OR_CONSTRAINTS, ErrorCauseCategory.RESULT_VERIFICATION -> 75
            ErrorCauseCategory.TOOL_OR_PERMISSION, ErrorCauseCategory.NETWORK_OR_PROVIDER -> 65
            ErrorCauseCategory.UNKNOWN -> 0
        }
        return ErrorCauseHypothesis(category, confidence, rationale, false)
    }

    private fun categoryForExplicitCause(entry: ErrorAnalysisEntry, text: String): ErrorCauseCategory {
        val evidence = text.lowercase()
        return when {
            listOf("permission", "разрешен", "denied", "securityexception").any { it in evidence } ->
                ErrorCauseCategory.TOOL_OR_PERMISSION
            listOf("timeout", "timed out", "network", "соединен", "http", "provider", "сеть").any { it in evidence } ->
                ErrorCauseCategory.NETWORK_OR_PROVIDER
            listOf("verify", "verification", "провер", "критери").any { it in evidence } ->
                ErrorCauseCategory.RESULT_VERIFICATION
            listOf("plan", "план", "constraint", "ограничен").any { it in evidence } ->
                ErrorCauseCategory.PLANNING_OR_CONSTRAINTS
            else -> categoryFor(entry, text)
        }
    }

    private fun categoryFor(entry: ErrorAnalysisEntry, text: String): ErrorCauseCategory {
        val evidence = text.lowercase()
        return when {
            entry.kind == ErrorKind.SIDE_EFFECT_UNKNOWN -> ErrorCauseCategory.PARTIAL_SIDE_EFFECT
            entry.stage == ErrorStage.PLANNING || entry.kind == ErrorKind.PLAN_REJECTED -> ErrorCauseCategory.PLANNING_OR_CONSTRAINTS
            entry.stage == ErrorStage.RESULT_CHECK -> ErrorCauseCategory.RESULT_VERIFICATION
            listOf("permission", "разрешен", "denied", "securityexception").any { it in evidence } ->
                ErrorCauseCategory.TOOL_OR_PERMISSION
            listOf("timeout", "timed out", "network", "соединен", "http", "provider", "сеть").any { it in evidence } ->
                ErrorCauseCategory.NETWORK_OR_PROVIDER
            entry.stage == ErrorStage.TOOL_EXECUTION -> ErrorCauseCategory.TOOL_OR_PERMISSION
            else -> ErrorCauseCategory.UNKNOWN
        }
    }

    fun recurringPatterns(entries: List<ErrorAnalysisEntry>, minimumOccurrences: Int = 2): List<ErrorPattern> {
        val threshold = minimumOccurrences.coerceAtLeast(2)
        return entries.groupBy { it.stage to it.kind }
            .mapNotNull { (key, grouped) ->
                if (grouped.size < threshold) return@mapNotNull null
                val recommendation = when (key.second) {
                    ErrorKind.SIDE_EFFECT_UNKNOWN -> "Усилить проверку результата инструмента; не повторять операцию вслепую."
                    ErrorKind.PLAN_REJECTED -> "Проверить критерии задачи, доступность инструментов и формат плана."
                    ErrorKind.TOOL_REPORTED_FAILURE, ErrorKind.EXECUTOR_EXCEPTION -> "Проверить входные параметры, разрешения и журнал инструмента."
                    ErrorKind.RECOVERY_FAILED -> "Проверить сохранение состояния и сценарии восстановления."
                    ErrorKind.UNCLASSIFIED -> "Собрать более конкретные диагностические свидетельства."
                }
                ErrorPattern(key.first, key.second, grouped.size, grouped.map { it.taskId }.distinct(), recommendation)
            }
            .sortedByDescending { it.occurrences }
    }
}
