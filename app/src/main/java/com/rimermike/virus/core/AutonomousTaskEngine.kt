package com.rimermike.virus.core

import java.util.UUID

enum class AutonomousTaskStatus { QUEUED, RUNNING, WAITING_FOR_APPROVAL, APPROVAL_EXECUTING, COMPLETED, FAILED, CANCELLED }
enum class AutonomousStepStatus { PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED }

data class AutonomousStep(
    val id: String = UUID.randomUUID().toString(),
    val instruction: String,
    val status: AutonomousStepStatus = AutonomousStepStatus.PENDING,
    val attempts: Int = 0,
    val lastResult: String? = null,
    /** Persisted guard against replay/replanning after an ambiguous side effect. */
    val outcomeUnknown: Boolean = false
)

data class AutonomousTask(
    val id: String = UUID.randomUUID().toString(),
    val goal: String,
    val successCriteria: String,
    val steps: List<AutonomousStep>,
    val status: AutonomousTaskStatus = AutonomousTaskStatus.QUEUED,
    val currentStep: Int = 0,
    val createdAtMillis: Long,
    val updatedAtMillis: Long = createdAtMillis,
    val finalReport: String? = null,
    val replanCount: Int = 0
)

data class StepExecutionResult(
    val success: Boolean,
    val message: String,
    val waitingForApproval: Boolean = false,
    val retryable: Boolean = false,
    /** True when a side effect may have happened but its final state cannot be proven. */
    val outcomeUnknown: Boolean = false
)

fun interface AutonomousStepExecutor {
    fun execute(task: AutonomousTask, step: AutonomousStep): StepExecutionResult
}

/**
 * Checks or safely resumes a previously approved operation after process death.
 * A null result means the tool cannot prove whether the side effect happened.
 */
fun interface AutonomousApprovalRecovery {
    fun recover(task: AutonomousTask, step: AutonomousStep): StepExecutionResult?
}

/** Persistence boundary; Android storage and tests can provide different implementations. */
interface AutonomousTaskStore {
    fun save(task: AutonomousTask)
    fun get(taskId: String): AutonomousTask?
    fun pending(): List<AutonomousTask>
    fun all(): List<AutonomousTask>
}

data class AutonomousExecutionPolicy(
    val maxSteps: Int = 12,
    val maxAttemptsPerStep: Int = 2,
    val maxReplans: Int = 2
) {
    init {
        require(maxSteps in 1..50)
        require(maxAttemptsPerStep in 1..5)
        require(maxReplans in 0..5)
    }
}

/**
 * Local autonomous control loop. It owns sequencing, retries, checkpoints and task
 * lifecycle; an executor performs one bounded action and returns an observed result.
 * Destructive actions must still pass through AssistantToolRegistry's one-use approval.
 */
