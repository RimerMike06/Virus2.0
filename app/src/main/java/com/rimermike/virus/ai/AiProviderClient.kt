package com.rimermike.virus.ai

import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.File
import java.util.Base64
import java.net.HttpURLConnection
import java.net.URL

data class ProviderToolDefinition(
    val id: String,
    val functionName: String,
    val description: String,
    val parameters: JSONObject
)

data class ProviderMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: JSONArray? = null,
    val toolCallId: String? = null
)

data class ProviderToolCall(val id: String, val functionName: String, val arguments: JSONObject, val argumentsValid: Boolean = true)
data class ProviderResponse(val content: String, val toolCalls: List<ProviderToolCall>)

/** Provider-neutral OpenAI-compatible gateway with ordered fallback and optional function calling. */
class AiProviderClient(private val credentials: ApiCredentialStore) {\n    companion object { private const val MAX_VISION_IMAGE_BYTES = 6L * 1024L * 1024L }
    private data class ProviderConfig(val id: String, val endpoint: String, val model: String)

    fun send(prompt: String): String =
        sendConversation("Ты — полезный ИИ-ассистент. Отвечай ясно и точно.", listOf(ChatMessage("user", prompt)))

    fun sendConversation(systemPrompt: String, messages: List<ChatMessage>, jsonMode: Boolean = false): String {
        if (messages.isEmpty()) return "Сообщение пустое."
        val selected = credentials.getSelectedProvider()
            ?: return "Сначала настрой ИИ-провайдера и сохрани API-ключ."
        val order = providerOrder(selected)
        if (order.isEmpty()) return "Нет сохранённого API-ключа или настроек провайдера."

        var lastError = "Ошибка подключения: ИИ-провайдер недоступен."
        for (provider in order) {
            val key = try { credentials.get(provider) } catch (_: Exception) { null } ?: continue
            try {
                return request(configFor(provider)!!, key, systemPrompt, messages, jsonMode)
            } catch (e: ProviderException) {
                lastError = "Ошибка подключения: " + (e.message ?: "ошибка провайдера")
                if (!e.retryable) break
            } catch (_: Exception) {
                lastError = "Ошибка подключения: не удалось связаться с $provider. Проверь адрес API и интернет."
            }
        }
        return lastError
    }

    fun sendWithTools(
        systemPrompt: String,
        messages: List<ProviderMessage>,
        tools: List<ProviderToolDefinition>
    ): ProviderResponse {
        if (messages.isEmpty()) return ProviderResponse("Сообщение пустое.", emptyList())
        val selected = credentials.getSelectedProvider()
            ?: return ProviderResponse("Сначала настрой ИИ-провайдера и сохрани API-ключ.", emptyList())
        val order = providerOrder(selected)
        if (order.isEmpty()) return ProviderResponse("Нет сохранённого API-ключа или настроек провайдера.", emptyList())

        var lastError = "Ошибка подключения: ИИ-провайдер недоступен."
        for (provider in order) {
            val key = try { credentials.get(provider) } catch (_: Exception) { null } ?: continue
            try {
                return requestWithTools(configFor(provider)!!, key, systemPrompt, messages, tools)
            } catch (e: ProviderException) {
                lastError = "Ошибка подключения: " + (e.message ?: "ошибка провайдера")
                if (!e.retryable) break
            } catch (_: Exception) {
                lastError = "Ошибка подключения: не удалось связаться с $provider. Проверь адрес API и интернет."
            }
        }
        return ProviderResponse(lastError, emptyList())
    }

