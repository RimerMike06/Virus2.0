package com.rimermike.virus.core

import java.util.Locale

enum class AgentMode { UNIFIED }
enum class AgentStage { RECEIVED, TOOL_EXECUTED, TOOL_REJECTED, NO_TOOL_REQUEST }

data class AgentRunResult(
    val stage: AgentStage,
    val toolId: String? = null,
    val output: String? = null
)

data class AgentToolRequest(val toolId: String, val arguments: Map<String, String>)

/** Conservative router for explicit diagnostics, app management, settings and terminal requests. */
class AgentRuntime(private val tools: AssistantToolRegistry) {
    fun resolveExplicitRequests(userText: String): List<AgentToolRequest> {
        val normalized = userText.trim()
        val lower = normalized.lowercase(Locale.ROOT)
        val terminalCommand = extractTerminalCommand(normalized)
        if (terminalCommand != null) return listOf(AgentToolRequest("terminal.read_only", mapOf("command" to terminalCommand)))

        val requested = linkedMapOf<String, Map<String, String>>()
        if (listOf("прочитай выбранный файл", "прочти выбранный файл", "прочитай открытый файл", "содержимое выбранного файла").any(lower::contains)) {
            requested["android.file_read"] = emptyMap()
        }
        if (listOf("прочитай буфер обмена", "что в буфере обмена", "покажи буфер обмена").any(lower::contains)) {
            requested["android.clipboard_read"] = emptyMap()
        }
        extractPayload(normalized, lower, listOf("скопируй в буфер:", "скопируй текст:"))?.let {
            requested["android.clipboard_write"] = mapOf("text" to it)
        }
        extractPayload(normalized, lower, listOf("поделиться текстом:", "отправь через меню поделиться:"))?.let {
            requested["android.share_text"] = mapOf("text" to it)
        }
        if (listOf("поделиться выбранным файлом", "отправить выбранный файл").any(lower::contains)) {
            requested["android.share_file"] = emptyMap()
        }
        extractTarget(normalized, lower, listOf("открой сайт ", "открой адрес ", "перейди на сайт "))?.let {
            requested["network.browser"] = mapOf("url" to it)
        }
        extractTarget(normalized, lower, listOf("сделай http get ", "получи страницу ", "http get "))?.let {
            requested["network.http_get"] = mapOf("url" to it)
        }
        extractTarget(normalized, lower, listOf("вызови api ", "получи json из api "))?.let {
            requested["network.api_get"] = mapOf("url" to it)
        }
        extractTarget(normalized, lower, listOf("скачай файл ", "загрузи файл по ссылке "))?.let {
            requested["network.download"] = mapOf("url" to it)
        }
        if (listOf("диагностика сети", "проверь интернет соединение", "проверь подключение к интернету").any(lower::contains)) {
            requested["network.diagnostics"] = emptyMap()
        }
        if (listOf("проверь wifi", "проверь wi-fi", "состояние wifi", "состояние wi-fi", "включен ли wifi", "включён ли wifi").any(lower::contains)) {
            requested["network.wifi"] = mapOf("action" to "get")
        }
        if (listOf("покажи содержимое папки", "покажи файлы", "список файлов", "содержимое рабочей папки", "покажи папку").any(lower::contains)) {
            requested["android.file_list"] = emptyMap()
        }
        extractTarget(normalized, lower, listOf("найди файл ", "найди папку ", "найди в файлах "))?.let {
            requested["android.file_search"] = mapOf("query" to it)
        }
        if (listOf("список приложений", "какие приложения установлены", "покажи приложения", "перечень приложений").any(lower::contains)) {
            requested["android.app_list"] = emptyMap()
        }
        extractTarget(normalized, lower, listOf("информация о приложении ", "сведения о приложении ", "покажи информацию о приложении "))?.let {
            requested["android.app_info"] = mapOf("app" to it)
        }
        extractTarget(normalized, lower, listOf("открой разрешения приложения ", "настройки приложения ", "открой сведения о приложении "))?.let {
            requested["android.app_details"] = mapOf("app" to it)
        }
        extractTarget(normalized, lower, listOf("удали приложение ", "удалить приложение "))?.let {
            requested["android.app_uninstall"] = mapOf("app" to it)
        }

        val launchTarget = extractTarget(normalized, lower, listOf("открой приложение ", "запусти приложение ", "открой программу ", "запусти программу "))
        if (launchTarget != null) requested["android.app_launch"] = mapOf("app" to launchTarget)

        if (listOf("проверь уведомления virus", "статус уведомлений virus", "уведомления включены", "разрешены ли уведомления").any(lower::contains)) {
            requested["android.notifications"] = mapOf("action" to "get")
        }
        if (listOf("открой настройки уведомлений", "настройки уведомлений virus").any(lower::contains)) {
            requested["android.notifications"] = mapOf("action" to "open")
        }
        when {
            listOf("выключи не беспокоить", "отключи не беспокоить", "выключи режим не беспокоить").any(lower::contains) ->
                requested["android.dnd"] = mapOf("mode" to "off")
            listOf("полная тишина", "заблокируй все уведомления").any(lower::contains) ->
                requested["android.dnd"] = mapOf("mode" to "none")
            listOf("только будильники", "режим только будильники").any(lower::contains) ->
                requested["android.dnd"] = mapOf("mode" to "alarms")
            listOf("приоритетные уведомления", "режим приоритетных уведомлений").any(lower::contains) ->
                requested["android.dnd"] = mapOf("mode" to "priority")
            lower.contains("режим не беспокоить") || lower.contains("проверь не беспокоить") ->
                requested["android.dnd"] = mapOf("mode" to "get")
        }

        val settingsTarget = extractTarget(normalized, lower, listOf("открой настройки ", "перейди в настройки ", "открой раздел настроек "))
        if (settingsTarget != null) requested["android.settings"] = mapOf("section" to settingsTarget)

        resolveDeviceControls(lower).forEach { (id, args) -> requested[id] = args }
        resolveAndroidDiagnostics(lower)
            .filterNot { it == "android.network" && settingsTarget != null }
            .forEach { requested[it] = emptyMap() }
        if (requested.isEmpty()) return emptyList()
        return requested.map { (id, args) -> AgentToolRequest(id, args) }
    }

