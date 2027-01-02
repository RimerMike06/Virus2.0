package com.rimermike.virus

import android.app.Application
import com.rimermike.virus.ai.AiAssistantEngine
import com.rimermike.virus.ai.AiProviderClient
import com.rimermike.virus.ai.ChatMemoryStore
import com.rimermike.virus.ai.PendingToolApproval
import org.json.JSONObject
import com.rimermike.virus.ai.SkillStore
import com.rimermike.virus.ai.TaskPlanner
import com.rimermike.virus.core.AndroidAppManagementToolPack
import com.rimermike.virus.core.AndroidDeviceControlToolPack
import com.rimermike.virus.core.AndroidDiagnosticsTool
import com.rimermike.virus.core.AndroidDoNotDisturbTool
import com.rimermike.virus.core.AndroidFileToolPack
import com.rimermike.virus.core.AndroidManagementToolPack
import com.rimermike.virus.core.AndroidNetworkToolPack
import com.rimermike.virus.core.McpManager
import com.rimermike.virus.core.AndroidScreenToolPack
import com.rimermike.virus.core.AndroidNotificationTool
import com.rimermike.virus.core.AndroidToolPack
import com.rimermike.virus.core.AssistantToolRegistry
import com.rimermike.virus.core.AutonomousStepExecutor
import com.rimermike.virus.core.AutonomousApprovalRecovery
import com.rimermike.virus.core.StepExecutionResult
import com.rimermike.virus.core.AutonomousTaskEngine
import com.rimermike.virus.core.RoomAutonomousTaskStore
import com.rimermike.virus.core.SharedPreferencesAutonomousTaskStore
import com.rimermike.virus.core.VirusTaskDatabase
import com.rimermike.virus.security.ApiCredentialStore
import com.rimermike.virus.development.AndroidProjectWorkspaceStore
import com.rimermike.virus.development.AndroidSafProjectWorkspaceProvider
import com.rimermike.virus.development.ProjectUnderstanding
import com.rimermike.virus.development.ProjectAssistantContextProvider
import com.rimermike.virus.development.SourcePatchEngine
import com.rimermike.virus.development.ProjectBatchPatchEngine
import com.rimermike.virus.development.AndroidProjectPatchSnapshotStore

class VirusApplication : Application() {
    lateinit var taskStore: RoomAutonomousTaskStore
        private set

    private val credentials by lazy { ApiCredentialStore(applicationContext) }
    private val provider by lazy { AiProviderClient(credentials) }
    val learningMemory by lazy { com.rimermike.virus.ai.LearningMemoryStore(applicationContext) }
    val learningFeedback by lazy { com.rimermike.virus.ai.LearningFeedbackStore(applicationContext) }
    val strategyMemory by lazy { com.rimermike.virus.ai.StrategyMemoryStore(applicationContext) }

    /** Project metadata and SAF-backed workspace access for the internal Code Workshop subsystem. */
    val projectWorkspaceStore by lazy { AndroidProjectWorkspaceStore(applicationContext) }
    val projectWorkspaceProvider by lazy { AndroidSafProjectWorkspaceProvider(applicationContext) }
    val projectUnderstanding by lazy { ProjectUnderstanding(projectWorkspaceProvider) }
    /** Revision-aware preview/apply/restore engine; callers must pass explicit approval before writes. */
    val projectPatchSnapshotStore by lazy { AndroidProjectPatchSnapshotStore(applicationContext, credentials) }
    val sourcePatchEngine by lazy { SourcePatchEngine(projectWorkspaceProvider, projectPatchSnapshotStore) }
    /** Single-confirmation multi-file patch workflow with guarded compensating restore. */
    val batchPatchEngine by lazy { ProjectBatchPatchEngine(projectWorkspaceProvider, projectPatchSnapshotStore) }
    private val taskAssistant by lazy {
        AiAssistantEngine(provider, ChatMemoryStore(applicationContext), SkillStore(applicationContext), learningMemory, learningFeedback, { text -> ProjectAssistantContextProvider(projectWorkspaceStore, projectUnderstanding).contextFor(text) })
    }
    val taskPlanner by lazy { TaskPlanner(provider, learningMemory, learningFeedback, strategyMemory) }

