package com.rimermike.virus.core

import java.util.UUID

data class AssistantTask(val id: String = UUID.randomUUID().toString(), val text: String)

enum class TaskStatus { COMPLETED, REJECTED, UNSUPPORTED, FAILED }

data class TaskExecutionResult(val taskId: String, val status: TaskStatus, val message: String)

interface AssistantModule {
    val id: String
    val description: String
    fun canHandle(task: AssistantTask): Boolean
    fun execute(task: AssistantTask): TaskExecutionResult
}

/** Routes requests to local modules. An AI provider can be added behind this boundary later. */
class AssistantCore(private val modules: ModuleRegistry) {
    fun submit(text: String): TaskExecutionResult {
        val normalized = text.trim()
        val task = AssistantTask(text = normalized)
        if (normalized.isEmpty()) {
            return TaskExecutionResult(task.id, TaskStatus.REJECTED, "Задача пустая. Опиши, что нужно сделать.")
        }
        val module = modules.findHandler(task)
            ?: return TaskExecutionResult(task.id, TaskStatus.UNSUPPORTED, "Пока нет подключённого модуля для этой задачи.")
        return try {
            module.execute(task)
        } catch (exception: Exception) {
            TaskExecutionResult(
                task.id,
                TaskStatus.FAILED,
                "Модуль ${module.id} завершился с ошибкой: ${exception.message ?: exception.javaClass.simpleName}",
            )
        }
    }
}
