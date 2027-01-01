package com.rimermike.virus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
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
import com.rimermike.virus.ai.StrategyOutcome
import com.rimermike.virus.ai.ErrorAnalysisStore
import com.rimermike.virus.ai.ErrorStage
import com.rimermike.virus.ai.ErrorKind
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
            var task = app.taskEngine.resume(taskId)
            // Replan only when the engine can prove that no earlier side effect
            // has an unknown outcome. The engine enforces the durable replan cap.
            while (task.status == AutonomousTaskStatus.FAILED && app.taskEngine.canReplan(task.id)) {
                val recoveryPlan = app.taskPlanner.createRecoveryPlan(task)
                task = app.taskEngine.replan(
                    task.id,
                    recoveryPlan.steps,
                    "Автоматический анализ неудачного шага: ${task.steps.getOrNull(task.currentStep)?.lastResult.orEmpty()}"
                )
                // Keep the latest chosen recovery strategy, not just the original plan.
                runCatching {
                    app.strategyMemory.recordPlan(
                        taskId = task.id,
                        goal = task.goal,
                        strategy = recoveryPlan.chosenStrategy,
                        rationale = recoveryPlan.strategyRationale,
                        alternatives = recoveryPlan.alternativesConsidered
                    )
                }
                task = app.taskEngine.resume(task.id)
            }
            if (task.status == AutonomousTaskStatus.FAILED) {
                val failedStep = task.steps.getOrNull(task.currentStep)
                runCatching {
                    val stepFailed = failedStep?.status == com.rimermike.virus.core.AutonomousStepStatus.FAILED
                    ErrorAnalysisStore(applicationContext).record(
                        taskId = task.id,
                        stage = if (stepFailed) ErrorStage.TOOL_EXECUTION else ErrorStage.WORKER_ORCHESTRATION,
                        kind = when {
                            failedStep?.outcomeUnknown == true -> ErrorKind.SIDE_EFFECT_UNKNOWN
                            stepFailed -> ErrorKind.TOOL_REPORTED_FAILURE
                            else -> ErrorKind.RECOVERY_FAILED
                        },
                        evidence = failedStep?.lastResult?.takeIf { it.isNotBlank() }
                            ?: task.finalReport.orEmpty().ifBlank { "Автономная задача завершилась со статусом FAILED." }
                    )
                }
            }
            when (task.status) {
                AutonomousTaskStatus.COMPLETED ->
                    runCatching { app.strategyMemory.recordOutcome(task.id, StrategyOutcome.EXECUTION_COMPLETED, task.finalReport.orEmpty()) }
                AutonomousTaskStatus.FAILED ->
                    runCatching {
                        app.strategyMemory.recordOutcome(
                            task.id,
                            if (task.steps.drop(task.currentStep).any { it.outcomeUnknown }) StrategyOutcome.UNKNOWN else StrategyOutcome.FAILED,
                            task.finalReport ?: task.steps.getOrNull(task.currentStep)?.lastResult.orEmpty()
                        )
                    }
                AutonomousTaskStatus.CANCELLED ->
                    runCatching { app.strategyMemory.recordOutcome(task.id, StrategyOutcome.CANCELLED, task.finalReport.orEmpty()) }
                else -> Unit
            }
            val output = workDataOf(
                KEY_TASK_ID to task.id,
                KEY_TASK_STATUS to task.status.name
            )
            when (task.status) {
                AutonomousTaskStatus.COMPLETED -> {
                    cancelApprovalNotification(applicationContext, task.id)
                    Result.success(output)
                }
                AutonomousTaskStatus.WAITING_FOR_APPROVAL -> {
                    notifyApprovalRequired(applicationContext, task)
                    Result.success(output)
                }
                AutonomousTaskStatus.APPROVAL_EXECUTING -> {
                    cancelApprovalNotification(applicationContext, task.id)
                    Result.success(output)
                }
                AutonomousTaskStatus.FAILED,
                AutonomousTaskStatus.CANCELLED -> {
                    cancelApprovalNotification(applicationContext, task.id)
                    Result.failure(output)
                }
                AutonomousTaskStatus.QUEUED,
                AutonomousTaskStatus.RUNNING -> Result.retry()
            }
        } catch (error: Exception) {
            runCatching {
                ErrorAnalysisStore(applicationContext).record(
                    taskId = taskId,
                    stage = ErrorStage.WORKER_ORCHESTRATION,
                    kind = ErrorKind.EXECUTOR_EXCEPTION,
                    evidence = error.message ?: error.javaClass.simpleName
                )
            }
            if (runAttemptCount < MAX_WORK_RETRIES) Result.retry()
            else Result.failure(workDataOf("error" to (error.message ?: error.javaClass.simpleName)))
        }
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
        const val KEY_TASK_STATUS = "task_status"
        private const val MAX_WORK_RETRIES = 3
        private const val APPROVAL_CHANNEL_ID = "virus_task_approvals"

        fun notifyApprovalRequired(context: Context, task: com.rimermike.virus.core.AutonomousTask) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        APPROVAL_CHANNEL_ID,
                        "VIRUS — подтверждения задач",
                        NotificationManager.IMPORTANCE_DEFAULT
                    ).apply { description = "Уведомления о действиях автономных задач, ожидающих подтверждения." }
                )
            }
            val openIntent = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(KEY_TASK_ID, task.id)
            val pending = PendingIntent.getActivity(
                context,
                notificationId(task.id),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, APPROVAL_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("VIRUS ожидает подтверждения")
                    .setContentText("Открой VIRUS, чтобы проверить действие и его параметры.")
                    .setStyle(Notification.BigTextStyle().bigText("Автономная задача остановлена до подтверждения. Подробности доступны внутри VIRUS."))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("VIRUS ожидает подтверждения")
                    .setContentText("Открой VIRUS, чтобы проверить действие и его параметры.")
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .build()
            }
            manager.notify(notificationId(task.id), notification)
        }

        fun cancelApprovalNotification(context: Context, taskId: String) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(notificationId(taskId))
        }

        private fun notificationId(taskId: String): Int = taskId.hashCode() and 0x7fffffff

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
