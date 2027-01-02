package com.rimermike.virus

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import com.rimermike.virus.security.ApiCredentialStore
import com.rimermike.virus.ai.AiProviderClient
import com.rimermike.virus.ai.PendingToolApproval
import com.rimermike.virus.ai.AiAssistantEngine
import com.rimermike.virus.ai.ChatMemoryStore
import com.rimermike.virus.ai.TaskPlanner
import com.rimermike.virus.ai.SkillStore
import com.rimermike.virus.ai.LearningMemoryTrust
import com.rimermike.virus.ai.LearningFeedbackKind
import com.rimermike.virus.ai.AssistantSkill
import com.rimermike.virus.core.AndroidDiagnosticsTool
import com.rimermike.virus.core.AndroidToolPack
import com.rimermike.virus.core.AndroidManagementToolPack
import com.rimermike.virus.core.AndroidAppManagementToolPack
import com.rimermike.virus.core.AndroidNotificationTool
import com.rimermike.virus.core.AndroidDoNotDisturbTool
import com.rimermike.virus.core.AndroidFileToolPack
import com.rimermike.virus.core.AndroidSelectedFileTool
import com.rimermike.virus.core.AndroidNetworkToolPack
import com.rimermike.virus.core.AndroidDeviceControlToolPack
import com.rimermike.virus.core.AndroidFileManagerToolPack
import com.rimermike.virus.core.AssistantToolRegistry
import com.rimermike.virus.core.VirusAccessibilityService
import com.rimermike.virus.development.ProjectKind
import com.rimermike.virus.development.ProjectWorkspace
import com.rimermike.virus.development.ProjectTextDocument
import com.rimermike.virus.development.ProjectAssistantContextProvider
import com.rimermike.virus.development.CodeWorkshopPanel
import com.rimermike.virus.development.ProjectBatchFileProposal
import com.rimermike.virus.development.ProjectBatchProposal
import java.util.UUID
import android.net.Uri
import java.util.concurrent.Executors
import java.util.Locale

