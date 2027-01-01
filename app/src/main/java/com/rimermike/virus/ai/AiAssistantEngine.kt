package com.rimermike.virus.ai

import com.rimermike.virus.core.AssistantToolRegistry
import com.rimermike.virus.core.AgentRuntime
import com.rimermike.virus.core.AutonomousTask
import com.rimermike.virus.core.AutonomousStep
import com.rimermike.virus.core.StepExecutionResult
import org.json.JSONArray
import org.json.JSONObject

data class PendingToolApproval(
    val toolId: String,
    val description: String,
    val arguments: Map<String, String>
)

data class AssistantReply(
    val answer: String,
    val conversation: List<ChatMessage>,
    val pendingToolApproval: PendingToolApproval? = null
)

private data class PendingToolProposal(
    val toolId: String,
    val description: String,
    val arguments: Map<String, String>
)

private data class ToolConversationOutcome(
    val answer: String,
    val executedTools: Int = 0,
    val failedTools: Int = 0,
    val blockedTools: Int = 0,
    val pendingProposal: PendingToolProposal? = null
)

/** Provider gateway, tool execution and local conversation memory. */
class AiAssistantEngine(
    private val provider: AiProviderClient,
    private val memory: ChatMemoryStore,
    private val skillStore: SkillStore? = null,
    private val learningMemory: LearningMemoryStore? = null,
    private val learningFeedback: LearningFeedbackStore? = null,
    private val projectContextProvider: ((String) -> String?)? = null
) {
    @Synchronized
    fun reply(userText: String, tools: AssistantToolRegistry? = null): AssistantReply {
        val text = userText.trim()
        require(text.isNotBlank()) { "Сообщение пустое." }
        val previous = memory.load()
        val context = (previous + ChatMessage("user", text)).takeLast(MAX_CONTEXT_MESSAGES)
        val registeredDescriptors = tools?.descriptors().orEmpty()
        val registeredToolIds = registeredDescriptors.map { it.id }.toSet()
        val allowedToolIds = skillStore?.allowedToolIdsFor(text, registeredToolIds)
        val descriptors = if (allowedToolIds == null) registeredDescriptors
            else registeredDescriptors.filter { it.id in allowedToolIds }
        val projectContext = runCatching { projectContextProvider?.invoke(text) }.getOrNull().orEmpty()
        val systemPrompt = buildSystemPrompt(descriptors, text, registeredToolIds, projectContext)
        var pendingApproval: PendingToolApproval? = null
        val explicitOutcome = if (tools == null || descriptors.isEmpty()) null
            else resolveExplicitRequests(text, tools, descriptors)
        val answer = when {
            explicitOutcome?.pendingProposal != null -> {
                val proposal = explicitOutcome.pendingProposal
                pendingApproval = PendingToolApproval(proposal.toolId, proposal.description, proposal.arguments)
                "VIRUS подготовил действие «${proposal.toolId}». Оно не выполнено и ожидает твоего одноразового подтверждения."
            }
            explicitOutcome != null -> explicitOutcome.answer
            tools == null || descriptors.isEmpty() -> provider.sendConversation(systemPrompt, context)
            else -> {
                val toolOutcome = runToolConversation(
                    systemPrompt,
                    context.map { ProviderMessage(it.role, it.content) },
                    tools,
                    ToolKnowledgeCatalog.providerDefinitions(descriptors),
                    captureApprovalProposal = true
                )
                if (toolOutcome.pendingProposal != null) {
                    val proposal = toolOutcome.pendingProposal
                    pendingApproval = PendingToolApproval(proposal.toolId, proposal.description, proposal.arguments)
                    "VIRUS подготовил действие «${proposal.toolId}». Оно не выполнено и ожидает твоего одноразового подтверждения."
                } else if (toolOutcome.answer.contains("не принял формат запроса с инструментами", ignoreCase = true)) {
                    provider.sendConversation(
                        systemPrompt + "\n\nВызов инструментов недоступен у подключённых провайдеров. Отвечай только текстом и не утверждай, что выполнял действия.",
                        context
                    )
                } else {
                    toolOutcome.answer
                }
            }
        }

        if (isProviderError(answer)) return AssistantReply(answer, previous)
        memory.append(ChatMessage("user", text))
        memory.append(ChatMessage("assistant", answer))
        return AssistantReply(answer, memory.load(), pendingApproval)
    }

    /**
     * Deterministic routing handles clearly phrased local commands before the
     * model call. It shares the same schema and approval gates as LLM tool calls.
     */
    private fun resolveExplicitRequests(
        userText: String,
        registry: AssistantToolRegistry,
        availableDescriptors: List<com.rimermike.virus.core.AssistantToolDescriptor>
    ): ToolConversationOutcome? {
        val requests = AgentRuntime(registry).resolveExplicitRequests(userText)
        if (requests.isEmpty()) return null
        val registered = availableDescriptors.associateBy { it.id }
        val resolved = requests.map { request ->
            val descriptor = registered[request.toolId]
                ?: return ToolConversationOutcome(
                    "Активный навык или политика VIRUS не разрешает инструмент ${request.toolId}. Ничего не выполнено.",
                    blockedTools = requests.size
                )
            val schemaError = ToolKnowledgeCatalog.validateArguments(descriptor, request.arguments)
            if (schemaError != null) {
                return ToolConversationOutcome(
                    "Явная команда не выполнена: параметры инструмента ${request.toolId} некорректны. $schemaError",
                    blockedTools = requests.size
                )
            }
            request to descriptor
        }

        val approvalRequests = resolved.filter { (request, _) ->
            registry.requiresApproval(request.toolId, request.arguments)
        }
        if (approvalRequests.isNotEmpty()) {
            if (requests.size != 1) {
                return ToolConversationOutcome(
                    "Команда содержит несколько операций, среди которых есть действие с побочным эффектом. Чтобы избежать частичного выполнения, ничего не запущено. Попроси выполнить такие действия по одному.",
                    blockedTools = requests.size
                )
            }
            val (request, descriptor) = approvalRequests.single()
            return ToolConversationOutcome(
                answer = "Ожидается подтверждение операции ${request.toolId}.",
                blockedTools = 1,
                pendingProposal = PendingToolProposal(request.toolId, descriptor.description, registry.bindApprovalArguments(request.toolId, request.arguments) ?: request.arguments)
            )
        }

        if (resolved.any { (request, descriptor) ->
                !ToolKnowledgeCatalog.mayAutoExecute(request.toolId, request.arguments, descriptor.risk, userText)
            }) return null

        val results = resolved.map { (request, _) ->
            request.toolId to registry.execute(request.toolId, request.arguments)
        }
        val successes = results.count { it.second.success }
        val failures = results.size - successes
        return ToolConversationOutcome(
            answer = results.joinToString("\n\n") { (id, result) ->
                "[$id] " + (if (result.success) "Успешно: " else "Ошибка: ") + result.message
            },
            executedTools = successes,
            failedTools = failures
        )
    }

    /** Executes one planned task step; success requires at least one successful tool call. */
    @Synchronized
    fun executeTaskStep(
        task: AutonomousTask,
        step: AutonomousStep,
        tools: AssistantToolRegistry
    ): StepExecutionResult {
        val registeredDescriptors = tools.descriptors()
        val registeredToolIds = registeredDescriptors.map { it.id }.toSet()
        val allowedToolIds = skillStore?.allowedToolIdsFor(step.instruction, registeredToolIds)
        val descriptors = if (allowedToolIds == null) registeredDescriptors
            else registeredDescriptors.filter { it.id in allowedToolIds }
        if (descriptors.isEmpty()) {
            return StepExecutionResult(false, "Активные навыки не разрешают ни одного инструмента для этого шага. Шаг остановлен без выполнения.")
        }
        val prompt = """
Цель автономной задачи: ${task.goal}
Критерий успеха всей задачи: ${task.successCriteria}
Текущий шаг: ${step.instruction}

Выполни только этот шаг. Используй инструменты VIRUS, если это возможно.
Не переходи к следующим шагам и не утверждай выполнение без успешного результата инструмента.
Если шаг требует изменения данных, внешней передачи, запуска UI или иного действия,
которое требует подтверждения, сформируй ровно один точный вызов подходящего инструмента
с полными аргументами и остановись. Не выполняй этот вызов и не переходи к другим шагам:
VIRUS покажет пользователю инструмент и параметры для одноразового подтверждения.
""".trimIndent()
        val projectContext = runCatching {
            projectContextProvider?.invoke("${task.goal}\n${step.instruction}")
        }.getOrNull().orEmpty()
        val outcome = runToolConversation(
            buildSystemPrompt(descriptors, step.instruction, registeredToolIds, projectContext),
            listOf(ProviderMessage("user", prompt)),
            tools,
            ToolKnowledgeCatalog.providerDefinitions(descriptors),
            captureApprovalProposal = true
        )
        outcome.pendingProposal?.let { proposal ->
            val encoded = JSONObject()
                .put("__virus_pending_tool_approval", true)
                .put("toolId", proposal.toolId)
                .put("description", proposal.description)
                .put("arguments", JSONObject(proposal.arguments))
                .toString()
            return StepExecutionResult(false, encoded, waitingForApproval = true)
        }
        return when {
            isProviderError(outcome.answer) ->
                // A provider error is retryable only when this attempt executed no
                // tools. If any tool already ran, replaying the step could duplicate
                // a side effect whose outcome is not fully known.
                StepExecutionResult(
                    false,
                    outcome.answer,
                    retryable = outcome.executedTools == 0 && outcome.failedTools == 0,
                    outcomeUnknown = outcome.executedTools > 0 || outcome.failedTools > 0
                )
            outcome.executedTools > 0 && outcome.failedTools == 0 && outcome.blockedTools == 0 ->
                StepExecutionResult(true, outcome.answer)
            outcome.blockedTools > 0 ->
                StepExecutionResult(false, "Шаг требует действия вне разрешённого автоматического режима. Нужен отдельный пользовательский сценарий подтверждения. ${outcome.answer}")
            outcome.failedTools > 0 ->
                StepExecutionResult(
                    false,
                    "Инструмент не смог выполнить шаг. ${outcome.answer}",
                    retryable = false,
                    outcomeUnknown = outcome.executedTools > 0 || outcome.failedTools > 0
                )
            else ->
                StepExecutionResult(false, "Не удалось подтвердить выполнение шага: модель не вызвала подходящий инструмент. ${outcome.answer}")
        }
    }

    private fun buildSystemPrompt(
        descriptors: List<com.rimermike.virus.core.AssistantToolDescriptor>,
        userText: String,
        registeredToolIds: Set<String> = descriptors.map { it.id }.toSet(),
        additionalContext: String = ""
    ): String {
        val catalog = if (descriptors.isEmpty()) "" else ToolKnowledgeCatalog.render(descriptors)
        val skills = skillStore?.renderForPrompt(userText, registeredToolIds).orEmpty()
        val learnedContext = learningMemory?.renderForPrompt(userText).orEmpty()
        val feedbackContext = learningFeedback?.renderForPrompt().orEmpty()
        return listOf(VirusPersona.SYSTEM_PROMPT, catalog, skills, learnedContext, feedbackContext, additionalContext)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }

    private fun runToolConversation(
        systemPrompt: String,
        messages: List<ProviderMessage>,
        registry: AssistantToolRegistry,
        definitions: List<ProviderToolDefinition>,
        captureApprovalProposal: Boolean = false
    ): ToolConversationOutcome {
        val conversation = messages.toMutableList()
        val userIntent = messages.lastOrNull()?.content.orEmpty()
        var executed = 0
        var failed = 0
        var blocked = 0
        var pendingProposal: PendingToolProposal? = null
        repeat(MAX_TOOL_ROUNDS) {
            val response = provider.sendWithTools(systemPrompt, conversation, definitions)
            if (isProviderError(response.content) && response.toolCalls.isEmpty()) {
                return ToolConversationOutcome(response.content, executed, failed, blocked)
            }
            if (response.toolCalls.isEmpty()) {
                return ToolConversationOutcome(
                    response.content.ifBlank { "Модель вернула пустой ответ." },
                    executed, failed, blocked
                )
            }

            // Preflight the whole batch: never execute harmless-looking calls
            // from a batch that also contains a side-effecting operation.
            val approvalCandidates = response.toolCalls.mapNotNull { call ->
                if (call.id.isBlank() || !call.argumentsValid) return@mapNotNull null
                val id = definitions.firstOrNull { it.functionName == call.functionName }?.id
                    ?: return@mapNotNull null
                val args = call.arguments.toStringMap()
                val descriptor = registry.descriptors().firstOrNull { it.id == id }
                    ?: return@mapNotNull null
                if (ToolKnowledgeCatalog.validateArguments(descriptor, args) != null) return@mapNotNull null
                if (!registry.requiresApproval(id, args)) return@mapNotNull null
                PendingToolProposal(id, descriptor.description, registry.bindApprovalArguments(id, args) ?: args)
            }
            if (approvalCandidates.isNotEmpty()) {
                if (captureApprovalProposal && response.toolCalls.size == 1) {
                    val proposal = approvalCandidates.first()
                    return ToolConversationOutcome(
                        answer = "Ожидается подтверждение операции " + proposal.toolId + ".",
                        executedTools = executed,
                        failedTools = failed,
                        blockedTools = blocked + 1,
                        pendingProposal = proposal
                    )
                }
                return ToolConversationOutcome(
                    answer = "Пакет вызовов содержит действие, требующее подтверждения. Ни один вызов из этого пакета не выполнен; попроси VIRUS выполнить действия по одному.",
                    executedTools = executed,
                    failedTools = failed,
                    blockedTools = blocked + response.toolCalls.size
                )
            }

            val assistantCalls = JSONArray()
            response.toolCalls.forEach { call ->
                assistantCalls.put(JSONObject()
                    .put("id", call.id)
                    .put("type", "function")
                    .put("function", JSONObject()
                        .put("name", call.functionName)
                        .put("arguments", call.arguments.toString())))
            }
            conversation += ProviderMessage(
                role = "assistant",
                content = response.content.takeIf { it.isNotBlank() },
                toolCalls = assistantCalls
            )

            response.toolCalls.take(MAX_TOOL_CALLS_PER_ROUND).forEach { call ->
                val toolId = definitions.firstOrNull { it.functionName == call.functionName }?.id
                val args = call.arguments.toStringMap()
                val descriptor = toolId?.let { id -> registry.descriptors().firstOrNull { it.id == id } }
                val result = when {
                    call.id.isBlank() -> {
                        blocked++
                        "Инструмент не запущен: провайдер не передал идентификатор вызова."
                    }
                    !call.argumentsValid -> {
                        blocked++
                        "Инструмент не запущен: параметры вызова имеют неверный JSON-формат."
                    }
                    toolId == null || descriptor == null -> {
                        blocked++
                        "Инструмент не запущен: неизвестное имя функции."
                    }
                    ToolKnowledgeCatalog.validateArguments(descriptor, args) != null -> {
                        blocked++
                        "Инструмент не запущен: параметры не соответствуют схеме. " +
                            ToolKnowledgeCatalog.validateArguments(descriptor, args).orEmpty()
                    }
                    !ToolKnowledgeCatalog.mayAutoExecute(toolId, args, descriptor.risk, userIntent) -> {
                        if (captureApprovalProposal && response.toolCalls.size == 1 &&
                            registry.requiresApproval(toolId, args)) {
                            pendingProposal = PendingToolProposal(toolId, descriptor.description, registry.bindApprovalArguments(toolId, args) ?: args)
                            blocked++
                            "Операция ожидает явного подтверждения пользователя."
                        } else {
                            blocked++
                            "Инструмент $toolId не запускался. Автоматический режим разрешает только проверенные read-only операции; остальные действия требуют отдельного подтверждения."
                        }
                    }
                    else -> registry.execute(toolId, args).let {
                        if (it.success) {
                            executed++
                            "Успешно: ${it.message}"
                        } else {
                            failed++
                            "Ошибка: ${it.message}"
                        }
                    }
                }
                conversation += ProviderMessage(
                    role = "tool",
                    content = result.take(MAX_TOOL_RESULT_CHARS),
                    toolCallId = call.id
                )
            }
            pendingProposal?.let { proposal ->
                return ToolConversationOutcome(
                    answer = "Ожидается подтверждение операции " + proposal.toolId + ".",
                    executedTools = executed,
                    failedTools = failed,
                    blockedTools = blocked,
                    pendingProposal = proposal
                )
            }
            if (response.toolCalls.size > MAX_TOOL_CALLS_PER_ROUND) {
                return ToolConversationOutcome(
                    "Остановил выполнение: модель запросила слишком много инструментов за один шаг. Последние результаты не запускались.",
                    executed, failed, blocked + response.toolCalls.size - MAX_TOOL_CALLS_PER_ROUND
                )
            }
        }
        return ToolConversationOutcome(
            "Остановил последовательность вызовов инструментов после достижения лимита.",
            executed, failed, blocked
        )
    }

    private fun JSONObject.toStringMap(): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val iterator = keys()
        while (iterator.hasNext()) {
            val key = iterator.next()
            val value = opt(key)
            if (value == null || value == JSONObject.NULL) continue
            result[key] = value.toString()
        }
        return result
    }

    private fun isProviderError(value: String): Boolean =
        value.startsWith("Сначала настрой ИИ-провайдера") ||
            value.startsWith("Нет сохранённого API-ключа") ||
            value.startsWith("Ошибка подключения:")

    @Synchronized
    fun recordApprovedToolResult(toolId: String, result: String, success: Boolean) {
        val status = if (success) "выполнено" else "не выполнено"
        memory.append(ChatMessage("assistant", "Результат подтверждённого действия $toolId: $status. $result"))
    }

    fun history(): List<ChatMessage> = memory.load()
    fun clearHistory() = memory.clear()

    companion object {
        private const val MAX_CONTEXT_MESSAGES = 24
        private const val MAX_TOOL_ROUNDS = 5
        private const val MAX_TOOL_CALLS_PER_ROUND = 4
        private const val MAX_TOOL_RESULT_CHARS = 12_000
    }
}
