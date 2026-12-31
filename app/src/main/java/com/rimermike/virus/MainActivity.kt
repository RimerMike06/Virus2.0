package com.rimermike.virus

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.rimermike.virus.security.ApiCredentialStore
import com.rimermike.virus.ai.AiProviderClient
import com.rimermike.virus.ai.AiAssistantEngine
import com.rimermike.virus.ai.ChatMemoryStore
import com.rimermike.virus.ai.TaskPlanner
import com.rimermike.virus.core.AndroidDiagnosticsTool
import com.rimermike.virus.core.AssistantToolRegistry
import com.rimermike.virus.security.SharedPreferencesDeletionPermissionStore
import java.util.concurrent.Executors

class MainActivity : Activity() {
    companion object { private const val REQUEST_READ_FILE = 4102 }
    private val pageColor = Color.rgb(13, 18, 28)
    private val panelColor = Color.rgb(25, 33, 47)
    private val primaryText = Color.rgb(240, 244, 250)
    private val secondaryText = Color.rgb(166, 180, 199)
    private lateinit var providerStatus: TextView
    private val credentials by lazy { ApiCredentialStore(applicationContext) }
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val providerClient by lazy { AiProviderClient(credentials) }
    private val assistant by lazy { AiAssistantEngine(providerClient, ChatMemoryStore(applicationContext)) }
    private val taskPlanner by lazy { TaskPlanner(providerClient) }
    private val deletionPermissionStore by lazy { SharedPreferencesDeletionPermissionStore(applicationContext) }
    private val toolRegistry by lazy { AssistantToolRegistry(deletionPermissionStore = deletionPermissionStore).apply { register(AndroidDiagnosticsTool(applicationContext)) } }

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
        val chatPanel = panel("Диалог с VIRUS", "Вирус учитывает историю разговора и помогает планировать многошаговые задачи.")
        val promptInput = EditText(this).apply {
            hint = "Напиши сообщение VIRUS"
            setTextColor(primaryText)
            setHintTextColor(secondaryText)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        val answer = label("История диалога появится здесь.", 14, secondaryText, false)
        answer.text = assistant.history().joinToString("\n\n") { (if (it.role == "user") "Ты" else "VIRUS") + ":\n" + it.content }
        val sendButton = Button(this).apply {
            text = "Отправить ИИ"
            setOnClickListener {
                val prompt = promptInput.text?.toString()?.trim().orEmpty()
                if (prompt.isBlank()) {
                    showMessage("Сначала напиши сообщение.")
                } else {
                    isEnabled = false
                    text = "Отправка…"
                    answer.text = "VIRUS подключается к ИИ…"
                    aiExecutor.execute {
                        val result = try {
                            val reply = assistant.reply(prompt)
                            val transcript = reply.conversation.joinToString("\n\n") { item ->
                                (if (item.role == "user") "Ты" else "VIRUS") + ":\n" + item.content
                            }
                            transcript.ifBlank { reply.answer }
                        } catch (error: Exception) {
                            "Ошибка: " + (error.message ?: "неизвестная ошибка")
                        }
                        runOnUiThread {
                            answer.text = result
                            isEnabled = true
                            text = "Отправить ИИ"
                        }
                    }
                }
            }
        }
        chatPanel.addView(space(8))
        chatPanel.addView(promptInput)
        chatPanel.addView(sendButton)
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
                        val result = try {
                            val plan = taskPlanner.createPlan(task)
                            buildString {
                                append(plan.title)
                                plan.steps.forEachIndexed { index, step -> append("\n\n").append(index + 1).append(". ").append(step) }
                                if (plan.cautions.isNotEmpty()) {
                                    append("\n\nВажно:")
                                    plan.cautions.forEach { append("\n• ").append(it) }
                                }
                                append("\n\nЭто план, действия ещё не выполнялись.")
                            }
                        } catch (error: Exception) {
                            "Не удалось составить план: " + (error.message ?: "неизвестная ошибка")
                        }
                        runOnUiThread {
                            AlertDialog.Builder(this@MainActivity).setTitle("План VIRUS").setMessage(result).setPositiveButton("Закрыть", null).show()
                            isEnabled = true
                            text = "Составить план задачи"
                        }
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
        chatPanel.addView(space(8))
        chatPanel.addView(answer)
        content.addView(chatPanel)
        content.addView(space(14))
        content.addView(panel(
            "Голосовое общение",
            "Голосовой движок, непрерывный диалог и активация по слову «Вирус» — в разработке."
        ))
        content.addView(space(14))
        content.addView(panel(
            "Инструменты и разработка",
            "Планируются Termux, работа с файлами, диагностика Android и мастерская программирования."
        ))
        content.addView(space(8))
        content.addView(Button(this).apply {
            text = "Проверить устройство"
            setOnClickListener {
                val toolId = "android.device_info"
                val arguments = emptyMap<String, String>()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Подтвердить действие VIRUS?")
                    .setMessage("VIRUS запросит базовые сведения об устройстве: модель, версию Android и версию приложения. Личные файлы и данные приложений не читаются. Выполнить сейчас?")
                    .setPositiveButton("Разрешить один раз") { _, _ ->
                        val approval = toolRegistry.approve(toolId, arguments)
                        val result = toolRegistry.execute(toolId, arguments, approval)
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle(if (result.success) "Диагностика Android" else "Ошибка диагностики")
                            .setMessage(result.message)
                            .setPositiveButton("Закрыть", null)
                            .show()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })

        content.addView(space(14))
        val toolsPanel = panel(
            "Центр инструментов",
            "Каждое действие запрашивает отдельное подтверждение. Android всё равно ограничивает доступ приложений системной песочницей."
        )
        toolsPanel.addView(Button(this).apply {
            text = "Выбрать файл и прочитать"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Подтвердить чтение файла")
                    .setMessage("После разрешения откроется системный выбор файлов. VIRUS прочитает только выбранный тобой файл.")
                    .setPositiveButton("Продолжить") { _, _ ->
                        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        startActivityForResult(intent, REQUEST_READ_FILE)
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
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
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Подтвердить открытие сайта")
                                .setMessage("VIRUS передаст этот адрес браузеру:\\n$raw")
                                .setPositiveButton("Открыть") { _, _ ->
                                    try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
                                    catch (_: Exception) { showMessage("Не найдено приложение для открытия адреса.") }
                                }
                                .setNegativeButton("Отмена", null)
                                .show()
                        }
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
        toolsPanel.addView(Button(this).apply {
            text = "Открыть Termux"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Подтвердить запуск Termux")
                    .setMessage("VIRUS откроет приложение Termux. Команды пока не запускаются: для безопасного выполнения нужен отдельный настроенный мост Termux:Tasker с проверкой каждой команды.")
                    .setPositiveButton("Открыть") { _, _ ->
                        val launch = packageManager.getLaunchIntentForPackage("com.termux")
                        if (launch != null) startActivity(launch) else showMessage("Termux не установлен.")
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        })
        toolsPanel.addView(label(
            "ADB/Shizuku: требуется отдельная установка и настройка Shizuku; прямой привилегированный доступ не включён.\\nМастерская кода: редактор и изолированное выполнение ещё не подключены — произвольный код пока не запускается.",
            12, secondaryText, false
        ))
        content.addView(toolsPanel)
        content.addView(space(14))
        content.addView(panel(
            "Безопасность данных",
            "VIRUS не должен удалять файлы, приложения или другие данные без явного подтверждения пользователя."
        ))
        content.addView(space(8))
        content.addView(Button(this).apply {
            text = "Хранилище разрешений на удаление"
            setOnClickListener { showDeletionPermissions() }
        })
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
        refreshProviderStatus()
    }

    @Deprecated("Uses the platform document picker result for broad API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_READ_FILE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            AlertDialog.Builder(this)
                .setTitle("Подтвердить чтение выбранного файла")
                .setMessage("VIRUS прочитает содержимое выбранного файла. Продолжить?")
                .setPositiveButton("Прочитать") { _, _ ->
                    aiExecutor.execute {
                        val content = try {
                            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(12000) }
                                ?: "Не удалось открыть файл."
                        } catch (error: Exception) {
                            "Ошибка чтения: ${error.message ?: "неизвестная ошибка"}"
                        }
                        runOnUiThread {
                            AlertDialog.Builder(this)
                                .setTitle("Результат чтения файла")
                                .setMessage(content)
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
        aiExecutor.shutdown()
        super.onDestroy()
    }

    private fun showDeletionPermissions() {
        val permissions = toolRegistry.deletionPermissions()
        if (permissions.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Разрешения на удаление")
                .setMessage("Постоянных разрешений пока нет. Они появятся здесь, когда будет подключён инструмент удаления и ты явно разрешишь ему работу с конкретным объектом. Общих разрешений на удаление нет.")
                .setPositiveButton("Закрыть", null)
                .show()
            return
        }
        val labels = permissions.map { it.toolId + "\\n" + it.targetId }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Разрешения на удаление")
            .setItems(labels) { _, index ->
                val permission = permissions[index]
                AlertDialog.Builder(this)
                    .setTitle("Отозвать разрешение?")
                    .setMessage("Инструмент: " + permission.toolId + "\\nОбъект: " + permission.targetId + "\\nПосле отзыва это разрешение нельзя будет использовать.")
                    .setPositiveButton("Отозвать") { _, _ ->
                        toolRegistry.revokeDeletionPermission(permission.toolId, permission.targetId)
                        showDeletionPermissions()
                    }
                    .setNegativeButton("Назад", null)
                    .show()
            }
            .setNegativeButton("Закрыть", null)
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
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(height)
        )
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
