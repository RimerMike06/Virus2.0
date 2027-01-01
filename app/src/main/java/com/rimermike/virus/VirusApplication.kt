package com.rimermike.virus

import android.app.Application
import com.rimermike.virus.ai.AiAssistantEngine
import com.rimermike.virus.ai.AiProviderClient
import com.rimermike.virus.ai.ChatMemoryStore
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
import com.rimermike.virus.core.AutonomousTaskEngine
import com.rimermike.virus.core.RoomAutonomousTaskStore
import com.rimermike.virus.core.SharedPreferencesAutonomousTaskStore
import com.rimermike.virus.core.VirusTaskDatabase
import com.rimermike.virus.security.ApiCredentialStore

class VirusApplication : Application() {
    lateinit var taskStore: RoomAutonomousTaskStore
        private set

    private val credentials by lazy { ApiCredentialStore(applicationContext) }
    private val provider by lazy { AiProviderClient(credentials) }
    private val taskAssistant by lazy { AiAssistantEngine(provider, ChatMemoryStore(applicationContext), SkillStore(applicationContext)) }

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
        val requestsPlan = listOf(
            "составь план", "создай план", "спланируй", "автономная задача",
            "запланируй выполнение"
        ).any { lower.startsWith(it) }
        if (requestsPlan) {
            val plan = TaskPlanner(provider).createPlan(text)
            val task = taskEngine.create(plan.title, plan.successCriteria, plan.steps)
            AutonomousTaskWorker.enqueue(this, task.id)
            return "План «${plan.title}» сохранён и передан внутреннему циклу VIRUS. " +
                "Шагов: ${plan.steps.size}. Опасные действия будут остановлены до отдельного подтверждения."
        }
        return taskAssistant.reply(text, toolRegistry).answer
    }

    override fun onCreate() {
        super.onCreate()
        val database = VirusTaskDatabase.get(this)
        taskStore = RoomAutonomousTaskStore(database.autonomousTaskDao())

        // Import all legacy task states once. The old preferences are deliberately
        // retained as a recovery source; nothing is deleted during migration.
        taskStore.importLegacy(SharedPreferencesAutonomousTaskStore(this))
    }
}