    /**
     * Sends an explicitly selected local image to the configured OpenAI-compatible
     * provider. The chosen model must support image_url content parts.
     */
    fun analyzeImage(systemPrompt: String, prompt: String, imageFile: File): String {
        if (!imageFile.isFile) return "Снимок экрана не найден. Сначала сделай новый снимок."
        if (imageFile.length() !in 1..MAX_VISION_IMAGE_BYTES) {
            return "Размер изображения превышает безопасный лимит 6 MiB или файл пуст."
        }
        val selected = credentials.getSelectedProvider()
            ?: return "Сначала настрой ИИ-провайдера и сохрани API-ключ."
        val order = providerOrder(selected)
        if (order.isEmpty()) return "Нет сохранённого API-ключа или настроек провайдера."
        val imageData = try {
            Base64.getEncoder().encodeToString(imageFile.readBytes())
        } catch (error: Exception) {
            return "Не удалось прочитать снимок: ${error.message ?: error.javaClass.simpleName}"
        }
        var lastError = "Ошибка подключения: ИИ-провайдер недоступен."
        for (provider in order) {
            val key = try { credentials.get(provider) } catch (_: Exception) { null } ?: continue
            try {
                val config = configFor(provider) ?: continue
                val content = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", prompt))
                    .put(JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put("url", "data:image/png;base64,$imageData")
                    ))
                val messages = JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", content))
                val payload = JSONObject()
                    .put("model", config.model)
                    .put("messages", messages)
                    .put("max_tokens", 1200)
                val response = JSONObject(post(config, key, payload))
                    .getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                    .optString("content")
                if (response.isNotBlank()) return response
                lastError = "Провайдер вернул пустой ответ при анализе изображения."
            } catch (error: ProviderException) {
                lastError = "Провайдер не смог обработать изображение: ${error.message ?: "ошибка"}"
                if (!error.retryable) break
            } catch (error: Exception) {
                lastError = "Не удалось выполнить анализ изображения: ${error.message ?: error.javaClass.simpleName}"
            }
        }
        return lastError
    }

    private fun providerOrder(selected: String): List<String> =
        (listOf(selected) + listOf("Groq", "OpenRouter", "Custom"))
            .distinct().filter { credentials.hasKey(it) && configFor(it) != null }

    private fun configFor(provider: String): ProviderConfig? = when (provider) {
        "Groq" -> ProviderConfig("Groq", "https://api.groq.com/openai/v1/chat/completions", "openai/gpt-oss-20b")
        "OpenRouter" -> ProviderConfig("OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "openrouter/free")
        "Custom" -> {
            val endpoint = credentials.getCustomProviderEndpoint()
            val model = credentials.getCustomProviderModel()
            if (endpoint.isNullOrBlank() || model.isNullOrBlank()) null
            else ProviderConfig("Custom", endpoint, model)
        }
        else -> null
    }

    private fun request(
        config: ProviderConfig,
        key: String,
        systemPrompt: String,
        messages: List<ChatMessage>,
        jsonMode: Boolean
    ): String {
        val apiMessages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        messages.forEach { apiMessages.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val payload = JSONObject()
            .put("model", config.model)
            .put("messages", apiMessages)
            .put("max_tokens", 1200)
        if (jsonMode) payload.put("response_format", JSONObject().put("type", "json_object"))
        val response = post(config, key, payload)
        return JSONObject(response).getJSONArray("choices")
            .getJSONObject(0).getJSONObject("message")
            .optString("content").ifBlank { "Получен пустой ответ." }
    }

    private fun requestWithTools(
        config: ProviderConfig,
        key: String,
        systemPrompt: String,
        messages: List<ProviderMessage>,
        tools: List<ProviderToolDefinition>
    ): ProviderResponse {
        val apiMessages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
        messages.forEach { message ->
            val item = JSONObject().put("role", message.role)
            if (message.content != null) item.put("content", message.content)
            if (message.toolCalls != null) item.put("tool_calls", message.toolCalls)
            if (message.toolCallId != null) item.put("tool_call_id", message.toolCallId)
            apiMessages.put(item)
        }
        val apiTools = JSONArray()
        tools.forEach { tool ->
            apiTools.put(JSONObject()
                .put("type", "function")
                .put("function", JSONObject()
                    .put("name", tool.functionName)
                    .put("description", tool.description)
                    .put("parameters", tool.parameters)))
        }
        val payload = JSONObject()
            .put("model", config.model)
            .put("messages", apiMessages)
            .put("tools", apiTools)
            .put("tool_choice", "auto")
            .put("max_tokens", 1200)
        val root = JSONObject(post(config, key, payload))
        val message = root.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val calls = mutableListOf<ProviderToolCall>()
        val rawCalls = message.optJSONArray("tool_calls") ?: JSONArray()
        for (i in 0 until rawCalls.length()) {
            val call = rawCalls.optJSONObject(i) ?: continue
            val function = call.optJSONObject("function") ?: continue
            val name = function.optString("name")
            val callId = call.optString("id")
            val rawArgs = function.optString("arguments", "{}")
            if (name.isBlank() || callId.isBlank()) continue
            val parsed = try { JSONObject(rawArgs) to true } catch (_: Exception) { JSONObject() to false }
            calls += ProviderToolCall(callId, name, parsed.first, parsed.second)
        }
        return ProviderResponse(message.optString("content"), calls)
    }

    private fun post(config: ProviderConfig, key: String, payload: JSONObject): String {
        val connection = URL(config.endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 60000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "application/json")
            if (config.id == "OpenRouter") {
                connection.setRequestProperty("HTTP-Referer", "https://github.com/RimerMike06/Virus2.0")
                connection.setRequestProperty("X-Title", "VIRUS 2.0")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            }.orEmpty()
            if (status !in 200..299) {
                val retry = status == 401 || status == 403 || status == 429 || status >= 500 || status == 400
                val message = when (status) {
                    400 -> "${config.id} не принял формат запроса с инструментами или параметры модели."
                    401, 403 -> "${config.id} отклонил ключ или запретил доступ."
                    402 -> "${config.id} сообщил об ограничении баланса или тарифа."
                    404 -> "Модель или endpoint не найдены у ${config.id}."
                    429 -> "${config.id} ограничил запросы. Проверяю резервный провайдер."
                    in 500..599 -> "${config.id} временно недоступен."
                    else -> "${config.id} вернул HTTP $status."
                }
                throw ProviderException(message, retry)
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private class ProviderException(message: String, val retryable: Boolean) : Exception(message)
}
