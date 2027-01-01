package com.rimermike.virus.core

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.UUID

private object SafeNetwork {
    const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    const val MAX_DOWNLOAD_BYTES = 10 * 1024 * 1024

    fun validateHttps(raw: String): URL {
        val url = URL(raw)
        require(url.protocol.equals("https", true)) { "Разрешены только HTTPS-адреса." }
        require(url.userInfo == null) { "URL с логином или паролем запрещён." }
        require(url.port == -1 || url.port == 443) { "Разрешён только стандартный HTTPS-порт." }
        val host = url.host.lowercase()
        require(host.isNotBlank() && host != "localhost" && !host.endsWith(".local")) { "Локальные адреса запрещены." }
        require(!host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) { "Прямые IP-адреса запрещены; используй доменное имя." }
        val addresses = InetAddress.getAllByName(host)
        require(addresses.isNotEmpty() && addresses.all { isPublic(it) }) { "Адрес разрешается в локальную или специальную сеть." }
        return url
    }

    private fun isPublic(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address
        if (address is java.net.Inet4Address) {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            val c = bytes[2].toInt() and 0xff
            return when {
                a == 0 || a == 10 || a == 127 || a >= 224 -> false
                a == 100 && b in 64..127 -> false // Shared address space (CGNAT).
                a == 169 && b == 254 -> false
                a == 172 && b in 16..31 -> false
                a == 192 && (b == 168 || b == 0) -> false
                a == 192 && b == 88 && c == 99 -> false
                a == 198 && (b == 18 || b == 19 || b == 51) -> false
                a == 203 && b == 0 && c == 113 -> false
                else -> true
            }
        }
        if (address is java.net.Inet6Address) {
            val host = address.hostAddress.substringBefore('%')
            if (host.startsWith("fc", true) || host.startsWith("fd", true) ||
                host.startsWith("2001:db8", true)) return false
        }
        return true
    }

    fun open(url: URL, method: String = "GET"): HttpURLConnection {
        val connection = url.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 12_000
        connection.requestMethod = method
        connection.setRequestProperty("User-Agent", "VIRUS-2.0 Android")
        connection.setRequestProperty("Accept", "text/plain, application/json, application/xml, text/html, */*")
        return connection
    }

    fun readBounded(connection: HttpURLConnection, max: Int): ByteArray {
        val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            ?: return ByteArray(0)
        return stream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= max) { "Ответ превышает лимит ${max} байт." }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    fun request(urlText: String, maxBytes: Int = MAX_RESPONSE_BYTES): Pair<Int, String> {
        var url = validateHttps(urlText)
        repeat(4) { redirects ->
            val connection = open(url)
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    require(redirects < 3) { "Слишком много перенаправлений." }
                    val location = connection.getHeaderField("Location") ?: error("Перенаправление без Location.")
                    url = validateHttps(URL(url, location).toString())
                } else {
                    val bytes = readBounded(connection, maxBytes)
                    return status to String(bytes, Charsets.UTF_8)
                }
            } finally { connection.disconnect() }
        }
        error("Не удалось завершить запрос.")
    }
}

class AndroidBrowserTool(private val context: Context) : AssistantTool {
    override val descriptor = AssistantToolDescriptor("network.browser", "Open a validated HTTPS URL in the user's browser.", ActionRisk.REQUIRES_CONFIRMATION)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val raw = arguments["url"] ?: return ToolExecutionResult(false, "Не указан URL.")
        return try {
            val url = SafeNetwork.validateHttps(raw)
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            this.context.startActivity(intent)
            ToolExecutionResult(true, "Открыт браузер. Дальнейшее взаимодействие выполняется пользователем.")
        } catch (e: Exception) { ToolExecutionResult(false, "Не удалось открыть URL: ${e.message}") }
    }
}

class AndroidHttpRequestTool : AssistantTool {
    override val descriptor = AssistantToolDescriptor("network.http_get", "Perform a bounded HTTPS GET request and return response text.", ActionRisk.REQUIRES_CONFIRMATION)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val url = arguments["url"] ?: error("Не указан URL.")
        val (status, body) = SafeNetwork.request(url)
        ToolExecutionResult(status in 200..299, "HTTP $status\n${body.take(20_000)}")
    } catch (e: Exception) { ToolExecutionResult(false, "HTTP-запрос не выполнен: ${e.message ?: e.javaClass.simpleName}") }
}

