package com.rimermike.virus.core

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import android.content.Context
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Entity(
    tableName = "autonomous_tasks",
    indices = [Index(value = ["status", "createdAtMillis"])]
)
data class AutonomousTaskEntity(
    @PrimaryKey val id: String,
    val status: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val payload: String
)

@Dao
interface AutonomousTaskDao {
    @Upsert
    suspend fun upsert(entity: AutonomousTaskEntity)

    @Query("SELECT * FROM autonomous_tasks WHERE id = :id")
    suspend fun findById(id: String): AutonomousTaskEntity?

    @Query("SELECT * FROM autonomous_tasks WHERE status IN ('QUEUED','RUNNING','WAITING_FOR_APPROVAL','APPROVAL_EXECUTING') ORDER BY createdAtMillis")
    suspend fun findPending(): List<AutonomousTaskEntity>

    @Query("SELECT * FROM autonomous_tasks ORDER BY createdAtMillis")
    suspend fun findAll(): List<AutonomousTaskEntity>

    @Query("SELECT COUNT(*) FROM autonomous_tasks")
    suspend fun count(): Int
}

@Database(entities = [AutonomousTaskEntity::class], version = 1, exportSchema = false)
abstract class VirusTaskDatabase : RoomDatabase() {
    abstract fun autonomousTaskDao(): AutonomousTaskDao

    companion object {
        @Volatile private var instance: VirusTaskDatabase? = null

        fun get(context: Context): VirusTaskDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    VirusTaskDatabase::class.java,
                    "virus_tasks.db"
                ).build().also { instance = it }
            }
    }
}

/**
 * Adapter for the existing synchronous engine contract. Database work is always
 * dispatched to IO; callers do not execute Room queries on the main thread.
 * A later runtime API migration can replace this bridge with suspend methods.
 */
class RoomAutonomousTaskStore(
    private val dao: AutonomousTaskDao
) : AutonomousTaskStore {
    override fun save(task: AutonomousTask) = io {
        require(task.id.isNotBlank())
        require(task.steps.isNotEmpty() && task.steps.size <= MAX_STEPS)
        dao.upsert(
            AutonomousTaskEntity(
                id = task.id,
                status = task.status.name,
                createdAtMillis = task.createdAtMillis,
                updatedAtMillis = task.updatedAtMillis,
                payload = encode(task).toString()
            )
        )
    }

    override fun get(taskId: String): AutonomousTask? = io {
        dao.findById(taskId)?.let { decode(JSONObject(it.payload)) }
    }

    override fun pending(): List<AutonomousTask> = io {
        dao.findPending().map { decode(JSONObject(it.payload)) }
    }

    override fun all(): List<AutonomousTask> = io {
        dao.findAll().map { decode(JSONObject(it.payload)) }
    }

    fun importLegacy(legacy: SharedPreferencesAutonomousTaskStore): Int = io {
        if (dao.count() != 0) return@io 0
        val tasks = legacy.allTasks()
        tasks.forEach { task ->
            dao.upsert(
                AutonomousTaskEntity(
                    id = task.id,
                    status = task.status.name,
                    createdAtMillis = task.createdAtMillis,
                    updatedAtMillis = task.updatedAtMillis,
                    payload = encode(task).toString()
                )
            )
        }
        tasks.size
    }

    private fun encode(task: AutonomousTask) = JSONObject().apply {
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
        val stepArray = json.getJSONArray("steps")
        require(stepArray.length() in 1..MAX_STEPS)
        val steps = List(stepArray.length()) { index ->
            val item = stepArray.getJSONObject(index)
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
        require(currentStep in 0..steps.size)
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

    private fun JSONObject.nullableString(key: String): String? =
        if (!has(key) || isNull(key)) null else getString(key)

    private fun <T> io(block: suspend () -> T): T = runBlocking {
        withContext(Dispatchers.IO) { block() }
    }

    companion object { private const val MAX_STEPS = 50 }
}
