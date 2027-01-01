package com.rimermike.virus.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import com.rimermike.virus.MainActivity
import com.rimermike.virus.VirusApplication
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URL
import java.util.Locale
import java.security.MessageDigest
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import java.util.zip.ZipInputStream

/**
 * Explicitly user-started, offline wake-word and command recognizer.
 * Audio is processed locally by Vosk; only recognized command text is passed
 * to the configured VIRUS assistant provider.
 */
class VoskWakeWordService : Service(), RecognitionListener {
    private val worker = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speechService: SpeechService? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var awaitingCommand = false
    @Volatile private var processingCommand = false
    @Volatile private var stopped = false
    private var wakeWord = DEFAULT_WAKE_WORD
    private var commandTimeout: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val languageResult = tts?.setLanguage(Locale("ru"))
                ttsReady = languageResult != TextToSpeech.LANG_MISSING_DATA &&
                    languageResult != TextToSpeech.LANG_NOT_SUPPORTED
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) = resumeListeningAfterCommand()
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = resumeListeningAfterCommand()
                    override fun onError(utteranceId: String?, errorCode: Int) = resumeListeningAfterCommand()
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification("Подготавливаю локальное распознавание…")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            updateNotification("Нет разрешения на микрофон. Открой VIRUS и выдай разрешение.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            updateNotification("Разреши уведомления VIRUS, чтобы видеть состояние микрофона.")
            stopSelf()
            return START_NOT_STICKY
        }
        if (speechService == null && !processingCommand) {
            wakeWord = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
                .getString(KEY_WAKE_WORD, DEFAULT_WAKE_WORD)
                ?.trim()
                ?.takeIf { it.isNotBlank() } ?: DEFAULT_WAKE_WORD
            worker.execute { initializeOfflineRecognizer() }
        }
        return START_NOT_STICKY
    }

    private fun initializeOfflineRecognizer() {
        try {
            updateNotification("Проверяю локальную русскую модель…")
            val path = ensureRussianModel()
            if (stopped) return
            val loadedModel = Model(path.absolutePath)
            val loadedRecognizer = Recognizer(loadedModel, SAMPLE_RATE)
            val service = SpeechService(loadedRecognizer, SAMPLE_RATE)
            model = loadedModel
            recognizer = loadedRecognizer
            speechService = service
            service.startListening(this)
            updateNotification("Слушаю локально. Ключевое слово: «$wakeWord».")
        } catch (error: Exception) {
            updateNotification("Не удалось запустить Vosk: ${error.message ?: error.javaClass.simpleName}")
            stopSelf()
        }
    }

    private fun ensureRussianModel(): File {
        val root = File(filesDir, "vosk")
        val target = File(root, MODEL_DIRECTORY)
        if (File(target, "am/final.mdl").isFile && File(target, "conf/model.conf").isFile) return target
        root.mkdirs()
        val archive = File(cacheDir, "vosk-russian-small.zip")
        val temporary = File(root, "model-installing")
        temporary.deleteRecursively()
        temporary.mkdirs()
        val connection = (URL(MODEL_URL).openConnection() as HttpsURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            requestMethod = "GET"
        }
        try {
            connection.connect()
            require(connection.url.protocol.equals("https", true)) { "Загрузка модели перенаправлена на небезопасное соединение." }
            require(connection.responseCode == 200) { "Сервер модели вернул HTTP ${connection.responseCode}." }
            require(connection.contentLengthLong in 1..MAX_ARCHIVE_BYTES) {
                "Размер архива модели неизвестен или превышает допустимый предел."
            }
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(archive)).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_ARCHIVE_BYTES) { "Архив модели слишком большой." }
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    require(total == connection.contentLengthLong) { "Загрузка архива модели завершилась не полностью." }
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            require(actualHash.equals(MODEL_SHA256, true)) { "Контрольная сумма русской модели Vosk не совпала. Архив удалён." }
        } catch (error: Exception) {
            archive.delete()
            throw error
        } finally {
            connection.disconnect()
        }

        var expandedBytes = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val normalized = entry.name.replace('\\', '/')
                val segments = normalized.split('/').filter { it.isNotBlank() }
                require(segments.isNotEmpty() && segments.first() == MODEL_ARCHIVE_ROOT) {
                    "Неожиданная структура архива русской модели."
                }
                require(segments.none { it == "." || it == ".." }) { "Недопустимый путь внутри архива модели." }
                val relative = segments.drop(1).joinToString(File.separator)
                if (relative.isNotEmpty()) {
                    val outputFile = File(temporary, relative)
                    require(outputFile.canonicalPath.startsWith(temporary.canonicalPath + File.separator)) {
                        "Путь распаковки вышел за пределы каталога модели."
                    }
                    if (entry.isDirectory) {
                        outputFile.mkdirs()
                    } else {
                        outputFile.parentFile?.mkdirs()
                        FileOutputStream(outputFile).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = zip.read(buffer)
                                if (count < 0) break
                                expandedBytes += count
                                require(expandedBytes <= MAX_EXPANDED_BYTES) { "Распакованная модель слишком большая." }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                }
                zip.closeEntry()
            }
        }
        require(File(temporary, "am/final.mdl").isFile && File(temporary, "conf/model.conf").isFile) {
            "Архив не содержит обязательные файлы Vosk."
        }
        target.deleteRecursively()
        require(temporary.renameTo(target)) { "Не удалось установить локальную модель Vosk." }
        archive.delete()
        return target
    }

    override fun onResult(hypothesis: String?) {
        if (stopped || processingCommand || hypothesis.isNullOrBlank()) return
        val recognized = runCatching { JSONObject(hypothesis).optString("text").trim() }.getOrDefault("")
        if (recognized.isBlank()) return

        if (awaitingCommand) {
            awaitingCommand = false
            commandTimeout?.let(mainHandler::removeCallbacks)
            commandTimeout = null
            processRecognizedCommand(recognized)
            return
        }

        val pattern = Regex(
            "(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(wakeWord) + "(?![\\p{L}\\p{N}])"
        )
        val match = pattern.find(recognized) ?: return
        val command = recognized.substring(match.range.last + 1)
            .trim()
            .trimStart(',', '.', '!', '?', ':', ';', '-')
            .trim()
        if (command.isNotBlank()) {
            processRecognizedCommand(command)
        } else {
            awaitingCommand = true
            updateNotification("Ключевое слово услышано. Скажи команду…")
            val timeout = Runnable {
                if (awaitingCommand) {
                    awaitingCommand = false
                    updateNotification("Слушаю локально. Ключевое слово: «$wakeWord».")
                }
            }
            commandTimeout = timeout
            mainHandler.postDelayed(timeout, COMMAND_WAIT_MS)
        }
    }

    private fun processRecognizedCommand(command: String) {
        if (command.isBlank() || processingCommand) return
        processingCommand = true
        awaitingCommand = false
        commandTimeout?.let(mainHandler::removeCallbacks)
        commandTimeout = null
        // Pause microphone capture while the assistant works and speaks, preventing
        // the microphone from transcribing VIRUS's own TTS response as a new command.
        runCatching { speechService?.stop() }
        updateNotification("Распознал команду локально. VIRUS обрабатывает её…")
        worker.execute {
            val response = try {
                (application as VirusApplication).processVoiceCommand(command)
            } catch (error: Exception) {
                "Не удалось обработать голосовую команду: ${error.message ?: error.javaClass.simpleName}"
            }
            updateNotification("Команда распознана локально. VIRUS готовит ответ…")
            if (ttsReady && tts != null) {
                val result = tts?.speak(response.take(MAX_SPOKEN_CHARS), TextToSpeech.QUEUE_FLUSH, null, "virus-voice-result")
                if (result == TextToSpeech.ERROR) resumeListeningAfterCommand()
            } else {
                resumeListeningAfterCommand()
            }
        }
    }

    private fun resumeListeningAfterCommand() {
        mainHandler.post {
            if (stopped) return@post
            processingCommand = false
            try {
                speechService?.startListening(this)
                val approvalPending = runCatching {
                    (application as VirusApplication).pendingVoiceApproval() != null
                }.getOrDefault(false)
                updateNotification(
                    if (approvalPending) "Слушаю локально. Есть действие, ожидающее подтверждения в VIRUS."
                    else "Слушаю локально. Ключевое слово: «$wakeWord»."
                )
            } catch (error: Exception) {
                updateNotification("Не удалось возобновить микрофон: ${error.message ?: error.javaClass.simpleName}")
                stopSelf()
            }
        }
    }

    override fun onPartialResult(hypothesis: String?) = Unit
    override fun onFinalResult(hypothesis: String?) = Unit

    override fun onError(exception: Exception?) {
        updateNotification("Ошибка микрофона/Vosk: ${exception?.message ?: "неизвестная ошибка"}")
        stopSelf()
    }

    override fun onTimeout() {
        if (awaitingCommand) {
            awaitingCommand = false
            updateNotification("Слушаю локально. Ключевое слово: «$wakeWord».")
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VIRUS — голосовая активация",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Постоянное уведомление, пока VIRUS локально слушает ключевое слово."
                setShowBadge(false)
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VoskWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("VIRUS слушает локально")
                .setContentText(status)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "Остановить",
                    stopIntent
                ).build())
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("VIRUS слушает локально")
                .setContentText(status)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_pause, "Остановить", stopIntent)
                .build()
        }
    }

    private fun updateNotification(status: String) {
        if (stopped) return
        mainHandler.post {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, buildNotification(status))
        }
    }

    override fun onDestroy() {
        stopped = true
        commandTimeout?.let(mainHandler::removeCallbacks)
        runCatching { speechService?.cancel() }
        runCatching { speechService?.shutdown() }
        runCatching { recognizer?.close() }
        runCatching { model?.close() }
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.rimermike.virus.action.START_WAKE_WORD"
        const val ACTION_STOP = "com.rimermike.virus.action.STOP_WAKE_WORD"
        const val PREFERENCES = "virus_voice"
        const val KEY_WAKE_WORD = "wake_word"
        const val DEFAULT_WAKE_WORD = "Вирус"
        private const val CHANNEL_ID = "virus_wake_word"
        private const val NOTIFICATION_ID = 2307
        private const val MODEL_URL = "https://huggingface.co/rhasspy/vosk-models/resolve/e7ac2109d134b5f2404ba95389b2fb51916d4cab/ru/vosk-model-small-ru-0.22.zip"
        private const val MODEL_SHA256 = "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4"
        private const val MODEL_ARCHIVE_ROOT = "vosk-model-small-ru-0.22"
        private const val MODEL_DIRECTORY = "vosk-model-small-ru-0.22"
        private const val SAMPLE_RATE = 16_000.0f
        private const val MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L
        private const val MAX_EXPANDED_BYTES = 200L * 1024L * 1024L
        private const val COMMAND_WAIT_MS = 8_000L
        private const val MAX_SPOKEN_CHARS = 1_500
    }
}
