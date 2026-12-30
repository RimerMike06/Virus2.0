package com.rimermike.virus.ai

import com.rimermike.virus.security.ApiCredentialStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * VIRUS AI Gateway.
 *
 * Uses a provider-neutral request path and automatically falls back between
 * configured providers. OpenRouter's free router selects an available free
 * model dynamically, avoiding a hard dependency on one model ID.
 * Keys are read from encrypted storage only when needed.
 */
class AiProviderClient(private val credentials: ApiCredentialStore) {
    fun send(prompt: String): String {
        val selected = credentials.getSelectedProvider()
            ?: return "Сначала настрой ИИ-провайдера и сохрани API-ключ."
        val order = listOf(selected, if (selected == "Groq") "OpenRouter" else "Groq")
            .distinct().filter { credentials.hasKey(it) }
        if (order.isEmpty()) return "Нет сохранённого API-ключа. Открой настройки ИИ-провайдера."

        var lastError = "ИИ-провайдер недоступен."
        for (provider in order) {
            val key = credentials.get(provider) ?: continue
            try {
                return request(provider, key, prompt)
            } catch (e: ProviderException) {
                lastError = e.message ?: lastError
                if (!e.retryable) break
            } catch (_: Exception) {
                lastError = "Не удалось связаться с $provider. Проверь интернет."
            }
        }
        return lastError
    }

    private fun request(provider: String, key: String, prompt: String): String {
        val endpoint: String
        val model: String
        when (provider) {
            "Groq" -> {
                endpoint = "https://api.groq.com/openai/v1/chat/completions"
                model = "openai/gpt-oss-20b"
            }
            "OpenRouter" -> {
                endpoint = "https://openrouter.ai/api/v1/chat/completions"
                model = "openrouter/free"
            }
            else -> throw ProviderException("Неизвестный провайдер.", false)
        }

        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 45000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "application/json")
            if (provider == "OpenRouter") {
                connection.setRequestProperty("HTTP-Referer", "https://github.com/RimerMike06/Virus2.0")
                connection.setRequestProperty("X-Title", "VIRUS 2.0")
            }

            val payload = JSONObject()
                .put("model", model)
                .put("messages", JSONArray().put(
                    JSONObject().put("role", "user").put("content", prompt)
                ))
                .put("max_tokens", 700)
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            }.orEmpty()

            if (status !in 200..299) {
                val retry = status == 429 || status >= 500
                val message = when (status) {
                    401, 403 -> "$provider отклонил ключ. Проверь его в настройках."
                    402 -> "$provider сообщил об ограничении баланса или тарифа."
                    404 -> "Модель $model недоступна у $provider."
                    429 -> "$provider ограничил запросы. Проверяю резервный провайдер."
                    in 500..599 -> "$provider временно недоступен."
                    else -> "$provider вернул HTTP $status."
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