class MainActivity : Activity() {
    companion object {
        private const val REQUEST_READ_FILE = 4102
        private const val REQUEST_CREATE_FILE = 4103
        private const val REQUEST_DELETE_FILE = 4104
        private const val REQUEST_SELECT_FILE_TREE = 4105
        private const val REQUEST_INSTALL_APK = 4106
        private const val REQUEST_SAVE_DIAGNOSTICS = 4107
        private const val REQUEST_VOICE_INPUT = 4108
        private const val REQUEST_RECORD_AUDIO = 4109
        private const val REQUEST_WAKE_WORD_PERMISSIONS = 4110
        private const val REQUEST_TASK_NOTIFICATIONS = 4111
        private const val REQUEST_SELECT_PROJECT_TREE = 4112
    }
    private var pendingTextToSave: String? = null
    private var pendingDiagnosticArchive: ByteArray? = null
    private val pageColor = Color.rgb(13, 18, 28)
    private val panelColor = Color.rgb(25, 33, 47)
    private val primaryText = Color.rgb(240, 244, 250)
    private val secondaryText = Color.rgb(166, 180, 199)
    private lateinit var providerStatus: TextView
    private var speechOutput: TextToSpeech? = null
    private var speechOutputReady = false
    private var voiceInputTarget: EditText? = null
    private var chatOutput: TextView? = null
    private var voiceApprovalDialogVisible = false
    private val credentials by lazy { ApiCredentialStore(applicationContext) }
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val providerClient by lazy { AiProviderClient(credentials) }
    private val learningMemory by lazy { (application as VirusApplication).learningMemory }
    private val learningFeedback by lazy { (application as VirusApplication).learningFeedback }
    private val strategyMemory by lazy { (application as VirusApplication).strategyMemory }
    private var activeCodeWorkshopProject: ProjectWorkspace? = null
    private var activeCodeWorkshopDocument: ProjectTextDocument? = null
    private var codeWorkshopPanel: CodeWorkshopPanel? = null
    private val assistant by lazy { AiAssistantEngine(providerClient, ChatMemoryStore(applicationContext), SkillStore(applicationContext), learningMemory, learningFeedback, { text ->
        val app = application as VirusApplication
        ProjectAssistantContextProvider(app.projectWorkspaceStore, app.projectUnderstanding).contextFor(
            text, activeCodeWorkshopProject, activeCodeWorkshopDocument
        )
    }) }
    private val taskPlanner by lazy { TaskPlanner(providerClient, learningMemory, learningFeedback, strategyMemory) }
    private val skillStore by lazy { SkillStore(applicationContext) }
    private val toolRegistry by lazy { (application as VirusApplication).toolRegistry }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = pageColor
        window.navigationBarColor = pageColor
        window.decorView.systemUiVisibility = 0

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(24))
            setBackgroundColor(pageColor)
        }

        content.addView(label("VIRUS", 34, primaryText, true))
        content.addView(label("2.0  •  ТВОЙ ИИ-НАПАРНИК", 13, secondaryText, true))
        content.addView(space(24))
        val chatPanel = panel("Диалог с VIRUS", "Вирус учитывает историю разговора и помогает планировать многошаговые задачи.")
        val promptInput = EditText(this).apply {
            hint = "Напиши сообщение VIRUS"
            setTextColor(primaryText)
            setHintTextColor(secondaryText)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        val answer = label("История диалога появится здесь.", 14, secondaryText, false).apply {
            setPadding(dp(4), dp(6), dp(4), dp(10))
        }
        chatOutput = answer
        answer.text = assistant.history().joinToString("\n\n") { (if (it.role == "user") "Ты" else "VIRUS") + ":\n" + it.content }
        val historyScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(answer, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        var historyExpanded = true
        val historyHeader = label("ИСТОРИЯ ДИАЛОГА  •  СВЕРНУТЬ СВАЙПОМ", 11, secondaryText, true).apply {
            setPadding(dp(4), dp(8), dp(4), dp(8))
            isClickable = true
            isFocusable = true
        }
        val historyArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setBackgroundColor(Color.rgb(18, 25, 38))
            addView(historyHeader, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(historyScroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(184)
            ))
        }
        historyHeader.setOnTouchListener(object : View.OnTouchListener {
            private var downY = 0f
            override fun onTouch(view: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        val delta = event.rawY - downY
                        if (kotlin.math.abs(delta) >= dp(32)) {
                            historyExpanded = delta < 0
                        } else {
                            historyExpanded = !historyExpanded
                        }
                        historyScroll.visibility = if (historyExpanded) View.VISIBLE else View.GONE
                        historyHeader.text = if (historyExpanded) {
                            "ИСТОРИЯ ДИАЛОГА  •  СВЕРНУТЬ СВАЙПОМ"
                        } else {
                            "ИСТОРИЯ ДИАЛОГА СВЁРНУТА  •  РАЗВЕРНУТЬ СВАЙПОМ"
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> return true
                }
                return true
            }
        })
        val sendButton = Button(this).apply {
            text = "Отправить ИИ"
            setOnClickListener {
                val prompt = promptInput.text?.toString()?.trim().orEmpty()
                if (prompt.isBlank()) {
                    showMessage("Сначала напиши сообщение.")
                } else {
                    promptInput.text?.clear()
                    isEnabled = false
                    text = "Отправка…"
                    answer.text = "VIRUS подключается к ИИ…"
                    aiExecutor.execute {
                        var pendingApproval: PendingToolApproval? = null
                        var pendingCodeProposal: Triple<String, String, String>? = null
                        var pendingBatchCodeProposal: ProjectBatchProposal? = null
                        val requestedDocumentSnapshot = activeCodeWorkshopDocument
                        val result = try {
                            val route = com.rimermike.virus.ai.DecisionEngine.classify(prompt)
                            if (route.mode == com.rimermike.virus.ai.DecisionMode.AUTONOMOUS_TASK) {
                                val planned = taskPlanner.createPlan(prompt)
                                val app = application as VirusApplication
                                val saved = app.taskEngine.create(
                                    planned.title,
                                    planned.successCriteria,
                                    planned.steps
                                )
                                runCatching { strategyMemory.recordPlan(saved.id, prompt, planned.chosenStrategy, planned.strategyRationale, planned.alternativesConsidered) }
                                AutonomousTaskWorker.enqueue(this@MainActivity, saved.id)
                                buildString {
                                    append("Decision Engine: сложная задача распознана автоматически.")
                                    append("\nПричины: ").append(route.reasons.joinToString("; "))
                                    append("\n\n").append(planned.title)
                                    if (planned.chosenStrategy.isNotBlank()) {
                                        append("\n\nВыбранная стратегия: ").append(planned.chosenStrategy)
                                    }
                                    if (planned.strategyRationale.isNotBlank()) {
                                        append("\nПочему выбрана: ").append(planned.strategyRationale)
                                    }
                                    if (planned.alternativesConsidered.isNotEmpty()) {
                                        append("\nРассмотренные альтернативы:")
                                        planned.alternativesConsidered.forEach { append("\n• ").append(it) }
                                    }
                                    append("\nШагов: ").append(planned.steps.size)
                                    append("\nКритерий успеха: ").append(planned.successCriteria)
                                    if (planned.cautions.isNotEmpty()) {
                                        append("\n\nОграничения:")
                                        planned.cautions.forEach { append("\n• ").append(it) }
                                    }
                                    append("\n\nЗадача сохранена и поставлена в очередь. ID: ").append(saved.id)
                                    append("\nОперации, требующие подтверждения, останутся остановленными до твоего разрешения.")
                                }
                            } else {
                                val reply = assistant.reply(prompt, toolRegistry)
                                pendingApproval = reply.pendingToolApproval
                                pendingBatchCodeProposal = extractBatchCodeProposal(reply.answer)
                                pendingCodeProposal = if (pendingBatchCodeProposal == null) extractCodeProposal(reply.answer, requestedDocumentSnapshot) else null
                                val transcript = reply.conversation.joinToString("\n\n") { item ->
                                    (if (item.role == "user") "Ты" else "VIRUS") + ":\n" + item.content
                                }
                                transcript.ifBlank { reply.answer }
                            }
                        } catch (error: Exception) {
                            "Ошибка: " + (error.message ?: "неизвестная ошибка")
                        }
                        runOnUiThread {
                            answer.text = result
                            answer.post { historyScroll.fullScroll(View.FOCUS_DOWN) }
                            pendingApproval?.let { showChatToolApproval(it, answer) }
                            pendingBatchCodeProposal?.let { codeWorkshopPanel?.offerAiBatchProposal(it) }
                            pendingCodeProposal?.let { (path, expected, proposed) ->
                                codeWorkshopPanel?.offerAiProposal(path, expected, proposed)
                            }
                            isEnabled = true
                            text = "Отправить ИИ"
                        }
                    }
                }
            }
        }
        chatPanel.addView(historyArea, 3, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(232)
        ))
        chatPanel.addView(space(8))
        chatPanel.addView(promptInput)
        chatPanel.addView(sendButton)
        chatPanel.addView(Button(this).apply {
            text = "Обучить VIRUS / исправить ответ"
            setOnClickListener { showLearningFeedback(answer.text?.toString().orEmpty()) }
        })
        chatPanel.addView(Button(this).apply {
            text = "Добавить новое знание"
            setOnClickListener { showLearningLessonDialog() }
        })
        chatPanel.addView(Button(this).apply {
            text = "🎙 Сказать запрос"
            setOnClickListener { startVoiceInput(promptInput) }
        })
        chatPanel.addView(Button(this).apply {
            text = "🔊 Прослушать ответ"
            setOnClickListener {
                val spoken = answer.text?.toString()?.trim().orEmpty()
                if (spoken.isBlank()) {
                    showMessage("Пока нечего озвучивать.")
                } else if (!speechOutputReady) {
                    showMessage("Синтез речи ещё не готов или язык не поддерживается.")
                } else {
                    speechOutput?.speak(spoken.take(4000), TextToSpeech.QUEUE_FLUSH, null, "virus-answer")
                }
            }
        }) 
        val wakeWordInput = EditText(this).apply {
            hint = "Ключевое слово, например Вирус"
            setSingleLine(true)
            setText(getSharedPreferences(com.rimermike.virus.core.VoskWakeWordService.PREFERENCES, MODE_PRIVATE)
                .getString(com.rimermike.virus.core.VoskWakeWordService.KEY_WAKE_WORD, com.rimermike.virus.core.VoskWakeWordService.DEFAULT_WAKE_WORD))
        }
        val wakePanel = panel(
            "Голосовая активация",
            "Локальный Vosk распознаёт ключевое слово и следующую команду без отправки аудио в облако. При первом запуске скачивается проверенная русская модель (~46 МБ). Пока функция включена, микрофон работает в фоне, Android показывает постоянное уведомление. Это расходует батарею. Остановка доступна здесь и в уведомлении."
        )
        wakePanel.addView(wakeWordInput)
        wakePanel.addView(Button(this).apply {
            text = "Сохранить ключевое слово"
            setOnClickListener {
                val keyword = wakeWordInput.text?.toString()?.trim().orEmpty()
                if (keyword.length !in 2..40 || !keyword.matches(Regex("[\\p{L}][\\p{L}\\s-]*"))) {
                    showMessage("Ключевое слово должно содержать 2–40 букв, пробелов или дефисов и начинаться с буквы.")
                } else {
                    getSharedPreferences(com.rimermike.virus.core.VoskWakeWordService.PREFERENCES, MODE_PRIVATE)
                        .edit().putString(com.rimermike.virus.core.VoskWakeWordService.KEY_WAKE_WORD, keyword).apply()
                    showMessage("Ключевое слово сохранено: «$keyword». Если прослушивание уже включено, перезапусти его.")
                }
            }
        })
        wakePanel.addView(Button(this).apply {
            text = "Включить активацию по слову"
            setOnClickListener { requestWakeWordStart() }
        })
        wakePanel.addView(Button(this).apply {
            text = "Остановить прослушивание"
            setOnClickListener {
                stopService(Intent(this@MainActivity, com.rimermike.virus.core.VoskWakeWordService::class.java))
                showMessage("Фоновое прослушивание остановлено.")
            }
        })
        chatPanel.addView(space(12))
        chatPanel.addView(wakePanel)
        chatPanel.addView(Button(this).apply {
            text = "Составить план задачи"
            setOnClickListener {
                val task = promptInput.text?.toString()?.trim().orEmpty()
                if (task.isBlank()) {
                    showMessage("Напиши задачу, для которой нужен план.")
                } else {
                    isEnabled = false
                    text = "Составляю план…"
                    aiExecutor.execute {
                        var planFailure: String? = null
                        val planned = try {
                            taskPlanner.createPlan(task)
                        } catch (error: Exception) {
                            planFailure = error.message ?: error.javaClass.simpleName
                            null
                        }
                        val result = if (planned == null) {
                            "Не удалось составить план. Причина: ${planFailure ?: "неизвестная ошибка"}"
                        } else {
                            buildString {
                                append(planned.title)
                                if (planned.chosenStrategy.isNotBlank()) append("\n\nВыбранная стратегия: ").append(planned.chosenStrategy)
                                if (planned.strategyRationale.isNotBlank()) append("\nПочему выбрана: ").append(planned.strategyRationale)
                                if (planned.alternativesConsidered.isNotEmpty()) {
                                    append("\nРассмотренные альтернативы:")
                                    planned.alternativesConsidered.forEach { append("\n• ").append(it) }
                                }
                                append("\n\nКритерий успеха: ").append(planned.successCriteria)
                                planned.steps.forEachIndexed { index, step -> append("\n\n").append(index + 1).append(". ").append(step) }
                                if (planned.cautions.isNotEmpty()) {
                                    append("\n\nВажно:")
                                    planned.cautions.forEach { append("\n• ").append(it) }
                                }
                                append("\n\nАвтоматически выполняются только разрешённые read-only операции. Шаги, требующие изменения данных или внешних действий, пока будут остановлены.")
                                append("\n\nПлан ещё не выполнялся.")
                            }
                        }
                        runOnUiThread {
                            val dialog = AlertDialog.Builder(this@MainActivity)
                                .setTitle("План VIRUS")
                                .setMessage(result)
                                .setNeutralButton("Копировать текст") { _, _ ->
                                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("План VIRUS", result))
                                    Toast.makeText(this@MainActivity, "Весь текст плана скопирован", Toast.LENGTH_SHORT).show()
                                }
                                .setPositiveButton(if (planned == null) "Закрыть" else "Сохранить и запустить") { _, _ ->
                                    if (planned != null) {
                                        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                                            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_TASK_NOTIFICATIONS)
                                        }
                                        try {
                                            val saved = (application as VirusApplication).taskEngine.create(
                                                planned.title,
                                                planned.successCriteria,
                                                planned.steps
                                            )
                                            runCatching { strategyMemory.recordPlan(saved.id, task, planned.chosenStrategy, planned.strategyRationale, planned.alternativesConsidered) }
                                            AutonomousTaskWorker.enqueue(this@MainActivity, saved.id)
                                            showMessage("Задача сохранена и поставлена в очередь фонового выполнения. ID: ${saved.id}")
                                        } catch (error: Exception) {
                                            showMessage("Не удалось запустить задачу: ${error.message ?: error.javaClass.simpleName}")
                                        }
                                    }
                                }
                                .setNegativeButton("Отмена", null)
                                .create()
                            dialog.show()
                            isEnabled = true
                            text = "Составить план задачи"
                        }
                    }
                }
            }
        })
        chatPanel.addView(Button(this).apply {
            text = "Мои автономные задачи"
            setOnClickListener {
                isEnabled = false
                aiExecutor.execute {
                    val tasks = try {
                        (application as VirusApplication).taskStore.all()
                            .sortedByDescending { it.updatedAtMillis }
                            .take(10)
                    } catch (error: Exception) {
                        emptyList()
                    }
                    val report = if (tasks.isEmpty()) {
                        "Сохранённых задач пока нет."
                    } else {
                        tasks.joinToString("\n\n--------------------\n\n") { task ->
                            buildString {
                                append(task.goal).append("\n")
                                append("Статус: ").append(task.status.name)
                                append(" • Шаг ").append((task.currentStep + 1).coerceAtMost(task.steps.size))
                                    .append("/").append(task.steps.size)
                                task.steps.forEachIndexed { index, step ->
                                    append("\n").append(if (step.status.name == "SUCCEEDED") "✓" else if (step.status.name == "FAILED") "✗" else "•")
                                        .append(" ").append(index + 1).append(". ").append(step.instruction)
                                    step.lastResult?.takeIf { it.isNotBlank() }?.let { append("\n  ").append(it.take(240)) }
                                }
                                task.finalReport?.takeIf { it.isNotBlank() }?.let { append("\n\nИтог: ").append(it.take(500)) }
                                append("\nID: ").append(task.id)
                            }
                        }
                    }
                    runOnUiThread {
                        if (tasks.isEmpty()) {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Автономные задачи")
                                .setMessage("Сохранённых задач пока нет.")
                                .setPositiveButton("Закрыть", null)
                                .show()
                        } else {
                            val labels = tasks.map { task ->
                                val pending = when (task.status) {
                                    com.rimermike.virus.core.AutonomousTaskStatus.WAITING_FOR_APPROVAL -> " • нужно подтверждение"
                                    com.rimermike.virus.core.AutonomousTaskStatus.APPROVAL_EXECUTING -> " • результат действия неизвестен"
                                    else -> ""
                                }
                                task.goal.take(54) + " — " + task.status.name + pending
                            }.toTypedArray()
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Автономные задачи")
                                .setItems(labels) { _, index -> showAutonomousTaskDetails(tasks[index].id) }
                                .setNegativeButton("Закрыть", null)
                                .show()
                        }
                        isEnabled = true
                    }
                }
            }
        })
        chatPanel.addView(Button(this).apply {
            text = "Диагностика ошибок и проверка знаний"
            setOnClickListener {
                isEnabled = false
                aiExecutor.execute {
                    val app = application as VirusApplication
                    val diagnostics = com.rimermike.virus.ai.ErrorAnalysisStore(this@MainActivity).diagnosticSummary()
                    val knowledge = app.learningMemory.all()
                    val statuses = knowledge.groupingBy {
                        com.rimermike.virus.ai.KnowledgeValidationEngine.evaluate(it).status
                    }.eachCount()
                    val report = buildString {
                        append("Ошибок в памяти: ").append(diagnostics.totalEntries)
                        append("\nПовторяющиеся паттерны: ").append(diagnostics.recurringPatterns.size)
                        diagnostics.recurringPatterns.take(8).forEach { pattern ->
                            append("\n\n• ").append(pattern.stage.name).append(" / ").append(pattern.kind.name)
                            append(" — ").append(pattern.occurrences).append(" наблюдений")
                            append("\nРекомендация: ").append(pattern.recommendation)
                        }
                        append("\n\nПоследние диагностические гипотезы:")
                        diagnostics.hypotheses.values.toList().takeLast(5).forEach { hypothesis ->
                            append("\n• ").append(hypothesis.category.name)
                                .append(" (уверенность ").append(hypothesis.confidence).append("%)")
                                .append(if (hypothesis.verified) " — подтверждено" else " — гипотеза")
                        }
                        append("\n\nЗаписей в Learning Memory: ").append(knowledge.size)
                        if (statuses.isNotEmpty()) {
                            statuses.forEach { (status, count) ->
                                append("\n• ").append(status.name).append(": ").append(count)
                            }
                        }
                        append("\n\nПользовательское подтверждение не означает независимую проверку фактов.")
                    }
                    runOnUiThread {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Диагностика VIRUS")
                            .setMessage(report)
                            .setPositiveButton("Закрыть", null)
                            .show()
                        isEnabled = true
                    }
                }
            }
        })
        chatPanel.addView(Button(this).apply {
            text = "Очистить историю диалога"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Очистить историю?")
                    .setMessage("Все сохранённые сообщения будут удалены с этого устройства. API-ключи не затрагиваются.")
                    .setPositiveButton("Очистить") { _, _ ->
                        assistant.clearHistory()
                        answer.text = "История диалога очищена."
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
        content.addView(chatPanel)
        content.addView(space(14))
        val workshopPanel = CodeWorkshopPanel(
            this,
            onAddProject = {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(intent, REQUEST_SELECT_PROJECT_TREE)
            },
            onActiveDocumentChanged = { project, document ->
                activeCodeWorkshopProject = project
                activeCodeWorkshopDocument = document
            }
        )
        codeWorkshopPanel = workshopPanel
        content.addView(workshopPanel)
        content.addView(space(14))
        val accessibilityPanel = panel(
            "Управление экраном",
            "Для чтения структуры экрана, снимков и подтверждённых жестов включи службу VIRUS в настройках специальных возможностей Android. Доступ можно отключить в любой момент."
        )
        accessibilityPanel.addView(Button(this).apply {
            text = "Открыть настройки специальных возможностей"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                } catch (error: Exception) {
                    showMessage("Не удалось открыть настройки: ${error.message ?: error.javaClass.simpleName}")
                }
            }
        })
        content.addView(accessibilityPanel)
        content.addView(space(14))
        val skillsPanel = panel(
            "Навыки VIRUS",
            "Навыки — локальные инструкции для типовых задач. Они не запускают код и не обходят разрешения или подтверждения."
        )
        skillsPanel.addView(Button(this).apply {
            text = "Мои навыки"
            setOnClickListener {
                val skills = skillStore.all()
                if (skills.isEmpty()) {
                    showMessage("Пока нет пользовательских навыков.")
                } else {
                    val labels = skills.map { "${if (it.enabled) "●" else "○"} ${it.name} — ${it.id}" }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Навыки: выбери для включения/отключения")
                        .setItems(labels) { _, index ->
                            val selected = skills[index]
                            try {
                                skillStore.setEnabled(selected.id, !selected.enabled)
                                showMessage("Навык «${selected.name}»: ${if (selected.enabled) "отключён" else "включён"}.")
                            } catch (error: Exception) {
                                showMessage("Не удалось изменить навык: ${error.message}")
                            }
                        }
                        .setNegativeButton("Закрыть", null)
                        .show()
                }
            }
        })
        skillsPanel.addView(Button(this).apply {
            text = "Создать навык"
            setOnClickListener { showSkillCreateDialog() }
        })
        content.addView(skillsPanel)
        content.addView(space(14))
        val mcpPanel = panel(
            "MCP-интеграции",
            "Подключай удалённые MCP-серверы по HTTPS. Инструменты сервера считаются недоверенными и каждый вызов требует отдельного подтверждения."
        )
        mcpPanel.addView(Button(this).apply {
            text = "Подключить / обновить MCP-сервер"
            setOnClickListener { showMcpConnectDialog() }
        })
        mcpPanel.addView(Button(this).apply {
            text = "Инструменты подключённого MCP"
            setOnClickListener { showMcpToolsDialog() }
        })
        mcpPanel.addView(Button(this).apply {
            text = "Отключить MCP-сервер"
            setOnClickListener {
                try {
                    (application as VirusApplication).mcpManager.disconnect()
                    showMessage("MCP-сервер отключён. Его инструменты удалены из реестра.")
                } catch (error: Exception) {
                    showMessage("Не удалось отключить MCP: ${error.message}")
                }
            }
        })
        content.addView(mcpPanel)
        content.addView(space(14))
        content.addView(panel(
            "Ядро VIRUS",
            "ИИ-ядро: личность, контекст диалога и планирование задач. История хранится локально."
        ))
        content.addView(space(14))
        val providerPanel = panel(
            "ИИ-провайдер",
            "Ключи API хранятся в зашифрованном виде на этом устройстве."
        )
        providerStatus = label("", 12, Color.rgb(116, 210, 170), true)
        providerPanel.addView(space(8))
        providerPanel.addView(providerStatus)
        providerPanel.addView(space(10))
        providerPanel.addView(Button(this).apply {
            text = "Настроить провайдера"
            setOnClickListener { showProviderSettings() }
        })
        content.addView(providerPanel)
        content.addView(space(14))

        content.addView(panel(
            "Голосовое общение",
            "Голосовой движок, непрерывный диалог и активация по слову «Вирус» — в разработке."
        ))
        content.addView(space(14))
        content.addView(panel(
            "Инструменты и разработка",
            "Встроенный терминал VIRUS, работа с файлами, диагностика Android и мастерская программирования."
        ))
        content.addView(space(8))
        content.addView(Button(this).apply {
            text = "Проверить устройство"
            setOnClickListener {
                val result = toolRegistry.execute("android.device_info", emptyMap())
                val diagnostics = listOf("android.battery", "android.memory", "android.storage", "android.cpu", "android.thermal", "android.sensors", "android.network")
                    .map { id -> toolRegistry.execute(id, emptyMap()).message }
                val fullReport = (listOf(result.message) + diagnostics).joinToString("\n\n")
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(if (result.success) "Диагностика Android" else "Ошибка диагностики")
                     .setMessage(fullReport)
                    .setPositiveButton("Закрыть", null)
                    .show()
            }
        })

        content.addView(space(14))
        val toolsPanel = panel(
            "Центр инструментов",
            "Обычные действия выполняются без лишних вопросов. Встроенный терминал работает в песочнице VIRUS и не требует Termux. Перед удалением или заменой данных потребуется отдельное подтверждение."
        )
        toolsPanel.addView(Button(this).apply {
            text = "Полная диагностика систем"
            setOnClickListener {
                isEnabled = false
                text = "Проверка систем…"
                aiExecutor.execute {
                    val diagnosticResult = try {
                        Result.success(SystemSelfDiagnostics.run(this@MainActivity, toolRegistry))
                    } catch (error: Exception) {
                        Result.failure<SelfDiagnosticArchive>(error)
                    }
                    runOnUiThread {
                        isEnabled = true
                        text = "Полная диагностика систем"
                        val archive = diagnosticResult.getOrNull()
                        if (archive == null) {
                            val error = diagnosticResult.exceptionOrNull()
                            val details = error?.let {
                                (it.message ?: it.javaClass.simpleName) +
                                    (it.cause?.let { cause -> "\nПричина: " + (cause.message ?: cause.javaClass.simpleName) } ?: "")
                            } ?: "Неизвестная ошибка."
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Ошибка самодиагностики")
                                .setMessage("Не удалось сформировать диагностический отчёт.\n\nПричина: $details")
                                .setPositiveButton("Закрыть", null)
                                .show()
                        } else {
                            pendingDiagnosticArchive = archive.bytes
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Самодиагностика завершена")
                                .setMessage(archive.summary + "\n\nНажми «Сохранить ZIP», выбери папку, затем Android предложит поделиться архивом.")
                                .setPositiveButton("Сохранить ZIP") { _, _ ->
                                    val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                        addCategory(Intent.CATEGORY_OPENABLE)
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_TITLE, "VIRUS-diagnostics.zip")
                                    }
                                    startActivityForResult(intent, REQUEST_SAVE_DIAGNOSTICS)
                                }
                                .setNegativeButton("Позже", null)
                                .show()
                        }
                    }
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Создать текстовый файл"
            setOnClickListener {
                val fields = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), 0)
                }
                val fileName = EditText(this@MainActivity).apply {
                    hint = "Имя файла, например заметка.txt"
                    setSingleLine(true)
                    setText("virus-note.txt")
                }
                val fileContent = EditText(this@MainActivity).apply {
                    hint = "Текст для сохранения"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 5
                    maxLines = 12
                }
                fields.addView(fileName)
                fields.addView(fileContent)
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Новый текстовый документ")
                    .setMessage("Укажи имя и содержимое. Затем Android предложит выбрать место сохранения.")
                    .setView(fields)
                    .setPositiveButton("Выбрать место") { _, _ ->
                        val name = fileName.text?.toString()?.trim().orEmpty()
                        val body = fileContent.text?.toString().orEmpty()
                        if (name.isBlank() || body.isBlank()) {
                            showMessage("Имя файла и содержимое не должны быть пустыми.")
                        } else if (body.length > 100_000) {
                            showMessage("Максимальный размер текста — 100 000 символов.")
                        } else {
                            pendingTextToSave = body
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TITLE, name)
                            }
                            startActivityForResult(intent, REQUEST_CREATE_FILE)
                        }
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Выбрать файл для удаления"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_DELETE_FILE)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Выбрать файл и прочитать"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, REQUEST_READ_FILE)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Сведения об установленном приложении"
            setOnClickListener {
                showFileOperationFields("Информация о приложении", listOf("Название или package name")) { values ->
                    val result = toolRegistry.execute("android.app_info", mapOf("app" to values[0]))
                    showMessage(result.message)
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть разрешения приложения"
            setOnClickListener {
                showFileOperationFields("Настройки приложения", listOf("Название или package name")) { values ->
                    val result = toolRegistry.execute("android.app_details", mapOf("app" to values[0]))
                    showMessage(result.message)
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Удалить приложение"
            setOnClickListener {
                showFileOperationFields("Удаление приложения", listOf("Название или package name")) { values ->
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Передать запрос Android?")
                        .setMessage("VIRUS откроет системное окно удаления выбранного приложения. Само удаление произойдёт только после подтверждения в Android.")
                        .setPositiveButton("Продолжить") { _, _ ->
                            val result = toolRegistry.execute("android.app_uninstall", mapOf("app" to values[0]))
                            showMessage(result.message)
                        }
                        .setNegativeButton("Отмена", null).show()
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Проверить уведомления VIRUS"
            setOnClickListener {
                val result = toolRegistry.execute("android.notifications", mapOf("action" to "get"))
                showMessage(result.message)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть настройки уведомлений"
            setOnClickListener {
                val result = toolRegistry.execute("android.notifications", mapOf("action" to "open"))
                showMessage(result.message)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Проверить режим «Не беспокоить»"
            setOnClickListener {
                val result = toolRegistry.execute("android.dnd", emptyMap())
                showMessage(result.message)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Изменить режим «Не беспокоить»"
            setOnClickListener {
                showFileOperationFields("Режим «Не беспокоить»", listOf("off / priority / alarms / none")) { values ->
                    val result = toolRegistry.execute("android.dnd", mapOf("mode" to values[0]))
                    showMessage(result.message)
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Установить APK-файл"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/vnd.android.package-archive"
                }
                startActivityForResult(intent, REQUEST_INSTALL_APK)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Выбрать рабочую папку файлового менеджера"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(intent, REQUEST_SELECT_FILE_TREE)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Добавить папку как проект Code Workshop"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                startActivityForResult(intent, REQUEST_SELECT_PROJECT_TREE)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Мои проекты Code Workshop"
            setOnClickListener { showProjectWorkspaces() }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Показать содержимое рабочей папки"
            setOnClickListener {
                showFileOperationFields("Содержимое папки", listOf("Относительный путь (пусто — корень)")) { values ->
                    val result = toolRegistry.execute("android.file_list", mapOf("path" to values[0]))
                    showMessage(result.message)
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Создать папку"
            setOnClickListener {
                showFileOperationFields("Создать папку", listOf("Имя новой папки", "Родительский путь (пусто — корень)")) { values ->
                    runConfirmedFileOperation("android.folder_create", mapOf("name" to values[0], "parent" to values[1]), "Создать папку?")
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Переименовать файл или папку"
            setOnClickListener {
                showFileOperationFields("Переименовать", listOf("Текущий относительный путь", "Новое имя")) { values ->
                    runConfirmedFileOperation("android.file_rename", mapOf("path" to values[0], "name" to values[1]), "Переименовать выбранный объект?")
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Копировать файл или папку"
            setOnClickListener {
                showFileOperationFields("Копировать", listOf("Исходный относительный путь", "Папка назначения", "Новое имя копии (необязательно)")) { values ->
                    val args = mapOf("source" to values[0], "destination" to values[1], "name" to values[2])
                    runConfirmedFileOperation("android.file_copy", args, "Создать копию выбранного объекта?")
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Переместить файл или папку"
            setOnClickListener {
                showFileOperationFields("Переместить", listOf("Исходный относительный путь", "Папка назначения")) { values ->
                    runConfirmedFileOperation("android.file_move", mapOf("source" to values[0], "destination" to values[1]), "Переместить выбранный объект?")
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Поиск файла или папки"
            setOnClickListener {
                showFileOperationFields("Поиск по имени", listOf("Часть имени")) { values ->
                    val result = toolRegistry.execute("android.file_search", mapOf("query" to values[0]))
                    showMessage(result.message)
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Пакетное удаление"
            setOnClickListener {
                val input = EditText(this@MainActivity).apply {
                    hint = "Один относительный путь на строку"
                    minLines = 4
                    maxLines = 8
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                AlertDialog.Builder(this@MainActivity).setTitle("Пакетное удаление")
                    .setMessage("Укажи от 1 до 50 точных относительных путей внутри выбранной рабочей папки.")
                    .setView(input)
                    .setPositiveButton("Далее") { _, _ ->
                        val args = mapOf("paths" to input.text.toString())
                        runConfirmedFileOperation("android.file_batch_delete", args, "Удалить все перечисленные объекты? Это действие может быть необратимым.")
                    }.setNegativeButton("Отмена", null).show()
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Проверить Wi-Fi"
            setOnClickListener {
                val result = toolRegistry.execute("network.wifi", mapOf("action" to "get"))
                showMessage(result.message)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть настройки Wi-Fi"
            setOnClickListener {
                val result = toolRegistry.execute("android.settings", mapOf("section" to "wifi"))
                showMessage(result.message)
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть интернет-адрес"
            setOnClickListener {
                val urlInput = EditText(this@MainActivity).apply {
                    hint = "https://example.com"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    setSingleLine(true)
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Какой адрес открыть?")
                    .setView(urlInput)
                    .setPositiveButton("Далее") { _, _ ->
                        val raw = urlInput.text?.toString()?.trim().orEmpty()
                        val uri = try { android.net.Uri.parse(raw) } catch (_: Exception) { null }
                        if (uri == null || uri.scheme !in listOf("https", "http") || uri.host.isNullOrBlank()) {
                            showMessage("Укажи корректный HTTP или HTTPS адрес.")
                        } else {
                            try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            catch (_: Exception) { showMessage("Не найдено приложение для открытия адреса.") }
                        }
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть встроенный терминал"
            setOnClickListener { startActivity(Intent(this@MainActivity, TerminalActivity::class.java)) }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Прочитать структуру экрана"
            setOnClickListener {
                runConfirmedTool(
                    "android.screen_tree",
                    emptyMap(),
                    "VIRUS прочитает доступные подписи и элементы текущего экрана. На экране могут быть личные данные."
                )
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Сделать снимок экрана"
            setOnClickListener {
                runConfirmedTool(
                    "android.screen_screenshot",
                    emptyMap(),
                    "VIRUS сделает снимок текущего экрана и сохранит его в приватный кэш приложения. Снимок может содержать личные данные; визуальный анализ ИИ пока не выполняется."
                )
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Проанализировать последний снимок"
            setOnClickListener {
                runConfirmedTool(
                    "android.screen_analyze",
                    emptyMap(),
                    "Последний снимок экрана будет передан выбранному ИИ-провайдеру для визуального анализа. На изображении могут быть личные данные. Автоматического переключения на другого провайдера не будет."
                )
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Нажать элемент по тексту"
            setOnClickListener {
                showFileOperationFields("Нажатие на экране", listOf("Точный видимый текст элемента")) { values ->
                    val text = values.firstOrNull().orEmpty()
                    if (text.isNotBlank()) runConfirmedTool(
                        "android.screen_tap",
                        mapOf("text" to text),
                        "VIRUS попробует нажать элемент «$text» на текущем экране."
                    )
                }
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Выполнить свайп"
            setOnClickListener {
                showFileOperationFields(
                    "Параметры свайпа",
                    listOf("x1 (пиксели)", "y1 (пиксели)", "x2 (пиксели)", "y2 (пиксели)", "Длительность, мс (100–1500)")
                ) { values ->
                    val keys = listOf("x1", "y1", "x2", "y2", "duration_ms")
                    val args = keys.zip(values).toMap()
                    runConfirmedTool(
                        "android.screen_swipe",
                        args,
                        "VIRUS выполнит свайп от (${values.getOrNull(0)}, ${values.getOrNull(1)}) к (${values.getOrNull(2)}, ${values.getOrNull(3)})."
                    )
                }
            }
        })
        toolsPanel.addView(label(
            "Терминал использует ограниченный набор безопасных системных команд. Удаление, перезапись и произвольные shell-скрипты пока отключены. ADB/Shizuku и полноценная мастерская кода будут отдельными этапами.",
            12, secondaryText, false
        ))
        content.addView(toolsPanel)
        content.addView(space(14))
        content.addView(panel(
            "Безопасность данных",
            "VIRUS не должен удалять файлы, приложения или другие данные без явного подтверждения пользователя."
        ))
        content.addView(space(24))
        content.addView(label(
            "Это экспериментальная платформа. Функции подключаются и проверяются поэтапно.",
            13, secondaryText, false
        ))

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content)
        }
        setContentView(scroll)
        val notificationTaskId = intent?.getStringExtra(AutonomousTaskWorker.KEY_TASK_ID)
        if (!notificationTaskId.isNullOrBlank()) showAutonomousTaskDetails(notificationTaskId)
        else showPendingVoiceApprovalIfAny()
        refreshProviderStatus()
    }

    private fun requestWakeWordStart() {
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing += Manifest.permission.RECORD_AUDIO
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing += Manifest.permission.POST_NOTIFICATIONS
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQUEST_WAKE_WORD_PERMISSIONS)
        } else {
            startWakeWordService()
        }
    }

    private fun startWakeWordService() {
        val serviceIntent = Intent(this, com.rimermike.virus.core.VoskWakeWordService::class.java)
            .setAction(com.rimermike.virus.core.VoskWakeWordService.ACTION_START)
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            showMessage("VIRUS запускает локальный Vosk. При первом включении потребуется загрузить русскую модель около 45 МБ.")
        } catch (error: Exception) {
            showMessage("Не удалось запустить голосовую активацию: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun startVoiceInput(target: EditText) {
        voiceInputTarget = target
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
            return
        }
        launchVoiceRecognizer()
    }

    private fun launchVoiceRecognizer() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)) {
            showMessage("На устройстве не обнаружен микрофон.")
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Говори. После распознавания проверь текст перед отправкой.")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            startActivityForResult(intent, REQUEST_VOICE_INPUT)
        } catch (_: Exception) {
            showMessage("Системный сервис распознавания речи недоступен.")
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_WAKE_WORD_PERMISSIONS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                startWakeWordService()
            } else {
                showMessage("Для фоновой голосовой активации нужны разрешения на микрофон и уведомления.")
            }
            return
        }
        if (requestCode == REQUEST_TASK_NOTIFICATIONS) {
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                showMessage("Без разрешения на уведомления запросы подтверждения фоновых задач будут доступны только внутри VIRUS.")
            }
            return
        }
        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) launchVoiceRecognizer()
            else showMessage("Доступ к микрофону не предоставлен.")
        }
    }

    @Deprecated("Uses the platform document picker result for broad API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VOICE_INPUT) {
            val recognized = if (resultCode == RESULT_OK) {
                data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty()
            } else ""
            if (recognized.isNotBlank()) voiceInputTarget?.setText(recognized)
            else if (resultCode == RESULT_OK) showMessage("Речь не распознана.")
            voiceInputTarget = null
            return
        }
        if (requestCode == REQUEST_SAVE_DIAGNOSTICS) {
            val archive = pendingDiagnosticArchive
            pendingDiagnosticArchive = null
            if (resultCode != RESULT_OK || archive == null) return
            val uri = data?.data ?: return
            aiExecutor.execute {
                val error = try {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(archive) }
                        ?: error("Android не предоставил поток для сохранения архива.")
                    null
                } catch (e: Exception) {
                    e.message ?: e.javaClass.simpleName
                }
                runOnUiThread {
                    if (error != null) {
                        showMessage("Не удалось сохранить ZIP: $error")
                    } else {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newUri(contentResolver, "VIRUS diagnostics", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        try {
                            startActivity(Intent.createChooser(share, "Отправить диагностический архив"))
                        } catch (_: Exception) {
                            showMessage("Архив сохранён. Открой его в файловом менеджере и отправь в ChatGPT.")
                        }
                    }
                }
            }
            return
        }
        if (requestCode == REQUEST_INSTALL_APK && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val result = toolRegistry.execute("android.app_install", mapOf("uri" to uri.toString()))
            showMessage(result.message)
            return
        }
        if (requestCode == REQUEST_SELECT_FILE_TREE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            AndroidFileManagerToolPack.rememberTree(this, uri, data?.flags ?: 0)
            showMessage("Рабочая папка выбрана: " + uri.lastPathSegment.orEmpty())
            return
        }
        if (requestCode == REQUEST_SELECT_PROJECT_TREE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            promptCreateProjectWorkspace(uri, data?.flags ?: 0)
            return
        }
        if (requestCode == REQUEST_DELETE_FILE) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            val displayName = contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else null
            } ?: uri.lastPathSegment ?: "документ без имени"
            AlertDialog.Builder(this)
                .setTitle("Подтвердить удаление")
                .setMessage("Будет отправлен запрос на удаление именно этого документа:\n\n$displayName\n\nДействие необратимо, если источник не поддерживает восстановление. Продолжить?")
                .setPositiveButton("Удалить этот документ") { _, _ ->
                    val arguments = mapOf("uri" to uri.toString())
                    val approval = toolRegistry.approve("android.file_delete", arguments)
                    if (approval == null) {
                        showMessage("Не удалось получить подтверждение удаления.")
                    } else {
                        aiExecutor.execute {
                            val result = toolRegistry.execute("android.file_delete", arguments, approval)
                            runOnUiThread { showMessage(result.message) }
                        }
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        if (requestCode == REQUEST_CREATE_FILE) {
            val body = pendingTextToSave
            pendingTextToSave = null
            if (resultCode != RESULT_OK || body == null) return
            val uri = data?.data ?: return
            AlertDialog.Builder(this)
                .setTitle("Подтвердить сохранение")
                .setMessage("VIRUS запишет подготовленный текст в выбранный документ. Если провайдер Android укажет на существующий файл, его содержимое может быть заменено. Продолжить?")
                .setPositiveButton("Подтвердить сохранение") { _, _ ->
                    val arguments = mapOf("uri" to uri.toString(), "content" to body)
                    val approval = toolRegistry.approve("android.file_write", arguments)
                    if (approval == null) {
                        showMessage("Не удалось получить подтверждение для операции сохранения.")
                    } else {
                        aiExecutor.execute {
                            val result = toolRegistry.execute("android.file_write", arguments, approval)
                            runOnUiThread {
                                showMessage(result.message)
                            }
                        }
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        if (requestCode == REQUEST_READ_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            AlertDialog.Builder(this)
                .setTitle("Подтвердить чтение выбранного файла")
                .setMessage("VIRUS прочитает содержимое выбранного файла. Продолжить?")
                .setPositiveButton("Прочитать") { _, _ ->
                    AndroidSelectedFileTool.rememberSelection(this, uri, data?.flags ?: 0)
                    aiExecutor.execute {
                        val result = toolRegistry.execute("android.file_read", emptyMap())
                        runOnUiThread {
                            AlertDialog.Builder(this)
                                .setTitle(if (result.success) "Результат чтения файла" else "Ошибка чтения")
                                .setMessage(result.message)
                                .setPositiveButton("Закрыть", null)
                                .show()
                        }
                    }
                }
                .setNegativeButton("Отмена", null)
                .show()
        }
    }

    override fun onDestroy() {
        speechOutput?.stop()
        speechOutput?.shutdown()
        speechOutput = null
        aiExecutor.shutdown()
        super.onDestroy()
    }


    private fun showFileOperationFields(
        title: String,
        hints: List<String>,
        onSubmit: (List<String>) -> Unit
    ) {
        require(hints.isNotEmpty()) { "Нужно указать хотя бы одно поле." }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val inputs = hints.map { hint ->
            EditText(this).apply {
                this.hint = hint
                setSingleLine(hint.length < 48)
                inputType = InputType.TYPE_CLASS_TEXT or
                    (if (hint.contains("мс") || hint.startsWith("x") || hint.startsWith("y")) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            }.also(fields::addView)
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(fields)
            .setPositiveButton("Продолжить") { _, _ ->
                onSubmit(inputs.map { it.text?.toString()?.trim().orEmpty() })
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun runConfirmedFileOperation(
        toolId: String,
        arguments: Map<String, String>,
        description: String
    ) = runConfirmedTool(toolId, arguments, description)

    private fun runConfirmedTool(
        toolId: String,
        arguments: Map<String, String>,
        description: String
    ) {
        val pinnedArguments = toolRegistry.bindApprovalArguments(toolId, arguments)
        if (pinnedArguments == null) {
            showMessage("Инструмент недоступен: $toolId")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Подтвердить действие")
            .setMessage(description + "\n\n" + pinnedArguments.filterKeys { !it.startsWith("__virus_") }
                .entries.joinToString("\n") { "${it.key}: ${it.value}" })
            .setPositiveButton("Подтвердить") { _, _ ->
                val approval = if (toolRegistry.requiresApproval(toolId, pinnedArguments)) {
                    toolRegistry.approve(toolId, pinnedArguments)
                } else null
                if (toolRegistry.requiresApproval(toolId, pinnedArguments) && approval == null) {
                    showMessage("Не удалось подготовить одноразовое подтверждение.")
                    return@setPositiveButton
                }
                aiExecutor.execute {
                    val result = toolRegistry.execute(toolId, pinnedArguments, approval)
                    runOnUiThread { showMessage(result.message) }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showSkillCreateDialog() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(hint: String, multiline: Boolean = false) = EditText(this).apply {
            this.hint = hint
            if (multiline) {
                minLines = 3
                maxLines = 7
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else setSingleLine(true)
            fields.addView(this)
        }
        val id = field("ID: латиница, цифры, _ или -").apply {
            setText("skill-" + UUID.randomUUID().toString().take(8))
        }
        val name = field("Название навыка")
        val description = field("Краткое описание")
        val triggers = field("Ключевые фразы через запятую (необязательно)")
        val instructions = field("Инструкции для VIRUS", true)
        AlertDialog.Builder(this)
            .setTitle("Создать навык VIRUS")
            .setMessage("Навык хранит текстовые инструкции. Он не запускает код и не расширяет права инструментов.")
            .setView(fields)
            .setPositiveButton("Сохранить") { _, _ ->
                try {
                    val registered = toolRegistry.descriptors().map { it.id }.toSet()
                    skillStore.save(
                        AssistantSkill(
                            id = id.text.toString().trim(),
                            name = name.text.toString(),
                            description = description.text.toString(),
                            triggers = triggers.text.toString().split(",").map { it.trim() }.filter { it.isNotBlank() },
                            instructions = instructions.text.toString()
                        ),
                        registered
                    )
                    showMessage("Навык сохранён.")
                } catch (error: Exception) {
                    showMessage("Не удалось сохранить навык: ${error.message ?: error.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showMcpConnectDialog() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val manager = (application as VirusApplication).mcpManager
        val endpoint = EditText(this).apply {
            hint = "HTTPS URL MCP endpoint"
            setSingleLine(true)
            setText(manager.savedEndpoint().orEmpty())
        }
        val token = EditText(this).apply {
            hint = "Bearer token (необязательно)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        fields.addView(endpoint)
        fields.addView(token)
        AlertDialog.Builder(this)
            .setTitle("Подключить MCP-сервер")
            .setMessage("VIRUS проверит HTTPS endpoint, подключится и зарегистрирует найденные инструменты. Вызовы удалённых инструментов требуют подтверждения.")
            .setView(fields)
            .setPositiveButton("Подключить") { _, _ ->
                val address = endpoint.text.toString().trim()
                val secret = token.text.toString().trim().ifBlank { null }
                aiExecutor.execute {
                    val result = runCatching { manager.connect(address, secret) }
                    runOnUiThread {
                        result.onSuccess { descriptors ->
                            showMessage("MCP подключён. Зарегистрировано инструментов: ${descriptors.size}.")
                        }.onFailure { error ->
                            showMessage("Не удалось подключить MCP: ${error.message ?: error.javaClass.simpleName}")
                        }
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showMcpToolsDialog() {
        val descriptors = toolRegistry.descriptors().filter { it.id.startsWith("mcp.") }
        if (descriptors.isEmpty()) {
            showMessage("Нет подключённых MCP-инструментов.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Инструменты MCP")
            .setItems(descriptors.map { "${it.id}\n${it.description}" }.toTypedArray(), null)
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun showProviderSettings() {
        val providers = arrayOf("OpenRouter", "Groq", "Custom OpenAI-compatible")
        AlertDialog.Builder(this)
            .setTitle("Выбери ИИ-провайдера")
            .setItems(providers) { _, which ->
                val provider = providers[which]
                if (provider == "Custom OpenAI-compatible") showCustomProviderSettings()
                else showApiKeyEntry(provider)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showApiKeyEntry(provider: String) {
        val input = EditText(this).apply {
            hint = "Вставь API-ключ"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("API-ключ: $provider")
            .setMessage("Ключ будет зашифрован и сохранён только в хранилище приложения на этом устройстве.")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val key = input.text?.toString()?.trim().orEmpty()
                if (key.isBlank()) {
                    showMessage("Пустой ключ не сохранён.")
                } else {
                    try {
                        credentials.save(provider, key)
                        credentials.setSelectedProvider(provider)
                        refreshProviderStatus()
                        showMessage("Ключ сохранён на устройстве.")
                    } catch (error: Exception) {
                        showMessage("Не удалось сохранить ключ: ${error.message ?: "ошибка хранилища"}")
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showCustomProviderSettings() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val endpoint = EditText(this).apply {
            hint = "Полный HTTPS URL: https://example.com/v1/chat/completions"
            setSingleLine(true)
            setText(credentials.getCustomProviderEndpoint().orEmpty())
        }
        val model = EditText(this).apply {
            hint = "ID модели, например model-name"
            setSingleLine(true)
            setText(credentials.getCustomProviderModel().orEmpty())
        }
        val key = EditText(this).apply {
            hint = "API-ключ"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        fields.addView(endpoint)
        fields.addView(model)
        fields.addView(key)
        AlertDialog.Builder(this)
            .setTitle("Свой OpenAI-совместимый API")
            .setMessage("Укажи полный HTTPS адрес chat/completions, модель и API-ключ. Ключ будет зашифрован на устройстве.")
            .setView(fields)
            .setPositiveButton("Сохранить") { _, _ ->
                val endpointValue = endpoint.text?.toString()?.trim().orEmpty()
                val modelValue = model.text?.toString()?.trim().orEmpty()
                val keyValue = key.text?.toString()?.trim().orEmpty()
                try {
                    require(endpointValue.startsWith("https://", ignoreCase = true)) { "Нужен HTTPS адрес." }
                    require(modelValue.isNotBlank()) { "Укажи ID модели." }
                    require(keyValue.isNotBlank() || credentials.hasKey("Custom")) { "Укажи API-ключ." }
                    credentials.saveCustomProviderConfig(endpointValue, modelValue)
                    if (keyValue.isNotBlank()) credentials.save("Custom", keyValue)
                    credentials.setSelectedProvider("Custom")
                    refreshProviderStatus()
                    showMessage("Пользовательский API сохранён.")
                } catch (error: Exception) {
                    showMessage("Не удалось сохранить настройки: " + (error.message ?: "ошибка"))
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun refreshProviderStatus() {
        val provider = credentials.getSelectedProvider()
        providerStatus.text = if (provider != null && credentials.hasKey(provider)) {
            "Выбран: $provider • API-ключ сохранён"
        } else {
            "Провайдер не настроен"
        }
    }

    /** Formats pinned resource identity separately from the tool's ordinary arguments. */
    private fun formatApprovalArguments(arguments: Map<String, String>): String = buildString {
        val resourceName = arguments["__virus_resource_name"]
        val resourceSize = arguments["__virus_resource_size"]?.toLongOrNull()
        val resourceHash = arguments["__virus_resource_sha256"]
        if (resourceName != null || resourceHash != null) {
            append("Зафиксированный объект: ").append(resourceName ?: "ресурс").append("\n")
            append(
                when {
                    arguments.containsKey("__virus_workspace_tree") ->
                        "Источник: рабочая папка «${arguments["__virus_resource_source"] ?: "Android"}»\n"
                    !arguments["__virus_resource_source"].isNullOrBlank() ->
                        "Источник: ${arguments["__virus_resource_source"]}\n"
                    arguments.containsKey("__virus_package_name") ->
                        "Источник: установленное приложение Android\n"
                    arguments.containsKey("__virus_resource_uri") ->
                        "Источник: выбранный документ Android\n"
                    else -> "Источник: снимок экрана VIRUS\n"
                }
            )
            resourceSize?.let { append("Размер: ").append(it).append(" байт\n") }
            resourceHash?.let { append("SHA-256: ").append(it).append("\n") }
        }
        val visible = arguments.filterKeys { !it.startsWith("__virus_") }
        append("Параметры операции:")
        if (visible.isEmpty()) append("\n(нет)") else visible.forEach { (key, value) ->
            append("\n").append(key).append(" = ").append(value.take(500))
        }
    }

    private fun showChatToolApproval(
        proposal: PendingToolApproval,
        output: TextView,
        fromVoice: Boolean = false
    ) {
        val descriptor = toolRegistry.descriptors().firstOrNull { it.id == proposal.toolId }
        if (descriptor == null || !toolRegistry.requiresApproval(proposal.toolId, proposal.arguments)) {
            if (fromVoice) (application as VirusApplication).clearPendingVoiceApproval()
            output.append("\n\nVIRUS: Инструмент больше недоступен или параметры изменились. Ничего не выполнено; устаревший запрос подтверждения удалён.")
            return
        }
        val summary = buildString {
            append("Инструмент: ").append(proposal.toolId)
            append("\n").append(proposal.description)
            append("\n\n").append(formatApprovalArguments(proposal.arguments))
            append("\n\nVIRUS пока не выполнял это действие. Подтверждение относится только к указанным параметрам и одному вызову.")
        }
        AlertDialog.Builder(this)
            .setTitle("Подтверждение действия VIRUS")
            .setMessage(summary)
            .setPositiveButton("Выполнить") { _, _ ->
                if (fromVoice) (application as VirusApplication).clearPendingVoiceApproval()
                aiExecutor.execute {
                    val result = try {
                        val current = toolRegistry.descriptors().firstOrNull { it.id == proposal.toolId }
                            ?: throw IllegalStateException("Инструмент отключён до подтверждения.")
                        require(
                            current.description == descriptor.description &&
                                current.risk == descriptor.risk &&
                                current.inputSchema?.toString() == descriptor.inputSchema?.toString()
                        ) { "Описание или схема инструмента изменились после показа подтверждения. Запроси действие заново." }
                        val approval = toolRegistry.approve(proposal.toolId, proposal.arguments)
                            ?: throw IllegalStateException("Не удалось создать одноразовое подтверждение.")
                        toolRegistry.execute(proposal.toolId, proposal.arguments, approval)
                    } catch (error: Exception) {
                        com.rimermike.virus.core.ToolExecutionResult(false, error.message ?: error.javaClass.simpleName)
                    }
                    assistant.recordApprovedToolResult(proposal.toolId, result.message, result.success)
                    runOnUiThread {
                        output.append(
                            "\n\nVIRUS: " +
                                (if (result.success) "Действие выполнено: " else "Действие не выполнено: ") +
                                result.message
                        )
                    }
                }
            }
            .setNegativeButton("Отклонить") { _, _ ->
                if (fromVoice) (application as VirusApplication).clearPendingVoiceApproval()
                assistant.recordApprovedToolResult(proposal.toolId, "Пользователь отклонил действие.", false)
                output.append("\n\nVIRUS: Действие отклонено. Ничего не выполнено.")
            }
            .setNeutralButton("Позже", null)
            .create()
            .also { dialog ->
                if (fromVoice) {
                    voiceApprovalDialogVisible = true
                    dialog.setOnDismissListener { voiceApprovalDialogVisible = false }
                }
            }
            .show()
    }

    private fun showPendingVoiceApprovalIfAny() {
        if (voiceApprovalDialogVisible) return
        val output = chatOutput ?: return
        val proposal = (application as VirusApplication).pendingVoiceApproval() ?: return
        output.append("\n\nVIRUS: Получена голосовая команда. Проверь действие и его параметры.")
        showChatToolApproval(proposal, output, fromVoice = true)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) setIntent(intent)
        val notificationTaskId = intent?.getStringExtra(AutonomousTaskWorker.KEY_TASK_ID)
        if (!notificationTaskId.isNullOrBlank()) showAutonomousTaskDetails(notificationTaskId)
        else showPendingVoiceApprovalIfAny()
    }

    private fun showAutonomousTaskDetails(taskId: String) {
        val app = application as VirusApplication
        val task = app.taskStore.get(taskId)
        if (task == null) {
            showMessage("Задача больше не найдена.")
            return
        }
        val step = task.steps.getOrNull(task.currentStep)
        if (task.status == com.rimermike.virus.core.AutonomousTaskStatus.APPROVAL_EXECUTING) {
            AlertDialog.Builder(this)
                .setTitle("Результат действия неизвестен")
                .setMessage("VIRUS уже зафиксировал начало подтверждённой операции, но не сохранил её результат. После перезапуска действие не будет выполнено повторно. Проверь состояние системы вручную; не запускай эту операцию снова, пока не установишь, завершилась ли она.")
                .setPositiveButton("Понятно", null)
                .show()
            return
        }
        if (task.status != com.rimermike.virus.core.AutonomousTaskStatus.WAITING_FOR_APPROVAL || step == null) {
            val details = buildString {
                append(task.goal).append("\n\nСтатус: ").append(task.status.name)
                append("\nШаг ").append((task.currentStep + 1).coerceAtMost(task.steps.size)).append("/").append(task.steps.size)
                task.finalReport?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
                task.steps.forEachIndexed { index, item ->
                    append("\n\n").append(index + 1).append(". ").append(item.instruction)
                    item.lastResult?.takeIf { it.isNotBlank() }?.let { append("\n").append(it.take(500)) }
                }
            }
            AlertDialog.Builder(this).setTitle("Задача VIRUS").setMessage(details)
                .setPositiveButton("Закрыть", null).show()
            return
        }

        val proposal = try { JSONObject(step.lastResult.orEmpty()) } catch (_: Exception) { null }
        if (proposal == null || !proposal.optBoolean("__virus_pending_tool_approval", false)) {
            AlertDialog.Builder(this)
                .setTitle("Нужно проверить шаг")
                .setMessage("VIRUS остановил задачу, но не сохранил точное описание операции. Автоматически продолжать её небезопасно.")
                .setNeutralButton("Отклонить и остановить") { _, _ ->
                    aiExecutor.execute {
                        app.taskEngine.resolveApproval(task.id, approved = false)
                        AutonomousTaskWorker.cancelApprovalNotification(this@MainActivity, task.id)
                        runOnUiThread { showMessage("Задача остановлена.") }
                    }
                }
                .setNegativeButton("Закрыть", null).show()
            return
        }

        val toolId = proposal.optString("toolId")
        val description = proposal.optString("description")
        val argumentJson = proposal.optJSONObject("arguments") ?: JSONObject()
        val arguments = linkedMapOf<String, String>()
        val keys = argumentJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = argumentJson.opt(key)
            if (value != null && value != JSONObject.NULL) arguments[key] = value.toString()
        }
        val descriptor = app.toolRegistry.descriptors().firstOrNull { it.id == toolId }
        if (descriptor == null || !app.toolRegistry.requiresApproval(toolId, arguments)) {
            aiExecutor.execute {
                app.taskEngine.cancel(task.id)
                AutonomousTaskWorker.cancelApprovalNotification(this@MainActivity, task.id)
                runOnUiThread {
                    showMessage("Инструмент недоступен или параметры больше не требуют подтверждения. Задача безопасно остановлена; действие не выполнялось.")
                }
            }
            return
        }
        val summary = buildString {
            append("Цель: ").append(task.goal)
            append("\n\nШаг: ").append(step.instruction)
            append("\n\nИнструмент: ").append(toolId)
            append("\n").append(description)
            append("\n\n").append(formatApprovalArguments(arguments))
            append("\n\nОперация не будет выполнена, пока ты явно не нажмёшь «Выполнить». Подтверждение относится только к этим параметрам и одному вызову.")
        }
        AlertDialog.Builder(this)
            .setTitle("Подтверждение действия VIRUS")
            .setMessage(summary)
            .setPositiveButton("Выполнить") { _, _ ->
                aiExecutor.execute {
                    val approval = try {
                        val current = app.toolRegistry.descriptors().firstOrNull { it.id == toolId }
                            ?: throw IllegalStateException("Инструмент отключён до подтверждения.")
                        require(
                            current.description == descriptor.description &&
                                current.risk == descriptor.risk &&
                                current.inputSchema?.toString() == descriptor.inputSchema?.toString()
                        ) { "Описание или схема инструмента изменились после показа подтверждения. Запроси действие заново." }
                        app.toolRegistry.approve(toolId, arguments)
                            ?: throw IllegalStateException("Не удалось создать одноразовое подтверждение.")
                    } catch (error: Exception) {
                        runOnUiThread { showMessage("Не удалось подготовить подтверждение. Действие не запускалось. Причина: ${error.message ?: error.javaClass.simpleName}") }
                        return@execute
                    }
                    val approvalClaimed = try {
                        app.taskEngine.beginApproval(task.id)
                    } catch (error: Exception) {
                        runOnUiThread { showMessage("Не удалось сохранить одноразовое подтверждение. Действие не запускалось. Причина: ${error.message ?: error.javaClass.simpleName}") }
                        return@execute
                    }
                    if (!approvalClaimed) {
                        runOnUiThread { showMessage("Это подтверждение уже обработано или открыто в другом окне. Действие не запускалось повторно.") }
                        return@execute
                    }
                    val result = app.toolRegistry.execute(toolId, arguments, approval)
                    val updated = try {
                        app.taskEngine.resolveApproval(
                            task.id,
                            approved = true,
                            executionResult = com.rimermike.virus.core.StepExecutionResult(
                                result.success,
                                result.message,
                                outcomeUnknown = result.outcomeUnknown
                            )
                        ).also {
                            AutonomousTaskWorker.cancelApprovalNotification(this@MainActivity, task.id)
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            showMessage(
                                if (result.success) "Действие выполнено, но не удалось сохранить контрольную точку задачи. Не повторяй операцию вслепую; проверь её результат. Причина: ${error.message ?: error.javaClass.simpleName}"
                                else "Действие не выполнено, но состояние задачи не удалось обновить: ${error.message ?: error.javaClass.simpleName}"
                            )
                        }
                        return@execute
                    }
                    if (result.success && updated.status == com.rimermike.virus.core.AutonomousTaskStatus.QUEUED) {
                        try {
                            AutonomousTaskWorker.enqueue(this@MainActivity, task.id)
                        } catch (error: Exception) {
                            runOnUiThread { showMessage("Действие выполнено, следующая контрольная точка сохранена, но WorkManager не принял задачу. Она остаётся в очереди; повторять уже выполненную операцию не нужно. Причина: ${error.message ?: error.javaClass.simpleName}") }
                            return@execute
                        }
                    }
                    runOnUiThread {
                        showMessage(
                            if (!result.success) "Действие не выполнено. Задача остановлена: " + result.message
                            else if (updated.status == com.rimermike.virus.core.AutonomousTaskStatus.COMPLETED) "Подтверждённое действие выполнено. Задача завершена."
                            else "Подтверждённое действие выполнено. Остальные шаги поставлены в очередь WorkManager."
                        )
                    }
                }
            }
            .setNeutralButton("Отклонить") { _, _ ->
                aiExecutor.execute {
                    val updated = app.taskEngine.resolveApproval(task.id, approved = false)
                    if (updated.status == com.rimermike.virus.core.AutonomousTaskStatus.CANCELLED) {
                        AutonomousTaskWorker.cancelApprovalNotification(this@MainActivity, task.id)
                    }
                    runOnUiThread {
                        showMessage(
                            if (updated.status == com.rimermike.virus.core.AutonomousTaskStatus.CANCELLED)
                                "Операция отклонена. Задача остановлена."
                            else "Подтверждённое действие уже было запущено. Оно не отменено и не будет повторено; проверь его результат."
                        )
                    }
                }
            }
            .setNegativeButton("Позже", null)
            .show()
    }


    private fun showLearningFeedback(lastAnswer: String) {
        val detailsInput = EditText(this).apply {
            hint = "Что было неверно или как VIRUS должен поступить?"
            minLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val subject = lastAnswer.trim().take(1_200).ifBlank { "Последний ответ VIRUS" }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label("Ответ оценивается как опыт, а не как автоматически истинное знание.", 13, secondaryText, false))
            addView(detailsInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Обратная связь VIRUS")
            .setView(body)
            .setPositiveButton("Полезно") { _, _ ->
                learningFeedback.record(LearningFeedbackKind.POSITIVE, subject, detailsInput.text?.toString().orEmpty())
                showMessage("Положительная оценка сохранена. Она не превращает ответ в подтверждённое правило.")
            }
            .setNegativeButton("Неверно / поправить") { _, _ ->
                val correction = detailsInput.text?.toString()?.trim().orEmpty()
                learningFeedback.record(LearningFeedbackKind.NEGATIVE, subject, correction)
                if (correction.isNotBlank()) {
                    learningMemory.remember(
                        title = "Поправка пользователя",
                        content = correction,
                        tags = listOf("feedback", "correction"),
                        trust = LearningMemoryTrust.PROVISIONAL,
                        source = "user_feedback"
                    )
                    showMessage("Поправка сохранена как непроверенный опыт. Она пока не будет выдаваться модели как подтверждённое знание.")
                } else {
                    showMessage("Отрицательная оценка сохранена. Чтобы VIRUS мог учесть её, добавь конкретную поправку.")
                }
            }
            .setNeutralButton("Отмена", null)
            .show()
    }

    private fun showLearningLessonDialog() {
        val titleInput = EditText(this).apply { hint = "Название правила или знания" }
        val contentInput = EditText(this).apply {
            hint = "Чему именно нужно научить VIRUS?"
            minLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(titleInput)
            addView(contentInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Новое знание")
            .setView(body)
            .setPositiveButton("Сохранить как черновик") { _, _ ->
                saveLearningLesson(titleInput.text?.toString().orEmpty(), contentInput.text?.toString().orEmpty(), false)
            }
            .setNegativeButton("Подтверждаю как проверенное") { _, _ ->
                saveLearningLesson(titleInput.text?.toString().orEmpty(), contentInput.text?.toString().orEmpty(), true)
            }
            .setNeutralButton("Отмена", null)
            .show()
    }

    private fun saveLearningLesson(title: String, content: String, confirmed: Boolean) {
        try {
            learningMemory.remember(
                title = title,
                content = content,
                tags = listOf("user_lesson"),
                trust = if (confirmed) LearningMemoryTrust.CONFIRMED else LearningMemoryTrust.PROVISIONAL,
                source = "explicit_user_lesson"
            )
            learningFeedback.record(
                LearningFeedbackKind.USER_LESSON,
                title,
                if (confirmed) "Пользователь явно подтвердил знание." else "Сохранено как непроверенный черновик."
            )
            showMessage(if (confirmed) "Знание сохранено как подтверждённое и может использоваться в подходящем контексте." else "Черновик сохранён. VIRUS пока не будет использовать его как подтверждённое знание.")
        } catch (error: Exception) {
            showMessage("Не удалось сохранить знание: ${error.message ?: error.javaClass.simpleName}")
        }
    }

    private fun extractBatchCodeProposal(answer: String): ProjectBatchProposal? {
        val begin = ProjectAssistantContextProvider.BATCH_PROPOSAL_BEGIN
        val end = ProjectAssistantContextProvider.BATCH_PROPOSAL_END
        val start = answer.indexOf(begin)
        if (start < 0) return null
        val contentStart = start + begin.length
        val finish = answer.indexOf(end, contentStart)
        if (finish < 0) return null
        val payload = answer.substring(contentStart, finish).trim()
        if (payload.isBlank() || payload.length > 8 * 1024 * 1024) return null
        return runCatching {
            val root = JSONObject(payload)
            val workspaceId = root.getString("workspaceId")
            require(workspaceId.isNotBlank() && workspaceId.length <= 256) { "Некорректный ID проекта." }
            val files = root.getJSONArray("files")
            require(files.length() in 1..20) { "Недопустимое количество файлов в предложении." }
            val proposals = (0 until files.length()).map { index ->
                val item = files.getJSONObject(index)
                val path = item.getString("path").trim()
                val original = item.getString("originalContent")
                val proposed = item.getString("proposedContent")
                require(path.isNotBlank() && path.length <= 1_024) { "Некорректный путь файла." }
                require(original.toByteArray(Charsets.UTF_8).size <= 256 * 1024) { "Исходный файл слишком большой." }
                require(proposed.toByteArray(Charsets.UTF_8).size <= 256 * 1024) { "Предложенный файл слишком большой." }
                ProjectBatchFileProposal(path, original, proposed)
            }
            require(proposals.map { it.relativePath }.distinct().size == proposals.size) {
                "В пакетном предложении повторяются пути файлов."
            }
            ProjectBatchProposal(workspaceId, proposals)
        }.getOrNull()
    }
    private fun extractCodeProposal(
        answer: String,
        activeDocument: ProjectTextDocument?
    ): Triple<String, String, String>? {
        val document = activeDocument ?: return null
        val begin = ProjectAssistantContextProvider.FILE_PROPOSAL_BEGIN
        val end = ProjectAssistantContextProvider.FILE_PROPOSAL_END
        val start = answer.indexOf(begin)
        if (start < 0) return null
        val contentStart = start + begin.length
        val finish = answer.indexOf(end, contentStart)
        if (finish < 0) return null
        val proposed = answer.substring(contentStart, finish).trim('\n', '\r')
        if (proposed.isBlank() || proposed.length > 256 * 1024) return null
        return Triple(document.relativePath, document.content, proposed)
    }

    private fun promptCreateProjectWorkspace(uri: Uri, resultFlags: Int) {
        val input = EditText(this).apply {
            hint = "Название проекта"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setText(uri.lastPathSegment?.substringAfterLast(':')?.take(48).orEmpty())
        }
        AlertDialog.Builder(this)
            .setTitle("Добавить проект Code Workshop")
            .setMessage("Выбранная папка станет корнем проекта. VIRUS получит доступ только к этой папке через Android.")
            .setView(input)
            .setPositiveButton("Добавить") { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    showMessage("Укажи название проекта.")
                    return@setPositiveButton
                }
                try {
                    val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    val grantFlags = resultFlags and readWrite
                    require(grantFlags == readWrite) {
                        "Android не предоставил одновременно разрешения чтения и записи. Выбери папку повторно."
                    }
                    contentResolver.takePersistableUriPermission(uri, grantFlags)
                    val app = application as VirusApplication
                    val workspace = app.projectWorkspaceProvider.createWorkspace(
                        id = UUID.randomUUID().toString(),
                        name = name,
                        treeUri = uri,
                        projectKind = ProjectKind.UNKNOWN
                    )
                    app.projectWorkspaceStore.save(workspace)
                    showMessage("Проект «$name» добавлен. Его файлы не изменялись.")
                } catch (error: Exception) {
                    showMessage("Не удалось добавить проект: ${error.message ?: error.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showProjectWorkspaces() {
        val app = application as VirusApplication
        val projects = try {
            app.projectWorkspaceStore.list()
        } catch (error: Exception) {
            showMessage("Не удалось прочитать список проектов: ${error.message ?: error.javaClass.simpleName}")
            return
        }
        if (projects.isEmpty()) {
            showMessage("Пока нет проектов Code Workshop. Сначала добавь выбранную папку как проект.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Проекты Code Workshop")
            .setItems(projects.map { it.name }.toTypedArray()) { _, index ->
                val project = projects[index]
                try {
                    val report = app.projectUnderstanding.inspect(project)
                    val inspectedAt = System.currentTimeMillis()
                    val updated = project.copy(
                        projectKind = report.detectedKind,
                        updatedAtMillis = inspectedAt,
                        lastInspectedAtMillis = inspectedAt
                    )
                    app.projectWorkspaceStore.save(updated)
                    showMessage("Анализ проекта: ${project.name}\n\n${report.renderSummary()}")
                } catch (error: Exception) {
                    showMessage("Не удалось открыть проект «${project.name}»: ${error.message ?: error.javaClass.simpleName}")
                }
            }
            .setNegativeButton("Закрыть", null)
            .show()
    }

    private fun showMessage(message: String) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
    }

    private fun panel(title: String, description: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            setBackgroundColor(panelColor)
            addView(label(title, 18, primaryText, true))
            addView(space(8))
            addView(label(description, 14, secondaryText, false))
        }

    private fun label(text: String, size: Int, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.START
            setLineSpacing(dp(3).toFloat(), 1f)
        }

    private fun space(height: Int) = TextView(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(height))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}