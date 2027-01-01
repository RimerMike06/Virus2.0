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
        "Show public package metadata and requested permissions for an installed launcher app.",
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
            // Report manifest declarations only; requestedPermissionsFlags is not a reliable
            // cross-version source for runtime grant state.
            val permissionLines = permissions.take(30).map { permission -> "• $permission" }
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
    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val target = arguments["app"]?.trim().orEmpty()
        val packageName = resolvePackage(target)
            ?: error("Не найдено доступное приложение для подтверждения: $target")
        return arguments + mapOf(
            "__virus_package_name" to packageName,
            "__virus_resource_name" to "$target ($packageName)",
            "__virus_resource_source" to "установленное приложение Android"
        )
    }

    override val descriptor = AssistantToolDescriptor(
        "android.app_details",
        "Open Android's system app-details screen where the user can inspect permissions, storage and notifications.",
        ActionRisk.REQUIRES_CONFIRMATION
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val target = arguments["app"]?.trim().orEmpty()
        val expectedPackage = arguments["__virus_package_name"]
            ?: return ToolExecutionResult(false, "Пакет приложения не был зафиксирован при подтверждении.")
        val packageName = resolvePackage(target)
            ?: return ToolExecutionResult(false, "Приложение больше недоступно.")
        if (packageName != expectedPackage) {
            return ToolExecutionResult(false, "Соответствие названия приложения изменилось после подтверждения. Ничего не открыто; повтори запрос.")
        }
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

    private fun resolvePackage(target: String): String? {
        if (target.isBlank()) return null
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0).firstOrNull {
            it.activityInfo.packageName.equals(target, true) ||
                it.loadLabel(pm).toString().equals(target, true)
        }?.activityInfo?.packageName
    }

    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val target = arguments["app"]?.trim().orEmpty()
        val packageName = resolvePackage(target)
            ?: error("Не найдено приложение для удаления: $target")
        require(packageName != app.packageName) { "VIRUS не может инициировать удаление самого себя." }
        return arguments + mapOf(
            "__virus_package_name" to packageName,
            "__virus_resource_name" to "$target ($packageName)",
            "__virus_resource_source" to "установленное приложение Android"
        )
    }

    override val descriptor = AssistantToolDescriptor(
        "android.app_uninstall",
        "Request uninstall of an installed launcher app. Android always displays its own confirmation; this tool cannot silently remove apps.",
        ActionRisk.DESTRUCTIVE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val target = arguments["app"]?.trim().orEmpty()
        if (target.isBlank()) return ToolExecutionResult(false, "Укажи приложение для удаления.")
        val expectedPackage = arguments["__virus_package_name"]
            ?: return ToolExecutionResult(false, "Пакет приложения не был зафиксирован при подтверждении.")
        val packageName = resolvePackage(target)
            ?: return ToolExecutionResult(false, "Приложение больше недоступно: $target")
        if (packageName != expectedPackage) {
            return ToolExecutionResult(false, "Соответствие названия приложения изменилось после подтверждения. Ничего не удалено; повтори запрос.")
        }
        return try {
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

    override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> {
        val raw = arguments["uri"]?.trim().orEmpty()
        val source = runCatching { Uri.parse(raw) }.getOrNull()
            ?: error("Не удалось прочитать URI APK.")
        require(source.scheme == "content") {
            "Для установки нужен APK, выбранный через системный выбор файла (content URI)."
        }
        val displayName = app.contentResolver.query(
            source, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else null
        } ?: source.lastPathSegment ?: "selected.apk"
        require(displayName.lowercase(java.util.Locale.ROOT).endsWith(".apk")) {
            "Выбранный документ не имеет расширения .apk."
        }
        val directory = java.io.File(app.cacheDir, ApprovedShareFileProvider.SHARE_DIRECTORY)
        require(directory.exists() || directory.mkdirs()) { "Не удалось подготовить приватное хранилище APK." }
        directory.listFiles()?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 24L * 60L * 60L * 1000L }?.forEach { it.delete() }
        val token = java.util.UUID.randomUUID().toString()
        val pinned = java.io.File(directory, token)
        val size = try {
            app.contentResolver.openInputStream(source)?.use {
                ApprovalResourceFingerprint.copyBounded(it, pinned, 256L * 1024L * 1024L)
            } ?: error("Android не предоставил содержимое выбранного APK.")
        } catch (error: Exception) {
            pinned.delete()
            throw IllegalStateException("Не удалось зафиксировать APK: ${error.message ?: error.javaClass.simpleName}")
        }
        return arguments + mapOf(
            "__virus_resource_path" to pinned.absolutePath,
            "__virus_resource_token" to token,
            "__virus_resource_name" to displayName,
            "__virus_resource_size" to size.toString(),
            "__virus_resource_sha256" to ApprovalResourceFingerprint.sha256(pinned),
            "__virus_resource_source" to "выбранный APK через Android"
        )
    }

    override val descriptor = AssistantToolDescriptor(
        "android.app_install",
        "Open Android's package installer for a user-selected APK content URI. Android handles source permission and final confirmation.",
        ActionRisk.DESTRUCTIVE
    )

    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
        val allowedKeys = setOf(
            "uri", "__virus_resource_path", "__virus_resource_token",
            "__virus_resource_name", "__virus_resource_size",
            "__virus_resource_sha256", "__virus_resource_source"
        )
        if (arguments.keys.any { it !in allowedKeys }) {
            return ToolExecutionResult(false, "Переданы неизвестные параметры установки APK.")
        }
        val path = arguments["__virus_resource_path"]
            ?: return ToolExecutionResult(false, "APK не был зафиксирован при подготовке подтверждения.")
        val token = arguments["__virus_resource_token"]
            ?: return ToolExecutionResult(false, "Не зафиксирован идентификатор APK.")
        val expectedHash = arguments["__virus_resource_sha256"]
            ?: return ToolExecutionResult(false, "Не зафиксирована контрольная сумма APK.")
        val directory = java.io.File(app.cacheDir, ApprovedShareFileProvider.SHARE_DIRECTORY).canonicalFile
        val pinned = java.io.File(path).canonicalFile
        if (pinned.parentFile != directory || pinned.name != token || !pinned.isFile) {
            return ToolExecutionResult(false, "Приватная копия APK отсутствует или имеет неверный путь. Повтори запрос установки.")
        }
        return try {
            require(ApprovalResourceFingerprint.sha256(pinned) == expectedHash) {
                "Приватная копия APK изменилась после подтверждения. Ничего не установлено; повтори запрос."
            }
            val name = arguments["__virus_resource_name"] ?: "selected.apk"
            val uri = Uri.Builder()
                .scheme("content")
                .authority(app.packageName + ".approvedfiles")
                .appendPath(token)
                .appendPath(name)
                .build()
            if (android.os.Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
                app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return ToolExecutionResult(false, "Android открыл настройку установки из этого источника. Разреши её для VIRUS, затем снова подтверди установку APK.")
            }
            app.startActivity(Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                type = "application/vnd.android.package-archive"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_RETURN_RESULT, true)
            })
            ToolExecutionResult(true, "Открыт системный установщик Android с неизменяемой копией APK. Установка произойдёт только после твоего подтверждения в системном окне.")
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
