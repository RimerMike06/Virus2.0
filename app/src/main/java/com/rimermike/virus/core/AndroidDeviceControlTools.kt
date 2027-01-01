package com.rimermike.virus.core

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import java.util.Locale

class AndroidVolumeTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor("android.volume", "Read or set Android audio stream volume from 0 to 100 percent.", ActionRisk.SAFE)
    override fun requiresApproval(arguments: Map<String, String>) = arguments["action"]?.equals("set", true) == true

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val stream = when (arguments["stream"]?.lowercase(Locale.ROOT)) {
                "ring", "ringer", "звонок", "звонка" -> AudioManager.STREAM_RING
                "alarm", "будильник" -> AudioManager.STREAM_ALARM
                "notification", "уведомления", "уведомление" -> AudioManager.STREAM_NOTIFICATION
                "system", "система" -> AudioManager.STREAM_SYSTEM
                else -> AudioManager.STREAM_MUSIC
            }
            val name = when (stream) {
                AudioManager.STREAM_RING -> "звонок"
                AudioManager.STREAM_ALARM -> "будильник"
                AudioManager.STREAM_NOTIFICATION -> "уведомления"
                AudioManager.STREAM_SYSTEM -> "системные звуки"
                else -> "медиа"
            }
            val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
            if (arguments["action"]?.lowercase(Locale.ROOT) == "set") {
                val percent = arguments["level"]?.toIntOrNull()
                    ?: return ToolExecutionResult(false, "Укажи громкость в процентах от 0 до 100.")
                if (percent !in 0..100) return ToolExecutionResult(false, "Громкость должна быть от 0 до 100%.")
                val target = (percent * max / 100.0).toInt().coerceIn(0, max)
                audio.setStreamVolume(stream, target, 0)
                val actual = audio.getStreamVolume(stream) * 100 / max
                ToolExecutionResult(true, "Громкость «$name» установлена: $actual% (уровень ${audio.getStreamVolume(stream)} из $max).")
            } else {
                val current = audio.getStreamVolume(stream)
                ToolExecutionResult(true, "Громкость «$name»: ${current * 100 / max}% (уровень $current из $max).")
            }
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось изменить громкость: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidBrightnessTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor("android.brightness", "Read or set global screen brightness from 0 to 100 percent; Android may require Modify System Settings access.", ActionRisk.SAFE)
    override fun requiresApproval(arguments: Map<String, String>) = arguments["action"]?.equals("set", true) == true

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            if (arguments["action"]?.lowercase(Locale.ROOT) != "set") {
                val value = Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                return ToolExecutionResult(true, "Текущая системная яркость: ${value * 100 / 255}%.")
            }
            val percent = arguments["level"]?.toIntOrNull()
                ?: return ToolExecutionResult(false, "Укажи яркость в процентах от 0 до 100.")
            if (percent !in 0..100) return ToolExecutionResult(false, "Яркость должна быть от 0 до 100%.")
            if (!Settings.System.canWrite(app)) {
                app.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(false, "Android открыл разрешение «Изменение системных настроек». Разреши его для VIRUS и повтори команду.")
            }
            val raw = (percent * 255 / 100.0).toInt().coerceIn(0, 255)
            Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val saved = Settings.System.putInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
            if (!saved) ToolExecutionResult(false, "Android не сохранил значение яркости.")
            else ToolExecutionResult(true, "Системная яркость установлена: $percent%.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось изменить яркость: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidSoundModeTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor("android.sound_mode", "Read or set Android ringer mode: normal, vibrate or silent.", ActionRisk.SAFE)
    override fun requiresApproval(arguments: Map<String, String>) = !arguments["mode"].isNullOrBlank()

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val requested = arguments["mode"]?.lowercase(Locale.ROOT)
            if (requested.isNullOrBlank()) {
                val current = when (audio.ringerMode) {
                    AudioManager.RINGER_MODE_NORMAL -> "обычный"
                    AudioManager.RINGER_MODE_VIBRATE -> "вибрация"
                    AudioManager.RINGER_MODE_SILENT -> "беззвучный"
                    else -> "неизвестный"
                }
                return ToolExecutionResult(true, "Текущий режим звонка: $current.")
            }
            val mode = when (requested) {
                "normal", "обычный", "звук" -> AudioManager.RINGER_MODE_NORMAL
                "vibrate", "вибрация", "вибро" -> AudioManager.RINGER_MODE_VIBRATE
                "silent", "беззвучный", "без звука" -> AudioManager.RINGER_MODE_SILENT
                else -> return ToolExecutionResult(false, "Поддерживаются режимы: обычный, вибрация, беззвучный.")
            }
            val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mode == AudioManager.RINGER_MODE_SILENT && !notificationManager.isNotificationPolicyAccessGranted) {
                app.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(false, "Android открыл доступ к управлению режимом «Не беспокоить». Предоставь VIRUS доступ и повтори команду.")
            }
            audio.ringerMode = mode
            ToolExecutionResult(true, "Режим звонка изменён: $requested.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось изменить режим звука: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

object AndroidDeviceControlToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidVolumeTool(context))
        registry.register(AndroidBrightnessTool(context))
        registry.register(AndroidSoundModeTool(context))
    }
}
