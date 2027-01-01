package com.rimermike.virus.ai

import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Provider-neutral OpenAI-compatible gateway with ordered fallback. */
class AiProviderClient(private val credentials: ApiCredentialStore) {
    private data class ProviderConfig(val id: String, val endpoint: String, val model: String)

    fun send(prompt: String): String =
        sendConversation("Ты — полезный ИИ-ассистент. Отвечай ясно и точно.", listOf(ChatMessage("user", prompt)))

    fun sendConversation(systemPrompt: String, messages: List<ChatMessage>, jsonMode: Boolean = false): String {
        if (messages.isEmpty()) return "Сообщение пустое."
        val selected = credentials.getSelectedProvider()
            ?: return "Сначала настрой ИИ-провайдера и сохрани API-ключ."
        val order = (listOf(selected) + listOf("Groq", "OpenRouter", "Custom"))
            .distinct().filter { credentials.hasKey(it) && configFor(it) != null }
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
            val apiMessages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt))
            messages.forEach { apiMessages.put(JSONObject().put("role", it.role).put("content", it.content)) }
            val payload = JSONObject()
                .put("model", config.model)
                .put("messages", apiMessages)
                .put("max_tokens", 1200)
            if (jsonMode) payload.put("response_format", JSONObject().put("type", "json_object"))
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            }.orEmpty()
            if (status !in 200..299) {
                val retry = status == 401 || status == 403 || status == 429 || status >= 500
                val message = when (status) {
                    401, 403 -> "${config.id} отклонил ключ или запретил доступ."
                    402 -> "${config.id} сообщил об ограничении баланса или тарифа."
                    404 -> "Модель или endpoint не найдены у ${config.id}."
                    429 -> "${config.id} ограничил запросы. Проверяю резервный провайдер."
                    in 500..599 -> "${config.id} временно недоступен."
                    else -> "${config.id} вернул HTTP $status."
                }
                throw ProviderException(message, retry)
            }
            return JSONObject(response).getJSONArray("choices")
                .getJSONObject(0).getJSONObject("message")
                .optString("content").ifBlank { "Получен пустой ответ." }
        } finally {
            connection.disconnect()
        }
    }

    private class ProviderException(message: String, val retryable: Boolean) : Exception(message)
}