    /** Single app-wide registry shared by chat and background task execution. */
    val toolRegistry: AssistantToolRegistry by lazy {
        AssistantToolRegistry().apply {
            register(AndroidDiagnosticsTool(applicationContext))
            AndroidToolPack.registerInto(this, applicationContext)
            AndroidManagementToolPack.registerInto(this, applicationContext)
            AndroidAppManagementToolPack.registerInto(this, applicationContext)
            register(AndroidNotificationTool(applicationContext))
            register(AndroidDoNotDisturbTool(applicationContext))
            AndroidDeviceControlToolPack.registerInto(this, applicationContext)
            AndroidFileToolPack.registerInto(this, applicationContext)
            AndroidNetworkToolPack.registerInto(this, applicationContext)
            AndroidScreenToolPack.registerInto(this, applicationContext, provider)
            register(TerminalAssistantTool(filesDir))
        }
    }

    /** MCP connections are user-initiated; app startup never contacts a remote server. */
    val mcpManager: McpManager by lazy {
        McpManager(applicationContext, credentials, toolRegistry)
    }

    /** The engine persists checkpoints in Room and executes one planned step at a time. */
    val taskEngine: AutonomousTaskEngine by lazy {
        AutonomousTaskEngine(
            store = taskStore,
            executor = AutonomousStepExecutor { task, step ->
                taskAssistant.executeTaskStep(task, step, toolRegistry)
            },
            approvalRecovery = AutonomousApprovalRecovery { task, step ->
                val proposal = runCatching { JSONObject(step.lastResult.orEmpty()) }.getOrNull()
                if (proposal == null || !proposal.optBoolean("__virus_pending_tool_approval", false)) {
                    null
                } else {
                    val toolId = proposal.optString("toolId")
                    val jsonArgs = proposal.optJSONObject("arguments") ?: JSONObject()
                    val arguments = linkedMapOf<String, String>()
                    val keys = jsonArgs.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = jsonArgs.opt(key)
                        if (value != null && value != JSONObject.NULL) arguments[key] = value.toString()
                    }
                    toolRegistry.recoverInterruptedExecution(toolId, arguments, task.updatedAtMillis)?.let {
                        StepExecutionResult(it.success, it.message)
                    }
                }
            }
        )
    }

    /**
     * Entry point for commands recognized locally by the Vosk foreground service.
     * Multi-step requests explicitly asking for a plan use TaskPlanner + the
     * persisted AutonomousTaskEngine loop; ordinary requests use the chat engine.
     */
    fun processVoiceCommand(command: String): String {
        val text = command.trim()
        require(text.isNotBlank()) { "Голосовая команда пуста." }
        val lower = text.lowercase()
        if (pendingVoiceApproval() != null) {
            return "У VIRUS уже есть действие, ожидающее подтверждения. Открой приложение и сначала реши, выполнять ли его."
        }
        val planOnly = listOf("составь план", "создай план", "спланируй").any { lower.startsWith(it) }
        val explicitExecution = listOf(
            "выполни автономную задачу", "запусти автономную задачу",
            "выполни задачу", "запусти задачу", "запланируй выполнение"
        ).any { lower.startsWith(it) }

        val decisionRoute = com.rimermike.virus.ai.DecisionEngine.classify(text)
        if (planOnly || explicitExecution ||
            decisionRoute.mode == com.rimermike.virus.ai.DecisionMode.AUTONOMOUS_TASK
        ) {
            val plan = taskPlanner.createPlan(text)
            val details = buildString {
                append("План: ").append(plan.title)
                if (plan.chosenStrategy.isNotBlank()) append(". Выбранная стратегия: ").append(plan.chosenStrategy)
                if (plan.strategyRationale.isNotBlank()) append(". Причина выбора: ").append(plan.strategyRationale)
                if (plan.alternativesConsidered.isNotEmpty()) append(". Рассмотренные альтернативы: ").append(plan.alternativesConsidered.joinToString("; "))
                append(". Шагов: ").append(plan.steps.size)
                plan.steps.forEachIndexed { index, step ->
                    append(". Шаг ").append(index + 1).append(": ").append(step)
                }
                append(". Критерий успеха: ").append(plan.successCriteria)
                if (plan.cautions.isNotEmpty()) append(". Важные ограничения: ").append(plan.cautions.joinToString("; "))
            }
            if (planOnly) {
                return details + ". План только составлен: он не сохранён и не запущен."
            }
            val task = taskEngine.create(plan.title, plan.successCriteria, plan.steps)
            runCatching { strategyMemory.recordPlan(task.id, text, plan.chosenStrategy, plan.strategyRationale, plan.alternativesConsidered) }
            AutonomousTaskWorker.enqueue(this, task.id)
            val automatic = !explicitExecution
            return details + if (automatic) {
                ". Decision Engine автоматически распознал многошаговую задачу и поставил её в очередь WorkManager. " +
                    "Действия с побочными эффектами будут остановлены до отдельного подтверждения."
            } else {
                ". Задача сохранена и поставлена в очередь WorkManager. " +
                    "Действия с побочными эффектами будут остановлены до отдельного подтверждения."
            }
        }
        val reply = taskAssistant.reply(text, toolRegistry)
        reply.pendingToolApproval?.let { proposal ->
            savePendingVoiceApproval(proposal)
            return "Я подготовил действие ${proposal.toolId}, но не выполнил его. Открой VIRUS, чтобы проверить параметры и подтвердить или отклонить операцию."
        }
        return reply.answer
    }

    fun savePendingVoiceApproval(proposal: PendingToolApproval) {
        val args = JSONObject()
        proposal.arguments.forEach { (key, value) -> args.put(key, value) }
        val payload = JSONObject()
            .put("toolId", proposal.toolId)
            .put("description", proposal.description)
            .put("arguments", args)
        val encrypted = credentials.encryptLocalData(payload.toString())
        getSharedPreferences(VOICE_APPROVAL_PREFS, MODE_PRIVATE)
            .edit().putString(KEY_PENDING_VOICE_APPROVAL, ENCRYPTED_PREFIX + encrypted).apply()
    }

    fun pendingVoiceApproval(): PendingToolApproval? {
        val raw = getSharedPreferences(VOICE_APPROVAL_PREFS, MODE_PRIVATE)
            .getString(KEY_PENDING_VOICE_APPROVAL, null) ?: return null
        return try {
            val plaintext = if (raw.startsWith(ENCRYPTED_PREFIX)) {
                credentials.decryptLocalData(raw.removePrefix(ENCRYPTED_PREFIX))
            } else {
                raw
            }
            val payload = JSONObject(plaintext)
            val argsJson = payload.optJSONObject("arguments") ?: JSONObject()
            val args = linkedMapOf<String, String>()
            val keys = argsJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = argsJson.opt(key)
                if (value != null && value != JSONObject.NULL) args[key] = value.toString()
            }
            PendingToolApproval(
                toolId = payload.getString("toolId"),
                description = payload.optString("description"),
                arguments = args
            )
        } catch (_: Exception) { null }
    }

    fun clearPendingVoiceApproval() {
        getSharedPreferences(VOICE_APPROVAL_PREFS, MODE_PRIVATE)
            .edit().remove(KEY_PENDING_VOICE_APPROVAL).apply()
    }

    override fun onCreate() {
        super.onCreate()
        val database = VirusTaskDatabase.get(this)
        taskStore = RoomAutonomousTaskStore(database.autonomousTaskDao())

        // Import all legacy task states once. The old preferences are deliberately
        // retained as a recovery source; nothing is deleted during migration.
        taskStore.importLegacy(SharedPreferencesAutonomousTaskStore(this))

        // Recover tasks persisted before a process was stopped but not yet
        // completed by WorkManager. Approval-waiting tasks remain paused.
        runCatching { taskStore.pending() }.getOrDefault(emptyList())
            .filter { it.status == com.rimermike.virus.core.AutonomousTaskStatus.QUEUED ||
                it.status == com.rimermike.virus.core.AutonomousTaskStatus.RUNNING ||
                it.status == com.rimermike.virus.core.AutonomousTaskStatus.APPROVAL_EXECUTING }
            .forEach { task ->
                runCatching { AutonomousTaskWorker.enqueue(this, task.id) }
            }
    }

    companion object {
        private const val VOICE_APPROVAL_PREFS = "virus_voice_approval"
        private const val KEY_PENDING_VOICE_APPROVAL = "pending"
        private const val ENCRYPTED_PREFIX = "keystore:v1:"
    }
}
