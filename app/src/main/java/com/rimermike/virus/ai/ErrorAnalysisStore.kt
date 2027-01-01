package com.rimermike.virus.ai

import android.content.Context
import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ErrorStage { PLANNING, TOOL_EXECUTION, RESULT_CHECK, WORKER_ORCHESTRATION, UNKNOWN }
enum class ErrorKind { PLAN_REJECTED, TOOL_REPORTED_FAILURE, SIDE_EFFECT_UNKNOWN, EXECUTOR_EXCEPTION, RECOVERY_FAILED, UNCLASSIFIED }

data class ErrorAnalysisEntry(
    val id: String = UUID.randomUUID().toString(),
    val taskId: String,
    val stage: ErrorStage,
    val kind: ErrorKind,
    val evidence: String,
    val cause: String? = null,
    val causeVerified: Boolean = false,
    val createdAtMillis: Long = System.currentTimeMillis()
)

data class ErrorAnalysisSummary(
    val totalEntries: Int,
    val hypotheses: Map<String, ErrorCauseHypothesis>,
    val recurringPatterns: List<ErrorPattern>
)

/** Stores observed failure evidence separately from inferred causes. */
class ErrorAnalysisStore(
    context: Context,
    private val maxEntries: Int = 200,
    private val clock: () -> Long = System::currentTimeMillis
) {
    init { require(maxEntries > 0) { "maxEntries must be positive." } }

    private val prefs = context.applicationContext.getSharedPreferences("virus_error_analysis", Context.MODE_PRIVATE)
    private val encryption = ApiCredentialStore(context.applicationContext)

    @Synchronized
    fun record(
        taskId: String,
        stage: ErrorStage,
        kind: ErrorKind,
        evidence: String,
        cause: String? = null,
        causeVerified: Boolean = false
    ): ErrorAnalysisEntry {
        require(taskId.isNotBlank())
        require(!causeVerified || !cause.isNullOrBlank()) {
            "A verified cause must include a non-blank explanation."
        }
        val entry = ErrorAnalysisEntry(
            taskId = taskId,
            stage = stage,
            kind = kind,
            evidence = evidence.take(2_000),
            cause = cause?.take(1_000),
            causeVerified = causeVerified,
            createdAtMillis = clock()
        )
        val updated = (all().filterNot { it.taskId == taskId && it.stage == stage && it.kind == kind } + entry)
            .takeLast(maxEntries)
        persist(updated)
        return entry
    }

    @Synchronized
    fun all(): List<ErrorAnalysisEntry> {
        val stored = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        val raw = try {
            if (stored.startsWith(PREFIX)) encryption.decryptLocalData(stored.removePrefix(PREFIX)) else stored
        } catch (_: Exception) { return emptyList() }
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val taskId = item.optString("taskId")
                    if (taskId.isBlank()) continue
                    add(ErrorAnalysisEntry(
                        id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                        taskId = taskId,
                        stage = enumValue(item.optString("stage"), ErrorStage.UNKNOWN),
                        kind = enumValue(item.optString("kind"), ErrorKind.UNCLASSIFIED),
                        evidence = item.optString("evidence"),
                        cause = item.optString("cause").takeIf(String::isNotBlank),
                        causeVerified = item.optBoolean("causeVerified", false),
                        createdAtMillis = item.optLong("createdAtMillis")
                    ))
                }
            }.takeLast(maxEntries)
        } catch (_: Exception) { emptyList() }
    }

    @Synchronized
    fun diagnosticSummary(): ErrorAnalysisSummary {
        val entries = all()
        return ErrorAnalysisSummary(
            totalEntries = entries.size,
            hypotheses = entries.takeLast(50).associate { it.id to ErrorAnalysisAnalyzer.classify(it) },
            recurringPatterns = ErrorAnalysisAnalyzer.recurringPatterns(entries)
        )
    }

    @Synchronized
    fun remove(taskId: String): Boolean {
        val current = all()
        val updated = current.filterNot { it.taskId == taskId }
        if (updated.size == current.size) return false
        persist(updated)
        return true
    }

    private fun persist(entries: List<ErrorAnalysisEntry>) {
        val array = JSONArray()
        entries.takeLast(maxEntries).forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("taskId", entry.taskId)
                put("stage", entry.stage.name)
                put("kind", entry.kind.name)
                put("evidence", entry.evidence)
                put("cause", entry.cause.orEmpty())
                put("causeVerified", entry.causeVerified)
                put("createdAtMillis", entry.createdAtMillis)
            })
        }
        prefs.edit().putString(KEY_ENTRIES, PREFIX + encryption.encryptLocalData(array.toString())).apply()
    }

    private inline fun <reified T : Enum<T>> enumValue(value: String, fallback: T): T =
        runCatching { enumValueOf<T>(value) }.getOrDefault(fallback)

    companion object {
        private const val KEY_ENTRIES = "entries"
        private const val PREFIX = "keystore:v1:"
    }
}
