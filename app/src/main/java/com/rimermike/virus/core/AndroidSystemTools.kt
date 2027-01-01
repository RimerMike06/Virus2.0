package com.rimermike.virus.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.app.ActivityManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.StatFs
import java.util.Locale

/** Shared base for read-only Android tools. All tools run with the app's normal UID. */
abstract class AndroidReadOnlyTool(protected val appContext: Context) : AssistantTool {
    protected fun success(title: String, lines: List<String>) =
        ToolExecutionResult(true, (listOf(title) + lines).joinToString("\n"))

    protected fun failure(title: String, error: Exception) =
        ToolExecutionResult(false, "$title: ${error.message ?: error.javaClass.simpleName}")
}

class AndroidBatteryTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.battery", "Read current battery level, status, health, temperature and voltage.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return ToolExecutionResult(false, "Системные данные батареи недоступны.")
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val percent = if (level >= 0) level * 100 / scale else -1
        val status = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "заряжается"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "разряжается"
            BatteryManager.BATTERY_STATUS_FULL -> "полностью заряжена"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "не заряжается"
            else -> "неизвестно"
        }
        val health = when (intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "нормальное"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "перегрев"
            BatteryManager.BATTERY_HEALTH_DEAD -> "неисправна"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "перенапряжение"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "ошибка не уточнена"
            BatteryManager.BATTERY_HEALTH_COLD -> "низкая температура"
            else -> "неизвестно"
        }
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
        val voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        success("Батарея Android", listOf(
            "Заряд: ${if (percent >= 0) "$percent%" else "недоступен"}",
            "Статус: $status",
            "Состояние: $health",
            "Температура: ${if (temp >= 0) String.format(Locale.ROOT, "%.1f °C", temp / 10.0) else "недоступна"}",
            "Напряжение: ${if (voltage >= 0) "$voltage мВ" else "недоступно"}",
            "Источник: ACTION_BATTERY_CHANGED (Android API)"
        ))
    } catch (e: Exception) { failure("Не удалось прочитать батарею", e) }
}

class AndroidMemoryTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.memory", "Read total and available device RAM using ActivityManager.MemoryInfo.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val manager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        fun mb(bytes: Long) = String.format(Locale.ROOT, "%.0f MB", bytes / 1024.0 / 1024.0)
        success("Оперативная память", listOf(
            "Всего RAM: ${mb(info.totalMem)}",
            "Доступно RAM: ${mb(info.availMem)}",
            "Порог низкой памяти: ${mb(info.threshold)}",
            "Система сообщает о низкой памяти: ${info.lowMemory}",
            "Источник: ActivityManager.getMemoryInfo"
        ))
    } catch (e: Exception) { failure("Не удалось получить сведения об ОЗУ", e) }
}

class AndroidStorageTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.storage", "Read total and free space on the primary data volume.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val stat = StatFs(Environment.getDataDirectory().absolutePath)
        val total = stat.totalBytes
        val free = stat.availableBytes
        fun gb(bytes: Long) = String.format(Locale.ROOT, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
        success("Внутреннее хранилище", listOf(
            "Всего: ${gb(total)}",
            "Свободно для приложения/пользователя: ${gb(free)}",
            "Занято: ${gb((total - free).coerceAtLeast(0))}",
            "Источник: StatFs(${Environment.getDataDirectory().absolutePath})"
        ))
    } catch (e: Exception) { failure("Не удалось проверить накопитель", e) }
}

class AndroidCpuTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.cpu", "Read CPU architecture, ABI and available processor count.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        success("Процессор", listOf(
            "Доступное число процессоров: ${Runtime.getRuntime().availableProcessors()}",
            "Поддерживаемые ABI: ${Build.SUPPORTED_ABIS.joinToString()}",
            "Архитектура: ${System.getProperty("os.arch") ?: "недоступна"}",
            "Источник: Android Build и Runtime"
        ))
    } catch (e: Exception) { failure("Не удалось получить сведения о CPU", e) }
}

class AndroidThermalTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.thermal", "Read Android thermal status when supported by the OS.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            ToolExecutionResult(false, "Статус thermal API доступен начиная с Android 10.")
        } else {
            val power = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
            val status = when (power.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "нет ограничений"
                PowerManager.THERMAL_STATUS_LIGHT -> "лёгкое"
                PowerManager.THERMAL_STATUS_MODERATE -> "умеренное"
                PowerManager.THERMAL_STATUS_SEVERE -> "серьёзное"
                PowerManager.THERMAL_STATUS_CRITICAL -> "критическое"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "аварийное"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "система готовится к выключению"
                else -> "неизвестно"
            }
            success("Термальное состояние", listOf("Статус: $status", "Источник: PowerManager.currentThermalStatus"))
        }
    } catch (e: Exception) { failure("Не удалось получить термальное состояние", e) }
}

class AndroidSensorsTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.sensors", "List sensor types and names exposed by Android SensorManager.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val manager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensors = manager.getSensorList(Sensor.TYPE_ALL)
        val lines = sensors.take(80).map { "${it.name} (type=${it.type}, vendor=${it.vendor})" }
        success("Доступные датчики: ${sensors.size}", lines + (if (sensors.size > 80) listOf("…список ограничен 80 датчиками") else emptyList()) + "Источник: SensorManager")
    } catch (e: Exception) { failure("Не удалось получить список датчиков", e) }
}

class AndroidNetworkTool(context: Context) : AndroidReadOnlyTool(context.applicationContext) {
    override val descriptor = AssistantToolDescriptor("android.network", "Read active network transport and connectivity capabilities.", ActionRisk.SAFE)
    override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult = try {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork
        val caps = network?.let { manager.getNetworkCapabilities(it) }
        val transport = when {
            caps == null -> "нет активной сети"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "другой или неизвестный транспорт"
        }
        success("Сетевое подключение", listOf(
            "Транспорт: $transport",
            "Интернет доступен по системной оценке: ${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true}",
            "Сеть проверена системой: ${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true}",
            "Источник: ConnectivityManager"
        ))
    } catch (e: SecurityException) {
        ToolExecutionResult(false, "Нет разрешения на чтение состояния сети. Проверь ACCESS_NETWORK_STATE.")
    } catch (e: Exception) { failure("Не удалось получить состояние сети", e) }
}

/** All currently implemented, read-only Android diagnostics. */
object AndroidToolPack {
    fun registerInto(registry: AssistantToolRegistry, context: Context) {
        registry.register(AndroidBatteryTool(context))
        registry.register(AndroidMemoryTool(context))
        registry.register(AndroidStorageTool(context))
        registry.register(AndroidCpuTool(context))
        registry.register(AndroidThermalTool(context))
        registry.register(AndroidSensorsTool(context))
        registry.register(AndroidNetworkTool(context))
    }
}
