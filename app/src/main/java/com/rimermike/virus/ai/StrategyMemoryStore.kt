package com.rimermike.virus.ai

import android.content.Context
import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

enum class StrategyOutcome { PROPOSED, EXECUTION_COMPLETED, FAILED, UNKNOWN, CANCELLED;
    val isReusableObservation: Boolean
        get() = this == EXECUTION_COMPLETED || this == FAILED
}

data class StrategyMemoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val goal: String,
    val strategy: String,
    val rationale: String,
    val alternatives: List<String>,
    val outcome: StrategyOutcome = StrategyOutcome.PROPOSED,
    val outcomeDetails: String = "",
    val createdAtMillis: Long,
    val updatedAtMillis: Long = createdAtMillis
)

/**
 * Keeps strategy choices and observed execution outcomes. An executed task is not
 * treated as proof that its goal was achieved; it is labelled execution-completed.
 */
class StrategyMemoryStore(
    context: Context,
    private val maxEntries: Int = 150,
    private val clock: () -> Long = System::currentTimeMillis
) {
    init { require(maxEntries > 0) { "maxEntries must be positive." } }

    private val preferencesContext = context.applicationContext
    private val preferences = preferencesContext
        .getSharedPreferences("virus_strategy_memory", Context.MODE_PRIVATE)
    private val encryption = ApiCredentialStore(context.applicationContext)

    @Synchronized
    fun recordPlan(
        taskId: String,
        goal: String,
        strategy: String,
        rationale: String,
        alternatives: List<String>
    ) {
        require(taskId.isNotBlank() && goal.isNotBlank() && strategy.isNotBlank())
        val current = load()
        val existing = current.firstOrNull { it.taskId == taskId }
        val now = clock()
        val entry = StrategyMemoryEntry(
            id = existing?.id ?: UUID.randomUUID().toString(),
            taskId = taskId,
            goal = goal.take(4_000),
            strategy = strategy.take(1_000),
            rationale = rationale.take(2_000),
            alternatives = alternatives.map { it.take(1_000) }.take(8),
            outcome = existing?.outcome ?: StrategyOutcome.PROPOSED,
            outcomeDetails = existing?.outcomeDetails.orEmpty(),
            createdAtMillis = existing?.createdAtMillis ?: now,
            updatedAtMillis = now
        )
        persist((current.filterNot { it.taskId == taskId } + entry).takeLast(maxEntries))
    }

    @Synchronized
    fun recordOutcome(taskId: String, outcome: StrategyOutcome, details: String = ""): Boolean {
        require(outcome != StrategyOutcome.PROPOSED) { "Outcome must describe an observed execution state." }
        val current = load()
        val index = current.indexOfFirst { it.taskId == taskId }
        if (index < 0) return false
        val updated = current.toMutableList()
        updated[index] = updated[index].copy(
            outcome = outcome,
            outcomeDetails = details.take(2_000),
            updatedAtMillis = clock()
        )
        persist(updated)
        return true
    }

    @Synchronized
    fun all(): List<StrategyMemoryEntry> = load()

    @Synchronized
    fun remove(taskId: String): Boolean {
        val current = load()
        val updated = current.filterNot { it.taskId == taskId }
        if (updated.size == current.size) return false
        persist(updated)
        return true
    }

    /** Supplies only observed outcomes; unknown and merely proposed strategies are excluded. */
    fun renderForPrompt(goal: String, limit: Int = 4): String {
        val entries = load().asSequence()
            .filter { it.outcome.isReusableObservation }
            .map { it to StrategyMemoryMatcher.score(goal, it) }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<StrategyMemoryEntry, Int>> { it.second }
                .thenByDescending { it.first.updatedAtMillis })
            .take(limit.coerceAtLeast(0))
            .map { it.first }
            .toList()
        val diagnostics = ErrorAnalysisStore(preferencesContext).diagnosticSummary()
        if (entries.isEmpty() && diagnostics.recurringPatterns.isEmpty()) return ""
        return buildString {
            if (entries.isNotEmpty()) {
                append("История ранее выбранных стратегий VIRUS (это наблюдения об исполнении, не доказательство достижения цели):")
                entries.forEach { entry ->
                    append("\n- Цель: ").append(entry.goal)
                    append("\n  Стратегия: ").append(entry.strategy)
                    append("\n  Итог исполнения: ").append(entry.outcome.name)
                    if (entry.outcomeDetails.isNotBlank()) append(" — ").append(entry.outcomeDetails)
                    append("\n  Обоснование: ").append(entry.rationale)
                    if (entry.alternatives.isNotEmpty()) append("\n  Альтернативы: ").append(entry.alternatives.joinToString("; "))
                }
                append("\nИспользуй историю только как дополнительный опыт. Не объявляй стратегию успешной без проверки конечного критерия.")
            }
            if (diagnostics.recurringPatterns.isNotEmpty()) {
                append("\nНаблюдаемые повторяющиеся сбои (диагностические подсказки, не подтверждённые причины):")
                diagnostics.recurringPatterns.forEach { pattern ->
                    append("\n- ").append(pattern.stage.name).append("/").append(pattern.kind.name)
                    append(": ").append(pattern.occurrences).append(" наблюдений. Рекомендация: ").append(pattern.recommendation)
                }
                append("\nНе трактуй эти подсказки как доказанный root cause; проверь условия текущей задачи независимо.")
            }
        }
    }

    private fun load(): List<StrategyMemoryEntry> {
        val stored = preferences.getString(KEY_ENTRIES, null) ?: return emptyList()
        val raw = try {
            if (stored.startsWith(ENCRYPTED_PREFIX)) encryption.decryptLocalData(stored.removePrefix(ENCRYPTED_PREFIX))
            else {
                persistRaw(stored)
                stored
            }
        } catch (_: Exception) { return emptyList() }
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val taskId = item.optString("taskId")
                    val goal = item.optString("goal")
                    val strategy = item.optString("strategy")
                    if (taskId.isBlank() || goal.isBlank() || strategy.isBlank()) continue
                    val alternativesJson = item.optJSONArray("alternatives") ?: JSONArray()
                    val alternatives = (0 until alternativesJson.length()).mapNotNull { alternativesJson.optString(it).takeIf(String::isNotBlank) }
                    val outcome = runCatching { StrategyOutcome.valueOf(item.optString("outcome")) }
                        .getOrDefault(StrategyOutcome.UNKNOWN)
                    add(StrategyMemoryEntry(
                        id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                        taskId = taskId,
                        goal = goal,
                        strategy = strategy,
                        rationale = item.optString("rationale"),
                        alternatives = alternatives,
                        outcome = outcome,
                        outcomeDetails = item.optString("outcomeDetails"),
                        createdAtMillis = item.optLong("createdAtMillis"),
                        updatedAtMillis = item.optLong("updatedAtMillis")
                    ))
                }
            }.takeLast(maxEntries)
        } catch (_: Exception) { emptyList() }
    }

    private fun persist(entries: List<StrategyMemoryEntry>) {
        val array = JSONArray()
        entries.takeLast(maxEntries).forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("taskId", entry.taskId)
                put("goal", entry.goal)
                put("strategy", entry.strategy)
                put("rationale", entry.rationale)
                put("alternatives", JSONArray(entry.alternatives))
                put("outcome", entry.outcome.name)
                put("outcomeDetails", entry.outcomeDetails)
                put("createdAtMillis", entry.createdAtMillis)
                put("updatedAtMillis", entry.updatedAtMillis)
            })
        }
        persistRaw(array.toString())
    }

    private fun persistRaw(raw: String) {
        preferences.edit().putString(KEY_ENTRIES, ENCRYPTED_PREFIX + encryption.encryptLocalData(raw)).apply()
    }

    companion object {
        private const val KEY_ENTRIES = "entries"
        private const val ENCRYPTED_PREFIX = "keystore:v1:"
    }
}

object StrategyMemoryMatcher {
    private val ignored = setOf("это", "как", "для", "или", "что", "при", "the", "and", "for", "with", "from", "that")
    fun score(query: String, entry: StrategyMemoryEntry): Int {
        val tokens = Regex("[\\p{L}\\p{N}]{3,}")
            .findAll(query.lowercase(Locale.ROOT))
            .map { it.value }.filterNot { it in ignored }.toSet()
        if (tokens.isEmpty()) return 0
        val goalTokens = Regex("[\\p{L}\\p{N}]{3,}")
            .findAll(entry.goal.lowercase(Locale.ROOT)).map { it.value }.toSet()
        val strategyTokens = Regex("[\\p{L}\\p{N}]{3,}")
            .findAll(entry.strategy.lowercase(Locale.ROOT)).map { it.value }.toSet()
        return tokens.intersect(goalTokens).size * 3 + tokens.intersect(strategyTokens).size
    }
}