class AutonomousTaskEngine(
    private val store: AutonomousTaskStore,
    private val executor: AutonomousStepExecutor,
    private val policy: AutonomousExecutionPolicy = AutonomousExecutionPolicy(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val approvalRecovery: AutonomousApprovalRecovery = AutonomousApprovalRecovery { _, _ -> null }
) {
    /** Persists a new task without executing it; background schedulers can enqueue its ID. */
    fun create(goal: String, successCriteria: String, steps: List<String>): AutonomousTask {
        require(goal.isNotBlank()) { "Цель задачи не может быть пустой." }
        require(successCriteria.isNotBlank()) { "Нужно определить критерий успеха." }
        require(steps.isNotEmpty() && steps.size <= policy.maxSteps) { "Недопустимое количество шагов." }
        val now = clock()
        val task = AutonomousTask(
            goal = goal.trim(),
            successCriteria = successCriteria.trim(),
            steps = steps.map { instruction ->
                require(instruction.isNotBlank()) { "Шаг задачи не может быть пустым." }
                AutonomousStep(instruction = instruction.trim())
            },
            createdAtMillis = now,
            updatedAtMillis = now
        )
        store.save(task)
        return task
    }

    /** Creates and immediately runs a task on the caller's background executor. */
    fun submit(goal: String, successCriteria: String, steps: List<String>): AutonomousTask =
        run(create(goal, successCriteria, steps).id)

    @Synchronized
    fun canReplan(taskId: String): Boolean {
        val task = store.get(taskId) ?: return false
        return task.status == AutonomousTaskStatus.FAILED &&
            task.replanCount < policy.maxReplans &&
            task.steps.drop(task.currentStep).none { it.outcomeUnknown }
    }

    /**
     * Replace only the failed and not-yet-run tail of a task. Completed checkpoints
     * are retained. Replanning is refused after an approval claim or any step whose
     * side-effect outcome is unknown, because a new plan could duplicate that action.
     */
    @Synchronized
    fun replan(taskId: String, replacementSteps: List<String>, reason: String): AutonomousTask {
        val task = store.get(taskId) ?: throw IllegalArgumentException("Задача не найдена: $taskId")
        require(task.status == AutonomousTaskStatus.FAILED) { "Перепланировать можно только остановленную из-за ошибки задачу." }
        require(task.replanCount < policy.maxReplans) { "Исчерпан лимит перепланирований." }
        require(reason.isNotBlank()) { "Нужно указать причину перепланирования." }
        require(replacementSteps.isNotEmpty()) { "Новый план не содержит шагов." }
        val completed = task.steps.take(task.currentStep).filter { it.status == AutonomousStepStatus.SUCCEEDED }
        val failedOrPending = task.steps.drop(task.currentStep)
        require(failedOrPending.none { it.outcomeUnknown }) {
            "Результат предыдущего действия неизвестен. Перепланирование заблокировано во избежание повторного побочного эффекта."
        }
        require(completed.size + replacementSteps.size <= policy.maxSteps) {
            "Новый план превышает лимит шагов."
        }
        val updated = task.copy(
            steps = completed + replacementSteps.map { instruction ->
                require(instruction.isNotBlank()) { "Шаг нового плана не может быть пустым." }
                AutonomousStep(instruction = instruction.trim())
            },
            currentStep = completed.size,
            status = AutonomousTaskStatus.QUEUED,
            updatedAtMillis = clock(),
            finalReport = "План пересмотрен (${task.replanCount + 1}/${policy.maxReplans}). Причина: ${reason.trim()}",
            replanCount = task.replanCount + 1
        )
        store.save(updated)
        return updated
    }

    /** Resume a saved task after app restart; completed/failed/cancelled tasks are not rerun. */
    @Synchronized
    fun resume(taskId: String): AutonomousTask {
        val task = store.get(taskId) ?: throw IllegalArgumentException("Задача не найдена: $taskId")
        if (task.status == AutonomousTaskStatus.APPROVAL_EXECUTING) {
            val step = task.steps.getOrNull(task.currentStep) ?: return task
            // A tool may prove the action already happened or prove it did not and
            // safely retry the same previously approved operation. Unknown stays paused.
            val recovered = try { approvalRecovery.recover(task, step) } catch (_: Exception) { null }
                ?: return task
            return resolveApproval(taskId, approved = true, executionResult = recovered)
        }
        if (task.status in terminalStatuses || task.status == AutonomousTaskStatus.WAITING_FOR_APPROVAL) return task
        // RUNNING is checkpointed before invoking a step. If the step itself is
        // still RUNNING after process recreation, it may already have produced an
        // external side effect. Never invoke it again without a tool-specific proof.
        if (task.status == AutonomousTaskStatus.RUNNING) {
            val interrupted = task.steps.getOrNull(task.currentStep)
            if (interrupted?.status == AutonomousStepStatus.RUNNING) {
                val failed = interrupted.copy(
                    status = AutonomousStepStatus.FAILED,
                    lastResult = "Процесс прервался во время шага. Итог действия неизвестен; автоматический повтор запрещён.",
                    outcomeUnknown = true
                )
                return finish(
                    task.withStep(task.currentStep, failed),
                    AutonomousTaskStatus.FAILED,
                    "Задача остановлена после прерывания шага с неизвестным результатом. Требуется ручная проверка."
                )
            }
        }
        return run(taskId)
    }

    /**
     * Durably claims a pending approval before the side effect starts. After
     * process death, tool-specific recovery may verify the exact result or retry
     * the same approved operation only when its preconditions are still provably safe.
     * If recovery cannot establish either outcome, the task remains unknown and paused.
     */
    @Synchronized
    fun beginApproval(taskId: String): Boolean {
        val task = store.get(taskId) ?: return false
        if (task.status != AutonomousTaskStatus.WAITING_FOR_APPROVAL) return false
        val index = task.currentStep
        if (index !in task.steps.indices || task.steps[index].status != AutonomousStepStatus.PENDING) return false
        store.save(task.copy(status = AutonomousTaskStatus.APPROVAL_EXECUTING, updatedAtMillis = clock()))
        return true
    }

    /**
     * Completes the exact step that was paused for a user decision.
     * The caller must execute the approved operation only after the UI confirmation
     * and pass its observed result here. A denial never resumes the remaining plan.
     */
    @Synchronized
    fun resolveApproval(
        taskId: String,
        approved: Boolean,
        executionResult: StepExecutionResult? = null
    ): AutonomousTask {
        var task = store.get(taskId) ?: throw IllegalArgumentException("Задача не найдена: $taskId")
        if (!approved && task.status == AutonomousTaskStatus.APPROVAL_EXECUTING) return task
        require(
            if (approved) task.status == AutonomousTaskStatus.APPROVAL_EXECUTING
            else task.status == AutonomousTaskStatus.WAITING_FOR_APPROVAL
        ) { "Состояние подтверждения изменилось или уже обработано." }
        val index = task.currentStep
        require(index in task.steps.indices) { "Не найден шаг, ожидающий подтверждения." }
        val step = task.steps[index]
        require(step.status == AutonomousStepStatus.PENDING) {
            "Шаг находится в неожиданном состоянии."
        }

        if (!approved) {
            val rejected = step.copy(
                status = AutonomousStepStatus.SKIPPED,
                lastResult = "Пользователь отклонил операцию."
            )
            return finish(
                task.withStep(index, rejected),
                AutonomousTaskStatus.CANCELLED,
                "Задача остановлена: пользователь отклонил требующую подтверждения операцию."
            )
        }

        val observed = requireNotNull(executionResult) {
            "После подтверждения необходимо передать фактический результат операции."
        }
        if (!observed.success) {
            val failed = step.copy(
                status = AutonomousStepStatus.FAILED,
                lastResult = observed.message,
                outcomeUnknown = observed.outcomeUnknown
            )
            return finish(
                task.withStep(index, failed),
                AutonomousTaskStatus.FAILED,
                "Подтверждённая операция не выполнена: ${observed.message}"
            )
        }

        // Persist the approved step as a checkpoint first. The caller schedules
        // the next worker so process death cannot strand an in-memory continuation.
        return task.withStep(
            index,
            step.copy(status = AutonomousStepStatus.SUCCEEDED, lastResult = observed.message)
        ).copy(
            currentStep = index + 1,
            status = if (index + 1 >= task.steps.size) AutonomousTaskStatus.COMPLETED else AutonomousTaskStatus.QUEUED,
            updatedAtMillis = clock(),
            finalReport = if (index + 1 >= task.steps.size)
                "Все запланированные шаги завершены. Критерий успеха для отдельной итоговой проверки: ${task.successCriteria}"
            else null
        ).also(store::save)
    }

    @Synchronized
    fun cancel(taskId: String): AutonomousTask {
        val task = store.get(taskId) ?: throw IllegalArgumentException("Задача не найдена: $taskId")
        if (task.status in terminalStatuses || task.status == AutonomousTaskStatus.APPROVAL_EXECUTING) return task
        return task.copy(
            status = AutonomousTaskStatus.CANCELLED,
            updatedAtMillis = clock(),
            finalReport = "Задача остановлена пользователем."
        ).also(store::save)
    }

    private fun run(taskId: String): AutonomousTask {
        var task = store.get(taskId) ?: throw IllegalArgumentException("Задача не найдена: $taskId")
        if (task.status in terminalStatuses || task.status == AutonomousTaskStatus.WAITING_FOR_APPROVAL) return task
        task = task.copy(status = AutonomousTaskStatus.RUNNING, updatedAtMillis = clock())
        store.save(task)

        while (task.currentStep < task.steps.size) {
            val index = task.currentStep
            val step = task.steps[index]
            if (step.status == AutonomousStepStatus.SUCCEEDED) {
                task = task.copy(currentStep = index + 1, updatedAtMillis = clock())
                store.save(task)
                continue
            }
            if (step.attempts >= policy.maxAttemptsPerStep) {
                return finish(task, AutonomousTaskStatus.FAILED, "Исчерпан лимит попыток на шаге: ${step.instruction}")
            }

            val runningStep = step.copy(status = AutonomousStepStatus.RUNNING, attempts = step.attempts + 1)
            task = task.withStep(index, runningStep).copy(updatedAtMillis = clock())
            store.save(task)

            val result = try {
                executor.execute(task, runningStep)
            } catch (error: Exception) {
                // An exception does not prove that the executor had no side effect.
                // Keep the task failed and visible instead of blindly replaying it.
                StepExecutionResult(
                    false,
                    error.message ?: error.javaClass.simpleName,
                    retryable = false,
                    outcomeUnknown = true
                )
            }

            if (result.waitingForApproval) {
                val waiting = runningStep.copy(status = AutonomousStepStatus.PENDING, lastResult = result.message)
                return task.withStep(index, waiting).copy(
                    status = AutonomousTaskStatus.WAITING_FOR_APPROVAL,
                    updatedAtMillis = clock(),
                    finalReport = result.message
                ).also(store::save)
            }

            if (result.success) {
                task = task.withStep(index, runningStep.copy(status = AutonomousStepStatus.SUCCEEDED, lastResult = result.message))
                    .copy(currentStep = index + 1, updatedAtMillis = clock(), finalReport = null)
                store.save(task)
                continue
            }

            val failed = runningStep.copy(
                status = AutonomousStepStatus.FAILED,
                lastResult = result.message,
                outcomeUnknown = result.outcomeUnknown
            )
            task = task.withStep(index, failed).copy(updatedAtMillis = clock())
            store.save(task)
            if (!result.retryable || failed.attempts >= policy.maxAttemptsPerStep) {
                return finish(task, AutonomousTaskStatus.FAILED, "Шаг не выполнен: ${result.message}")
            }
            task = task.withStep(index, failed.copy(status = AutonomousStepStatus.PENDING))
                .copy(updatedAtMillis = clock())
            store.save(task)
        }

        return finish(task, AutonomousTaskStatus.COMPLETED, "Все запланированные шаги завершены. Критерий успеха для отдельной итоговой проверки: ${task.successCriteria}")
    }

    private fun finish(task: AutonomousTask, status: AutonomousTaskStatus, report: String) =
        task.copy(status = status, updatedAtMillis = clock(), finalReport = report).also(store::save)

    private fun AutonomousTask.withStep(index: Int, step: AutonomousStep) =
        copy(steps = steps.toMutableList().also { it[index] = step })

    companion object {
        private val terminalStatuses = setOf(
            AutonomousTaskStatus.COMPLETED,
            AutonomousTaskStatus.FAILED,
            AutonomousTaskStatus.CANCELLED
        )
    }
}