    fun handleExplicitRequest(userText: String): AgentRunResult {
        val requests = resolveExplicitRequests(userText)
        if (requests.isEmpty()) return AgentRunResult(AgentStage.NO_TOOL_REQUEST)
        val results = requests.map { request ->
            request.toolId to tools.execute(request.toolId, request.arguments)
        }
        val success = results.all { it.second.success }
        return AgentRunResult(
            if (success) AgentStage.TOOL_EXECUTED else AgentStage.TOOL_REJECTED,
            requests.joinToString(",") { it.toolId },
            if (results.size == 1) results.single().second.message
            else results.joinToString("\n\n") { (id, result) -> "[$id] ${result.message}" }
        )
    }

    private fun extractTarget(original: String, lower: String, prefixes: List<String>): String? {
        val prefix = prefixes.firstOrNull(lower::startsWith) ?: return null
        return original.substring(prefix.length).trim().trimEnd('.', '!', '?', ' ')
            .takeIf { it.isNotBlank() && it.length <= 100 }
    }

    private fun resolveDeviceControls(lower: String): Map<String, Map<String, String>> {
        val result = linkedMapOf<String, Map<String, String>>()
        val volumeCommand = listOf("установи громкость", "поставь громкость", "измени громкость", "сделай громкость").any(lower::contains)
        if (lower.contains("громкост")) {
            val level = Regex("(\\d{1,3})\\s*%").find(lower)?.groupValues?.get(1)
            val stream = when {
                listOf("звон", "рингтон").any(lower::contains) -> "ring"
                lower.contains("будильник") -> "alarm"
                lower.contains("уведомлен") -> "notification"
                lower.contains("систем") -> "system"
                else -> "media"
            }
            result["android.volume"] = if (volumeCommand && level != null)
                mapOf("action" to "set", "level" to level, "stream" to stream)
            else mapOf("action" to "get", "stream" to stream)
        }
        val brightnessCommand = listOf("установи яркость", "поставь яркость", "измени яркость", "сделай яркость").any(lower::contains)
        if (lower.contains("яркост")) {
            val level = Regex("(\\d{1,3})\\s*%").find(lower)?.groupValues?.get(1)
            result["android.brightness"] = if (brightnessCommand && level != null)
                mapOf("action" to "set", "level" to level)
            else mapOf("action" to "get")
        }
        when {
            listOf("беззвучный режим", "режим без звука", "выключи звук звонка").any(lower::contains) ->
                result["android.sound_mode"] = mapOf("mode" to "silent")
            listOf("режим вибрации", "виброрежим", "включи вибрацию звонка").any(lower::contains) ->
                result["android.sound_mode"] = mapOf("mode" to "vibrate")
            listOf("обычный режим звука", "включи звук звонка").any(lower::contains) ->
                result["android.sound_mode"] = mapOf("mode" to "normal")
            lower.contains("какой режим звука") || lower.contains("текущий режим звонка") ->
                result["android.sound_mode"] = emptyMap()
        }
        return result
    }

    private fun resolveAndroidDiagnostics(value: String): List<String> {
        val ids = linkedSetOf<String>()
        if (listOf("состояние батареи", "уровень заряда", "заряд батареи", "заряда батареи", "battery status").any(value::contains)) ids += "android.battery"
        if (listOf("оперативная память", "оперативную память", "сколько ram", "состояние ram", "memory usage").any(value::contains)) ids += "android.memory"
        if (listOf("свободное место", "состояние хранилища", "объём накопителя", "storage status").any(value::contains)) ids += "android.storage"
        if (listOf("характеристики процессора", "информация о cpu", "cpu info").any(value::contains)) ids += "android.cpu"
        if (listOf("температурный статус", "проверь перегрев", "thermal status").any(value::contains)) ids += "android.thermal"
        if (listOf("список датчиков", "какие датчики", "sensor list").any(value::contains)) ids += "android.sensors"
        if (listOf("состояние подключения", "тип подключения", "информация о сети", "network status", "проверь интернет соединение", "проверь wi-fi", "проверь wifi", "состояние wi-fi", "состояние wifi").any(value::contains)) ids += "android.network"
        if (listOf("модель телефона", "версия android", "информация об устройстве", "device info").any(value::contains)) ids += "android.device_info"
        return ids.toList()
    }

    private fun extractPayload(original: String, lower: String, prefixes: List<String>): String? {
        val prefix = prefixes.firstOrNull(lower::startsWith) ?: return null
        return original.substring(prefix.length).trim().takeIf { it.isNotBlank() && it.length <= 100_000 }
    }

    private fun extractTerminalCommand(text: String): String? {
        val lower = text.lowercase(Locale.ROOT)
        val prefixes = listOf("выполни команду в терминале:", "выполни команду:", "терминал:")
        val prefix = prefixes.firstOrNull(lower::startsWith) ?: return null
        return text.substring(prefix.length).trim().takeIf { it.isNotEmpty() }
    }
}
