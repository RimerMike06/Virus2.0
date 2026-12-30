package com.rimermike.virus.core

data class AssistantToolDescriptor(val id: String, val description: String, val risk: ActionRisk)
data class ToolExecutionContext(val explicitlyConfirmed: Boolean = false)
data class ToolExecutionResult(val success: Boolean, val message: String)

interface AssistantTool {
    val descriptor: AssistantToolDescriptor
    fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult
}

/** Central safety gate for capabilities. The model cannot confirm actions on the user's behalf. */
class AssistantToolRegistry {
    private val tools = java.util.concurrent.ConcurrentHashMap<String, AssistantTool>()

    fun register(tool: AssistantTool) {
        val id = tool.descriptor.id
        require(id.isNotBlank()) { "Tool ID must not be blank." }
        require(tools.putIfAbsent(id, tool) == null) { "Tool already registered: $id" }
    }

    fun descriptors(): List<AssistantToolDescriptor> =
        tools.values.map { it.descriptor }.sortedBy { it.id }

    fun execute(
        id: String,
        arguments: Map<String, String>,
        context: ToolExecutionContext = ToolExecutionContext()
    ): ToolExecutionResult {
        val tool = tools[id] ?: return ToolExecutionResult(false, "Инструмент не найден: $id")
        if (!SafetyPolicy.isAllowed(tool.descriptor.risk, context.explicitlyConfirmed)) {
            return ToolExecutionResult(false, "Требуется явное подтверждение пользователя.")
        }
        return try { tool.execute(arguments, context) }
        catch (error: Exception) {
            ToolExecutionResult(false, "Ошибка инструмента: " + (error.message ?: "неизвестная ошибка"))
        }
    }
}
