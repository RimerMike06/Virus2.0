package com.rimermike.virus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutonomousTaskEngineTest {
    private class InMemoryStore : AutonomousTaskStore {
        private val tasks = linkedMapOf<String, AutonomousTask>()
        override fun save(task: AutonomousTask) { tasks[task.id] = task }
        override fun get(taskId: String): AutonomousTask? = tasks[taskId]
        override fun pending(): List<AutonomousTask> = tasks.values.filter {
            it.status == AutonomousTaskStatus.QUEUED ||
                it.status == AutonomousTaskStatus.RUNNING ||
                it.status == AutonomousTaskStatus.WAITING_FOR_APPROVAL ||
                it.status == AutonomousTaskStatus.APPROVAL_EXECUTING
        }
        override fun all(): List<AutonomousTask> = tasks.values.toList()
    }

    @Test
    fun createPersistsQueuedTaskWithoutExecutingSteps() {
        val store = InMemoryStore()
        var executions = 0
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            executions++
            StepExecutionResult(true, "Выполнено")
        })

        val task = engine.create("Отложенная задача", "Шаг завершён", listOf("Проверить состояние"))

        assertEquals(AutonomousTaskStatus.QUEUED, task.status)
        assertEquals(0, executions)
        assertEquals(task, store.get(task.id))
        assertEquals(listOf(task), store.all())
    }

    @Test
    fun executesStepsAndPersistsCompletedState() {
        val store = InMemoryStore()
        val executed = mutableListOf<String>()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, step ->
            executed += step.instruction
            StepExecutionResult(true, "Проверено: ${step.instruction}")
        })

        val task = engine.submit("Проверить систему", "Оба шага успешны", listOf("Первый шаг", "Второй шаг"))

        assertEquals(AutonomousTaskStatus.COMPLETED, task.status)
        assertEquals(listOf("Первый шаг", "Второй шаг"), executed)
        assertEquals(2, task.currentStep)
        assertEquals(AutonomousStepStatus.SUCCEEDED, task.steps[0].status)
        assertEquals(AutonomousStepStatus.SUCCEEDED, task.steps[1].status)
        assertEquals(task, store.get(task.id))
    }

    @Test
    fun executorExceptionIsNotBlindlyRetried() {
        val store = InMemoryStore()
        var attempts = 0
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            attempts++
            throw IllegalStateException("Неизвестен итог операции")
        })

        val task = engine.submit("Не повторять неизвестное действие", "Проверить вручную", listOf("Изменить состояние"))

        assertEquals(AutonomousTaskStatus.FAILED, task.status)
        assertEquals(1, attempts)
        assertEquals(AutonomousStepStatus.FAILED, task.steps.single().status)
    }

    @Test
    fun retriesRetryableFailureWithinPolicy() {
        val store = InMemoryStore()
        var attempts = 0
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            attempts++
            if (attempts == 1) StepExecutionResult(false, "Временная ошибка", retryable = true)
            else StepExecutionResult(true, "Успешно после повтора")
        })

        val task = engine.submit("Повторить шаг", "Шаг выполнен", listOf("Проверка"))

        assertEquals(AutonomousTaskStatus.COMPLETED, task.status)
        assertEquals(2, attempts)
        assertEquals(2, task.steps.single().attempts)
    }

    @Test
    fun approvalCanResumeExactPausedStepAndContinuePlan() {
        val store = InMemoryStore()
        val executed = mutableListOf<String>()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, step ->
            executed += step.instruction
            if (step.instruction == "Изменить данные") {
                StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
            } else {
                StepExecutionResult(true, "Шаг проверен")
            }
        })

        val waiting = engine.submit(
            "Обновить конфигурацию",
            "Изменение и проверка завершены",
            listOf("Изменить данные", "Проверить результат")
        )
        assertEquals(AutonomousTaskStatus.WAITING_FOR_APPROVAL, waiting.status)
        assertEquals(0, waiting.currentStep)

        assertTrue(engine.beginApproval(waiting.id))
        val checkpoint = engine.resolveApproval(
            waiting.id,
            approved = true,
            executionResult = StepExecutionResult(true, "Пользователь подтвердил; операция выполнена и проверена")
        )

        assertEquals(AutonomousTaskStatus.QUEUED, checkpoint.status)
        assertEquals(1, checkpoint.currentStep)
        assertEquals(AutonomousStepStatus.SUCCEEDED, checkpoint.steps[0].status)
        assertEquals(listOf("Изменить данные"), executed)

        val completed = engine.resume(waiting.id)
        assertEquals(AutonomousTaskStatus.COMPLETED, completed.status)
        assertEquals(2, completed.currentStep)
        assertEquals(AutonomousStepStatus.SUCCEEDED, completed.steps[1].status)
        assertEquals(listOf("Изменить данные", "Проверить результат"), executed)
    }

    @Test
    fun approvalClaimIsSingleUseAndSurvivesEngineRecreationWithoutReplay() {
        val store = InMemoryStore()
        val executorCalls = mutableListOf<String>()
        val executor = AutonomousStepExecutor { _, step ->
            executorCalls += step.instruction
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        }
        val firstEngine = AutonomousTaskEngine(store, executor)
        val waiting = firstEngine.submit("Проверить сбой", "Не повторять действие", listOf("Изменить состояние"))

        assertTrue(firstEngine.beginApproval(waiting.id))
        assertFalse(firstEngine.beginApproval(waiting.id))
        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, store.get(waiting.id)?.status)

        val recreatedEngine = AutonomousTaskEngine(store, executor)
        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, recreatedEngine.resume(waiting.id).status)
        assertFalse(recreatedEngine.beginApproval(waiting.id))
        assertEquals(listOf("Изменить состояние"), executorCalls)
    }

    @Test
    fun denialOrCancellationCannotOverrideAnAlreadyClaimedApproval() {
        val store = InMemoryStore()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        })
        val waiting = engine.submit("Не повторять", "Проверить вручную", listOf("Операция"))

        assertTrue(engine.beginApproval(waiting.id))
        val afterDenial = engine.resolveApproval(waiting.id, approved = false)
        val afterCancel = engine.cancel(waiting.id)

        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, afterDenial.status)
        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, afterCancel.status)
    }

    @Test
    fun deniedApprovalStopsTaskWithoutRunningFollowingSteps() {
        val store = InMemoryStore()
        val executed = mutableListOf<String>()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, step ->
            executed += step.instruction
            StepExecutionResult(false, "Нужно подтверждение", waitingForApproval = true)
        })

        val waiting = engine.submit("Удалить объект", "Задача выполнена", listOf("Удалить объект", "Продолжить"))
        val stopped = engine.resolveApproval(waiting.id, approved = false)

        assertEquals(AutonomousTaskStatus.CANCELLED, stopped.status)
        assertEquals(AutonomousStepStatus.SKIPPED, stopped.steps[0].status)
        assertEquals(listOf("Удалить объект"), executed)
        assertEquals(0, stopped.currentStep)
    }

    @Test(expected = IllegalArgumentException::class)
    fun approvalCannotBeAcceptedWithoutObservedExecutionResult() {
        val store = InMemoryStore()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        })
        val waiting = engine.submit("Требуется подтверждение", "Выполнено", listOf("Шаг"))
        assertTrue(engine.beginApproval(waiting.id))
        engine.resolveApproval(waiting.id, approved = true)
    }

    @Test
    fun interruptedApprovalIsReconciledAndNotExecutedAgainWhenAlreadyApplied() {
        val store = InMemoryStore()
        var executions = 0
        val executor = AutonomousStepExecutor { _, _ ->
            executions++
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        }
        val firstEngine = AutonomousTaskEngine(store, executor)
        val waiting = firstEngine.submit("Создать папку", "Папка существует", listOf("Создать папку"))
        assertTrue(firstEngine.beginApproval(waiting.id))

        val recoveredEngine = AutonomousTaskEngine(
            store,
            executor,
            approvalRecovery = AutonomousApprovalRecovery { _, _ ->
                StepExecutionResult(true, "Папка уже существует; действие не повторялось.")
            }
        )
        val recovered = recoveredEngine.resume(waiting.id)

        assertEquals(AutonomousTaskStatus.COMPLETED, recovered.status)
        assertEquals(AutonomousStepStatus.SUCCEEDED, recovered.steps.single().status)
        assertEquals(1, executions)
    }

    @Test
    fun interruptedApprovalRemainsUnknownWhenVerifierCannotProveOutcome() {
        val store = InMemoryStore()
        val executor = AutonomousStepExecutor { _, _ ->
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        }
        val firstEngine = AutonomousTaskEngine(store, executor)
        val waiting = firstEngine.submit("Создать папку", "Папка существует", listOf("Создать папку"))
        assertTrue(firstEngine.beginApproval(waiting.id))

        val recoveredEngine = AutonomousTaskEngine(
            store,
            executor,
            approvalRecovery = AutonomousApprovalRecovery { _, _ -> null }
        )
        val recovered = recoveredEngine.resume(waiting.id)

        assertEquals(AutonomousTaskStatus.APPROVAL_EXECUTING, recovered.status)
        assertEquals(AutonomousStepStatus.PENDING, recovered.steps.single().status)
    }

    @Test
    fun cancelStopsTask() {
        val store = InMemoryStore()
        val engine = AutonomousTaskEngine(store, AutonomousStepExecutor { _, _ ->
            StepExecutionResult(false, "Ожидается подтверждение", waitingForApproval = true)
        })
        val waiting = engine.submit("Остановить", "Неважно", listOf("Шаг"))
        val cancelled = engine.cancel(waiting.id)
        assertEquals(AutonomousTaskStatus.CANCELLED, cancelled.status)
        assertNotNull(store.get(waiting.id))
        assertFalse(store.pending().contains(cancelled))
        assertTrue(cancelled.finalReport!!.contains("остановлена"))
    }
}
