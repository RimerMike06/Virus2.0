package com.rimermike.virus

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.rimermike.virus.core.AutonomousTaskStatus
import java.util.concurrent.TimeUnit

/** Resumes a persisted task in a process-independent WorkManager job. */
class AutonomousTaskWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID)
            ?: return Result.failure(workDataOf("error" to "Не указан ID задачи."))
        val app = applicationContext as? VirusApplication
            ?: return Result.failure(workDataOf("error" to "Не удалось получить приложение VIRUS."))

        return try {
            val task = app.taskEngine.resume(taskId)
            val output = workDataOf(
                KEY_TASK_ID to task.id,
                KEY_TASK_STATUS to task.status.name
            )
            when (task.status) {
                AutonomousTaskStatus.COMPLETED,
                AutonomousTaskStatus.WAITING_FOR_APPROVAL -> Result.success(output)
                AutonomousTaskStatus.FAILED,
                AutonomousTaskStatus.CANCELLED -> Result.failure(output)
                AutonomousTaskStatus.QUEUED,
                AutonomousTaskStatus.RUNNING -> Result.retry()
            }
        } catch (error: Exception) {
            if (runAttemptCount < MAX_WORK_RETRIES) Result.retry()
            else Result.failure(workDataOf("error" to (error.message ?: error.javaClass.simpleName)))
        }
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val KEY_TASK_STATUS = "task_status"
        private const val MAX_WORK_RETRIES = 3

        fun enqueue(context: Context, taskId: String) {
            require(taskId.isNotBlank()) { "ID задачи не может быть пустым." }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<AutonomousTaskWorker>()
                .setInputData(workDataOf(KEY_TASK_ID to taskId))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "virus-autonomous-task-$taskId",
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
