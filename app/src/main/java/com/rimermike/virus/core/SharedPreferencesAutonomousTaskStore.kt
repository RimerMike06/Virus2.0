package com.rimermike.virus.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Legacy importer source. Room is the primary store; this class is retained
 * temporarily so existing task checkpoints can be migrated without data loss.
 */
class SharedPreferencesAutonomousTaskStore(
    context: Context,
    preferencesName: String = DEFAULT_PREFERENCES_NAME
) : AutonomousTaskStore {

    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    override fun save(task: AutonomousTask) {
        require(task.id.isNotBlank()) { "Task id must not be blank." }
        require(task.steps.isNotEmpty() && task.steps.size <= MAX_STEPS) {
            "Task must contain between 1 and $MAX_STEPS steps."
        }
        check(preferences.edit().putString(taskKey(task.id), encode(task).toString()).commit()) {
            "Не удалось сохранить контрольную точку задачи."
        }
    }

    override fun get(taskId: String): AutonomousTask? {
        if (taskId.isBlank()) return null
        val serialized = preferences.getString(taskKey(taskId), null) ?: return null
        return decode(JSONObject(serialized))
    }

    override fun pending(): List<AutonomousTask> = allTasks()
        .filter { it.status in ACTIVE_STATUSES }
        .sortedBy { it.createdAtMillis }

    override fun all(): List<AutonomousTask> = allTasks()

    fun allTasks(): List<AutonomousTask> =
        preferences.all.entries.asSequence()
            .filter { it.key.startsWith(TASK_PREFIX) && it.value is String }
            .mapNotNull { entry ->
                runCatching { decode(JSONObject(entry.value as String)) }.getOrNull()
            }
            .sortedBy { it.createdAtMillis }
            .toList()

    private fun encode(task: AutonomousTask): JSONObject = JSONObject().apply {
        put("id", task.id)
        put("goal", task.goal)
        put("successCriteria", task.successCriteria)
        put("status", task.status.name)
        put("currentStep", task.currentStep)
        put("createdAtMillis", task.createdAtMillis)
        put("updatedAtMillis", task.updatedAtMillis)
        put("finalReport", task.finalReport ?: JSONObject.NULL)
        put("replanCount", task.replanCount)
        put("steps", JSONArray().apply {
            task.steps.forEach { step ->
                put(JSONObject().apply {
                    put("id", step.id)
                    put("instruction", step.instruction)
                    put("status", step.status.name)
                    put("attempts", step.attempts)
                    put("lastResult", step.lastResult ?: JSONObject.NULL)
                    put("outcomeUnknown", step.outcomeUnknown)
                })
            }
        })
    }

    private fun decode(json: JSONObject): AutonomousTask {
        val stepsJson = json.getJSONArray("steps")
        require(stepsJson.length() in 1..MAX_STEPS) { "Invalid saved step count." }
        val steps = List(stepsJson.length()) { index ->
            val item = stepsJson.getJSONObject(index)
            AutonomousStep(
                id = item.getString("id"),
                instruction = item.getString("instruction"),
                status = AutonomousStepStatus.valueOf(item.getString("status")),
                attempts = item.getInt("attempts"),
                lastResult = item.nullableString("lastResult"),
                outcomeUnknown = item.optBoolean("outcomeUnknown", false)
            )
        }
        val currentStep = json.getInt("currentStep")
        require(currentStep in 0..steps.size) { "Invalid saved current step." }
        return AutonomousTask(
            id = json.getString("id"),
            goal = json.getString("goal"),
            successCriteria = json.getString("successCriteria"),
            steps = steps,
            status = AutonomousTaskStatus.valueOf(json.getString("status")),
            currentStep = currentStep,
            createdAtMillis = json.getLong("createdAtMillis"),
            updatedAtMillis = json.getLong("updatedAtMillis"),
            finalReport = json.nullableString("finalReport"),
            replanCount = json.optInt("replanCount", 0)
        )
    }

    private fun JSONObject.nullableString(name: String): String? =
        if (!has(name) || isNull(name)) null else getString(name)

    private fun taskKey(id: String): String = TASK_PREFIX + id

    companion object {
        private const val DEFAULT_PREFERENCES_NAME = "virus_autonomous_tasks"
        private const val TASK_PREFIX = "task:"
        private const val MAX_STEPS = 50
        private val ACTIVE_STATUSES = setOf(
            AutonomousTaskStatus.QUEUED,
            AutonomousTaskStatus.RUNNING,
            AutonomousTaskStatus.WAITING_FOR_APPROVAL,
            AutonomousTaskStatus.APPROVAL_EXECUTING
        )
    }
}
