package com.rimermike.virus.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Extended package-management actions. Android remains responsible for install/uninstall confirmation. */
class AndroidAppInfoTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.app_info",
        "Show public package metadata and requested runtime permissions for an installed launcher app.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val target = arguments["app"]?.trim().orEmpty()
        if (target.isBlank()) return ToolExecutionResult(false, "Укажи название приложения или package name.")
        return try {
            val pm = app.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val match = pm.queryIntentActivities(launcher, 0).firstOrNull {
                it.activityInfo.packageName.equals(target, true) ||
                    it.loadLabel(pm).toString().equals(target, true)
            } ?: return ToolExecutionResult(false, "Не найдено доступное приложение: $target")
            val packageName = match.activityInfo.packageName
            val info = pm.getPackageInfo(packageName, PackageManagerFlags.GET_PERMISSIONS)
            val label = match.loadLabel(pm).toString()
            val permissions = info.requestedPermissions.orEmpty()
            val flags = info.requestedPermissionsFlags.orEmpty()
            val permissionLines = permissions.take(30).mapIndexed { index, permission ->
                val granted = index < flags.size &&
                    (flags[index] and android.content.pm.PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0
                "• $permission — " + if (granted) "предоставлено" else "не предоставлено/не runtime"
            }
            val version = info.versionName ?: "не указана"
            val installTime = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(info.firstInstallTime))
            val updateTime = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(info.lastUpdateTime))
            ToolExecutionResult(true, buildString {
                append("Приложение: $label\nПакет: $packageName\nВерсия: $version")
                append("\nУстановлено: $installTime\nОбновлено: $updateTime")
                append("\nЗапрошенные разрешения: ${permissions.size}")
                if (permissionLines.isNotEmpty()) append("\n").append(permissionLines.joinToString("\n"))
                if (permissions.size > 30) append("\n…показаны первые 30")
            })
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось получить сведения о приложении: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private object PackageManagerFlags {
        const val GET_PERMISSIONS = 0x00001000
    }
}

class AndroidAppDetailsTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.app_details",
        "Open Android's system app-details screen where the user can inspect permissions, storage and notifications.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val packageName = resolvePackage(arguments["app"]?.trim().orEmpty())
            ?: return ToolExecutionResult(false, "Не найдено доступное приложение. Укажи его название или package name.")
        return try {
            app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "Открыты системные сведения о приложении $packageName. Разрешения можно изменить вручную на экране Android.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось открыть сведения о приложении: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    internal fun resolvePackage(target: String): String? {
        if (target.isBlank()) return null
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).firstOrNull {
            it.activityInfo.packageName.equals(target, true) ||
                it.loadLabel(pm).toString().equals(target, true)
        }?.activityInfo?.packageName
    }
}

class AndroidAppUninstallTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.app_uninstall",
        "Request uninstall of an installed launcher app. Android always displays its own confirmation; this tool cannot silently remove apps.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val target = arguments["app"]?.trim().orEmpty()
        if (target.isBlank()) return ToolExecutionResult(false, "Укажи приложение для удаления.")
        return try {
            val pm = app.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val match = pm.queryIntentActivities(launcher, 0).firstOrNull {
                it.activityInfo.packageName.equals(target, true) ||
                    it.loadLabel(pm).toString().equals(target, true)
            } ?: return ToolExecutionResult(false, "Не найдено доступное приложение: $target")
            val packageName = match.activityInfo.packageName
            if (packageName == app.packageName) {
                return ToolExecutionResult(false, "VIRUS не может инициировать удаление самого себя.")
            }
            app.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ToolExecutionResult(true, "Android открыл системное подтверждение удаления $packageName. Приложение будет удалено только если ты подтвердишь действие в системном окне.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось открыть удаление приложения: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

class AndroidAppInstallTool(context: Context) : AssistantTool {
    private val app = context.applicationContext
    override val descriptor = AssistantToolDescriptor(
        "android.app_install",
        "Open Android's package installer for a user-selected APK content URI. Android handles source permission and final confirmation.",
        ActionRisk.SAFE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val raw = arguments["uri"]?.trim().orEmpty()
        val uri = runCatching { Uri.parse(raw) }.getOrNull()
            ?: return ToolExecutionResult(false, "Не удалось прочитать URI APK.")
        if (uri.scheme != "content") return ToolExecutionResult(false, "Для установки нужен APK, выбранный через системный выбор файла (content URI).")
        return try {
            if (android.os.Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
                app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(false, "Android открыл настройку установки из этого источника. Разреши её для VIRUS, затем снова выбери APK-файл.")
            }
            app.startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_RETURN_RESULT, true)
            })
            ToolExecutionResult(true, "Открыт системный установщик Android. Если потребуется, разреши установку из этого источника и подтверди установку в системном окне.")
        } catch (e: Exception) {
            ToolExecutionResult(false, "Не удалось открыть установщик Android: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

object AndroidAppManagementToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidAppInfoTool(context))
        registry.register(AndroidAppDetailsTool(context))
        registry.register(AndroidAppUninstallTool(context))
        registry.register(AndroidAppInstallTool(context))
    }
}
