package com.rimermike.virus.core

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.content.pm.PackageManager
import android.net.Uri
import java.util.Locale

abstract class AndroidManagementTool(protected val app: Context) : AssistantTool {
    protected fun failed(label: String, error: Exception) =
        ToolExecutionResult(false, "$label: ${error.message ?: error.javaClass.simpleName}")
}

/** Lists only launchable apps visible through Android package-visibility rules. */
class AndroidAppListTool(context: Context) : AndroidManagementTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor(
        "android.app_list",
        "List installed applications that expose a launcher activity; does not inspect private app data.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = app.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo }
            .distinctBy { it.packageName }
            .sortedBy { it.loadLabel(app.packageManager).toString().lowercase(Locale.ROOT) }
        if (apps.isEmpty()) return ToolExecutionResult(true, "Не найдено приложений с доступной точкой запуска.")
        val lines = apps.take(100).map {
            "${it.loadLabel(app.packageManager)} — ${it.packageName}"
        }
        ToolExecutionResult(true, "Доступные приложения: ${apps.size}\n" +
            lines.joinToString("\n") +
            if (apps.size > 100) "\n…показаны первые 100" else "")
        } catch (e: Exception) { failed("Не удалось получить список приложений", e) }
    }
}

/** Launches an explicitly named launcher app; it never installs, disables or removes packages. */
class AndroidAppLaunchTool(context: Context) : AndroidManagementTool(context.applicationContext) {
    private fun resolvePackage(target: String): String? {
        if (target.isBlank()) return null
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).firstOrNull { info ->
            info.activityInfo.packageName.equals(target, true) ||
                info.loadLabel(pm).toString().equals(target, true)
        }?.activityInfo?.packageName
    }

    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val target = arguments["app"]?.trim().orEmpty()
        val packageName = resolvePackage(target)
            ?: error("Не найдено приложение для запуска: $target")
        return arguments + mapOf(
            "__virus_package_name" to packageName,
            "__virus_resource_name" to "$target ($packageName)",
            "__virus_resource_source" to "установленное приложение Android"
        )
    }

    override val descriptor = AssistantToolDescriptor(
        "android.app_launch",
        "Launch an installed app by its visible name or package name.",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        return try {
        val target = arguments["app"]?.trim().orEmpty()
        if (target.isBlank()) return ToolExecutionResult(false, "Укажи название приложения или package name.")
        val expectedPackage = arguments["__virus_package_name"]
            ?: return ToolExecutionResult(false, "Пакет приложения не был зафиксирован при подтверждении.")
        val packageName = resolvePackage(target)
            ?: return ToolExecutionResult(false, "Приложение больше недоступно: $target")
        if (packageName != expectedPackage) {
            return ToolExecutionResult(false, "Соответствие названия приложения изменилось после подтверждения. Ничего не запущено; повтори запрос.")
        }
        val pm = app.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName)
            ?: return ToolExecutionResult(false, "У приложения нет доступной точки запуска.")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        app.startActivity(launchIntent)
        ToolExecutionResult(true, "Команда запуска передана Android: $target ($packageName).")
        } catch (e: Exception) { failed("Не удалось запустить приложение", e) }
    }
}

/** Opens only a fixed allowlist of Android settings screens. */
class AndroidSettingsTool(context: Context) : AndroidManagementTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor(
        "android.settings",
        "Open a supported Android settings screen (Wi-Fi, Bluetooth, display, sound, battery or app settings).",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val key = arguments["section"]?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val action = when (key) {
            "wifi", "wi-fi", "вайфай", "wi fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth", "блютуз" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display", "экран", "дисплей" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "звук" -> Settings.ACTION_SOUND_SETTINGS
            "battery", "батарея", "аккумулятор" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps", "приложения" -> Settings.ACTION_APPLICATION_SETTINGS
            else -> return ToolExecutionResult(false, "Раздел настроек не поддерживается. Доступно: Wi-Fi, Bluetooth, экран, звук, батарея, приложения.")
        }
        return try {
            app.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "Открыт раздел настроек Android: $key.")
        } catch (e: Exception) { failed("Не удалось открыть настройки", e) }
    }
}

object AndroidManagementToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidAppListTool(context))
        registry.register(AndroidAppLaunchTool(context))
        registry.register(AndroidSettingsTool(context))
    }
}
