package com.rimermike.virus.core

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import java.util.Locale

class AndroidNotificationTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.notifications",
        "Read VIRUS notification permission state or open Android notification settings for a selected installed app.",
        ActionRisk.SAFE
    )

    override fun requiresApproval(arguments: Map<String, String>) =
        arguments["action"]?.equals("open", true) == true

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val action = arguments["action"]?.lowercase(Locale.ROOT) ?: "get"
        return try {
            val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            when (action) {
                "get", "status" -> ToolExecutionResult(
                    true,
                    "Уведомления VIRUS: ${if (manager.areNotificationsEnabled()) "разрешены" else "заблокированы"}. Состояние получено через NotificationManager.areNotificationsEnabled()."
                )
                "open" -> {
                    val packageName = arguments["package"]?.trim().takeUnless { it.isNullOrBlank() } ?: app.packageName
                    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    app.startActivity(intent)
                    ToolExecutionResult(true, "Открыты системные настройки уведомлений для $packageName. Изменить разрешение можно вручную в Android.")
                }
                else -> ToolExecutionResult(false, "Поддерживаются действия get и open.")
            }
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось получить или открыть настройки уведомлений: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidDoNotDisturbTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.dnd",
        "Read or set Android Do Not Disturb interruption filter. Setting it requires user-granted notification policy access.",
        ActionRisk.SAFE
    )

    override fun requiresApproval(arguments: Map<String, String>) =
        !arguments["mode"].isNullOrBlank() &&
            !arguments["mode"].equals("get", true) &&
            !arguments["mode"].equals("status", true)

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
            val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val requested = arguments["mode"]?.trim()?.lowercase(Locale.ROOT)
            if (requested.isNullOrBlank() || requested == "get" || requested == "status") {
                val current = when (manager.currentInterruptionFilter) {
                    NotificationManager.INTERRUPTION_FILTER_ALL -> "все уведомления"
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "только приоритетные"
                    NotificationManager.INTERRUPTION_FILTER_NONE -> "полная тишина"
                    NotificationManager.INTERRUPTION_FILTER_ALARMS -> "только будильники"
                    NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> "неизвестно"
                    else -> "неизвестно"
                }
                return ToolExecutionResult(true, "Режим «Не беспокоить»: $current.")
            }
            val filter = when (requested) {
                "off", "выкл", "выключить", "all", "все" -> NotificationManager.INTERRUPTION_FILTER_ALL
                "priority", "приоритет", "приоритетные" -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
                "none", "полная тишина", "все отключить" -> NotificationManager.INTERRUPTION_FILTER_NONE
                "alarms", "будильники", "только будильники" -> NotificationManager.INTERRUPTION_FILTER_ALARMS
                else -> return ToolExecutionResult(false, "Режим не распознан. Доступно: выкл, приоритетные, только будильники, полная тишина.")
            }
            if (!manager.isNotificationPolicyAccessGranted) {
                app.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(false, "Android открыл специальный доступ «Не беспокоить». Разреши его для VIRUS и повтори команду.")
            }
            manager.setInterruptionFilter(filter)
            val label = when (filter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> "все уведомления"
                NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "только приоритетные"
                NotificationManager.INTERRUPTION_FILTER_NONE -> "полная тишина"
                NotificationManager.INTERRUPTION_FILTER_ALARMS -> "только будильники"
                else -> "неизвестно"
            }
            ToolExecutionResult(true, "Режим «Не беспокоить» установлен: $label.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось изменить режим «Не беспокоить»: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