class AndroidApiConnectorTool : AssistantTool {
    override val descriptor = AssistantToolDescriptor("network.api_get", "Call a public HTTPS JSON API using GET.", ActionRisk.REQUIRES_CONFIRMATION)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val url = arguments["url"] ?: error("Не указан URL.")
        val (status, body) = SafeNetwork.request(url, 512 * 1024)
        require(body.trimStart().startsWith("{") || body.trimStart().startsWith("[")) { "Ответ не похож на JSON." }
        ToolExecutionResult(status in 200..299, "API HTTP $status\n$body")
    } catch (e: Exception) { ToolExecutionResult(false, "API-запрос не выполнен: ${e.message ?: e.javaClass.simpleName}") }
}

class AndroidDownloadTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor("network.download", "Download a public HTTPS resource into app-private storage with a 10 MiB cap.", ActionRisk.REQUIRES_CONFIRMATION)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val url = arguments["url"] ?: error("Не указан URL.")
        val validated = SafeNetwork.validateHttps(url)
        val connection = SafeNetwork.open(validated)
        val bytes = try {
            val status = connection.responseCode
            require(status in 200..299) { "Сервер вернул HTTP $status." }
            val declared = connection.contentLengthLong
            require(declared < 0 || declared <= SafeNetwork.MAX_DOWNLOAD_BYTES) { "Файл больше 10 МиБ." }
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= SafeNetwork.MAX_DOWNLOAD_BYTES) { "Файл больше 10 МиБ." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally { connection.disconnect() }
        val dir = File(app.filesDir, "downloads").apply { mkdirs() }
        val file = File(dir, "download-${UUID.randomUUID()}.bin")
        file.writeBytes(bytes)
        ToolExecutionResult(true, "Загрузка завершена: ${file.name}, ${file.length()} байт. Файл сохранён во внутренней папке приложения; путь: ${file.absolutePath}")
    } catch (e: Exception) { ToolExecutionResult(false, "Загрузка не выполнена: ${e.message ?: e.javaClass.simpleName}") }
}

class AndroidUploadTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor("network.upload", "Upload the user-selected document to an explicit HTTPS endpoint using multipart POST.", ActionRisk.DESTRUCTIVE)

    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val rawUri = app.getSharedPreferences("virus_selected_document", Context.MODE_PRIVATE).getString("uri", null)
            ?: error("Сначала выбери файл для отправки. Подтверждать нечего.")
        val uri = Uri.parse(rawUri)
        val bytes = app.contentResolver.openInputStream(uri)?.use {
            ApprovalResourceFingerprint.readBounded(it, SafeNetwork.MAX_DOWNLOAD_BYTES)
        } ?: error("Не удалось прочитать выбранный файл для подтверждения.")
        val name = (uri.lastPathSegment?.substringAfterLast('/') ?: "upload.bin")
            .filter { it.isLetterOrDigit() || it in "._-" }.take(100).ifBlank { "upload.bin" }
        return arguments + mapOf(
            "__virus_resource_uri" to rawUri,
            "__virus_resource_name" to name,
            "__virus_resource_size" to bytes.size.toString(),
            "__virus_resource_sha256" to ApprovalResourceFingerprint.sha256(bytes)
        )
    }

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        if (!context.explicitlyConfirmed) return ToolExecutionResult(false, "Загрузка файла отменена: требуется отдельное подтверждение.")
        val allowedKeys = setOf("url", "__virus_resource_uri", "__virus_resource_name", "__virus_resource_size", "__virus_resource_sha256")
        if (arguments.keys.any { it !in allowedKeys }) {
            return ToolExecutionResult(false, "Переданы неизвестные параметры загрузки файла.")
        }
        return try {
            val endpoint = SafeNetwork.validateHttps(arguments["url"] ?: error("Не указан URL."))
            val rawUri = arguments["__virus_resource_uri"] ?: error("Не зафиксирован файл для подтверждения. Повтори запрос.")
            val expectedHash = arguments["__virus_resource_sha256"] ?: error("Не зафиксирована контрольная сумма файла. Повтори запрос.")
            val selectedUri = app.getSharedPreferences("virus_selected_document", Context.MODE_PRIVATE).getString("uri", null)
            require(selectedUri == rawUri) { "Выбранный файл изменился после подтверждения. Ничего не отправлено; повтори запрос." }
            val uri = Uri.parse(rawUri)
            val mime = app.contentResolver.getType(uri) ?: "application/octet-stream"
            val name = arguments["__virus_resource_name"] ?: error("Не зафиксировано имя файла. Повтори запрос.")
            val bytes = app.contentResolver.openInputStream(uri)?.use { input ->
                ApprovalResourceFingerprint.readBounded(input, SafeNetwork.MAX_DOWNLOAD_BYTES)
            } ?: error("Не удалось прочитать выбранный файл.")
            require(ApprovalResourceFingerprint.sha256(bytes) == expectedHash) {
                "Содержимое файла изменилось после подтверждения. Ничего не отправлено; повтори запрос."
            }
            val boundary = "VIRUS-${UUID.randomUUID()}"
            val connection = SafeNetwork.open(endpoint, "POST").apply {
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            try {
                connection.outputStream.use { out ->
                    out.write("--$boundary\r\n".toByteArray())
                    out.write("Content-Disposition: form-data; name=\"file\"; filename=\"$name\"\r\n".toByteArray())
                    out.write("Content-Type: $mime\r\n\r\n".toByteArray())
                    out.write(bytes)
                    out.write("\r\n--$boundary--\r\n".toByteArray())
                }
                val status = connection.responseCode
                ToolExecutionResult(status in 200..299, "Сервер вернул HTTP $status. Размер отправленного файла: ${bytes.size} байт.")
            } finally { connection.disconnect() }
        } catch (e: Exception) { ToolExecutionResult(false, "Отправка файла не выполнена: ${e.message ?: e.javaClass.simpleName}") }
    }
}

class AndroidWifiTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "network.wifi",
        "Read Wi-Fi radio and active connection state, or open Android Wi-Fi settings. Android controls Wi-Fi toggles on modern versions.",
        ActionRisk.SAFE
    )

    override fun requiresApproval(arguments: Map<String, String>) =
        arguments["action"]?.equals("open", true) == true

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            if (arguments["action"]?.lowercase() == "open") {
                app.startActivity(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(true, "Открыты настройки Wi-Fi Android. Подключение и включение сети выполняются пользователем.")
            }
            val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
            val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
            val radio = when (wifi.wifiState) {
                android.net.wifi.WifiManager.WIFI_STATE_ENABLED -> "включён"
                android.net.wifi.WifiManager.WIFI_STATE_DISABLED -> "выключен"
                android.net.wifi.WifiManager.WIFI_STATE_ENABLING -> "включается"
                android.net.wifi.WifiManager.WIFI_STATE_DISABLING -> "выключается"
                else -> "неизвестно"
            }
            val active = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            ToolExecutionResult(true, "Wi-Fi-модуль: $radio.\nАктивное подключение использует Wi-Fi: $active.\nПроверка не читает SSID или BSSID и не меняет состояние сети.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось проверить Wi-Fi: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidNetworkDiagnosticsTool(private val context: Context) : AssistantTool {
    override val descriptor = AssistantToolDescriptor("network.diagnostics", "Report Android connectivity transports and validated internet capability.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            val manager = this.context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            if (network == null) return ToolExecutionResult(true, "Активная сеть отсутствует.")
            val caps = manager.getNetworkCapabilities(network)
                ?: return ToolExecutionResult(true, "Свойства активной сети недоступны.")
            val transports = buildList {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("Wi-Fi")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("мобильная сеть")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("Ethernet")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("Bluetooth")
            }
            ToolExecutionResult(true, "Транспорт: ${transports.joinToString().ifBlank { "не определён" }}\nИнтернет: ${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)}\nПроверен системой: ${caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)}")
        } catch (e: Exception) { ToolExecutionResult(false, "Диагностика сети не удалась: ${e.message}") }
    }
}

object AndroidNetworkToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidBrowserTool(context))
        registry.register(AndroidHttpRequestTool())
        registry.register(AndroidApiConnectorTool())
        registry.register(AndroidDownloadTool(context))
        registry.register(AndroidUploadTool(context))
        registry.register(AndroidNetworkDiagnosticsTool(context))
        registry.register(AndroidWifiTool(context))
    }
}
