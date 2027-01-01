package com.rimermike.virus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidToolRoutingTest {
    private class FakeTool(override val descriptor: AssistantToolDescriptor) : AssistantTool {
        var calls = 0
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
            calls++
            return ToolExecutionResult(true, "observed:${descriptor.id}")
        }
    }

    @Test fun batteryAndMemoryRequestExecutesBothReadOnlyTools() {
        val battery = FakeTool(AssistantToolDescriptor("android.battery", "battery", ActionRisk.SAFE))
        val memory = FakeTool(AssistantToolDescriptor("android.memory", "memory", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply {
            register(battery)
            register(memory)
        }

        val result = AgentRuntime(registry)
            .handleExplicitRequest("Получи текущий процент заряда батареи и доступную оперативную память Android.")

        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(1, battery.calls)
        assertEquals(1, memory.calls)
        assertTrue(result.output.orEmpty().contains("observed:android.battery"))
        assertTrue(result.output.orEmpty().contains("observed:android.memory"))
    }

    @Test fun unrelatedTextDoesNotTriggerTools() {
        val battery = FakeTool(AssistantToolDescriptor("android.battery", "battery", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply { register(battery) }

        val result = AgentRuntime(registry).handleExplicitRequest("Расскажи интересный факт.")

        assertEquals(AgentStage.NO_TOOL_REQUEST, result.stage)
        assertEquals(0, battery.calls)
    }

    @Test fun appListRequestRoutesToAppListTool() {
        val appList = FakeTool(AssistantToolDescriptor("android.app_list", "apps", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply { register(appList) }
        val result = AgentRuntime(registry).handleExplicitRequest("Покажи список приложений.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(1, appList.calls)
        assertTrue(result.output.orEmpty().contains("observed:android.app_list"))
    }

    @Test fun explicitAppLaunchPassesRequestedAppName() {
        var received: Map<String, String>? = null
        val launch = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.app_launch", "launch", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "launch-requested")
            }
        }
        val registry = AssistantToolRegistry().apply { register(launch) }
        val result = AgentRuntime(registry).handleExplicitRequest("Открой приложение Telegram.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("Telegram", received?.get("app"))
    }

    @Test fun explicitSettingsRequestPassesSection() {
        var received: Map<String, String>? = null
        val settings = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.settings", "settings", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "settings-opened")
            }
        }
        val registry = AssistantToolRegistry().apply { register(settings) }
        val result = AgentRuntime(registry).handleExplicitRequest("Открой настройки Wi-Fi.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("Wi-Fi", received?.get("section"))
    }

    @Test fun explicitSelectedFileReadRoutesToFileTool() {
        val file = FakeTool(AssistantToolDescriptor("android.file_read", "read selected file", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply { register(file) }
        val result = AgentRuntime(registry).handleExplicitRequest("Прочитай выбранный файл.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(1, file.calls)
        assertTrue(result.output.orEmpty().contains("observed:android.file_read"))
    }

    @Test fun destructiveToolRequiresExactOneTimeApproval() {
        var calls = 0
        val destructive = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.file_delete", "delete", ActionRisk.DESTRUCTIVE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                calls++
                assertTrue(context.explicitlyConfirmed)
                return ToolExecutionResult(true, "deleted")
            }
        }
        val registry = AssistantToolRegistry().apply { register(destructive) }
        val selected = mapOf("uri" to "content://provider/document/123")

        assertEquals(false, registry.execute("android.file_delete", selected).success)
        assertEquals(0, calls)

        val mismatchedApproval = registry.approve("android.file_delete", selected)
        assertTrue(mismatchedApproval != null)
        assertEquals(false, registry.execute("android.file_delete", mapOf("uri" to "content://provider/document/456"), mismatchedApproval).success)
        assertEquals(0, calls)

        val approval = registry.approve("android.file_delete", selected)
        assertTrue(registry.execute("android.file_delete", selected, approval).success)
        assertEquals(1, calls)
        assertEquals(false, registry.execute("android.file_delete", selected, approval).success)
        assertEquals(1, calls)
    }

    @Test fun explicitClipboardReadRoutesToClipboardTool() {
        val clipboard = FakeTool(AssistantToolDescriptor("android.clipboard_read", "clipboard read", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply { register(clipboard) }
        val result = AgentRuntime(registry).handleExplicitRequest("Прочитай буфер обмена.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(1, clipboard.calls)
    }

    @Test fun clipboardWritePreservesFullPayload() {
        var received: Map<String, String>? = null
        val clipboard = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.clipboard_write", "clipboard write", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "copied")
            }
        }
        val registry = AssistantToolRegistry().apply { register(clipboard) }
        val payload = "Первая строка\nВторая строка"
        val result = AgentRuntime(registry).handleExplicitRequest("Скопируй в буфер: $payload")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(payload, received?.get("text"))
    }

    @Test fun explicitShareRequestsRouteToCorrectTools() {
        val shareText = FakeTool(AssistantToolDescriptor("android.share_text", "share text", ActionRisk.SAFE))
        val shareFile = FakeTool(AssistantToolDescriptor("android.share_file", "share file", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply {
            register(shareText)
            register(shareFile)
        }
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Поделиться текстом: Привет!").stage)
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Поделиться выбранным файлом").stage)
        assertEquals(1, shareText.calls)
        assertEquals(1, shareFile.calls)
    }

    @Test fun explicitNetworkRequestsRouteToCorrectTools() {
        val browser = FakeTool(AssistantToolDescriptor("network.browser", "browser", ActionRisk.SAFE))
        val http = FakeTool(AssistantToolDescriptor("network.http_get", "http", ActionRisk.SAFE))
        val download = FakeTool(AssistantToolDescriptor("network.download", "download", ActionRisk.SAFE))
        val diagnostics = FakeTool(AssistantToolDescriptor("network.diagnostics", "network diagnostics", ActionRisk.SAFE))
        val androidNetwork = FakeTool(AssistantToolDescriptor("android.network", "android network state", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply {
            register(browser); register(http); register(download); register(diagnostics); register(androidNetwork)
        }
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Открой сайт https://example.com").stage)
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Сделай HTTP GET https://example.com/data").stage)
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Скачай файл https://example.com/file.zip").stage)
        assertEquals(AgentStage.TOOL_EXECUTED, AgentRuntime(registry).handleExplicitRequest("Проверь интернет соединение").stage)
        assertEquals(1, browser.calls)
        assertEquals(1, http.calls)
        assertEquals(1, download.calls)
        assertEquals(1, diagnostics.calls)
        assertEquals(1, androidNetwork.calls)
    }
    @Test fun explicitVolumeSetRoutesPercentageAndStream() {
        var received: Map<String, String>? = null
        val volume = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.volume", "volume", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "volume-set")
            }
        }
        val registry = AssistantToolRegistry().apply { register(volume) }
        val result = AgentRuntime(registry).handleExplicitRequest("Установи громкость звонка на 45%.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("set", received?.get("action"))
        assertEquals("45", received?.get("level"))
        assertEquals("ring", received?.get("stream"))
    }

    @Test fun explicitBrightnessSetRoutesPercentage() {
        var received: Map<String, String>? = null
        val brightness = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.brightness", "brightness", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "brightness-set")
            }
        }
        val registry = AssistantToolRegistry().apply { register(brightness) }
        val result = AgentRuntime(registry).handleExplicitRequest("Установи яркость на 60%.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("set", received?.get("action"))
        assertEquals("60", received?.get("level"))
    }

    @Test fun explicitSilentModeRoutesToSoundModeTool() {
        var received: Map<String, String>? = null
        val sound = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.sound_mode", "sound mode", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "mode-set")
            }
        }
        val registry = AssistantToolRegistry().apply { register(sound) }
        val result = AgentRuntime(registry).handleExplicitRequest("Включи беззвучный режим.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("silent", received?.get("mode"))
    }

    @Test fun explicitFileListingRoutesToWorkspaceTool() {
        val listing = FakeTool(AssistantToolDescriptor("android.file_list", "file list", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply { register(listing) }
        val result = AgentRuntime(registry).handleExplicitRequest("Покажи содержимое рабочей папки.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals(1, listing.calls)
    }

    @Test fun explicitFileSearchPreservesSearchQuery() {
        var received: Map<String, String>? = null
        val search = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.file_search", "file search", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "searched")
            }
        }
        val registry = AssistantToolRegistry().apply { register(search) }
        val result = AgentRuntime(registry).handleExplicitRequest("Найди файл report.pdf.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("report.pdf", received?.get("query"))
    }


    @Test fun appInfoRequestPreservesAppName() {
        var received: Map<String, String>? = null
        val info = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.app_info", "app info", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "info")
            }
        }
        val registry = AssistantToolRegistry().apply { register(info) }
        val result = AgentRuntime(registry).handleExplicitRequest("Покажи информацию о приложении Telegram.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("Telegram", received?.get("app"))
    }

    @Test fun appDetailsRequestRoutesToSystemPermissionScreen() {
        var received: Map<String, String>? = null
        val details = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.app_details", "app details", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "details")
            }
        }
        val registry = AssistantToolRegistry().apply { register(details) }
        val result = AgentRuntime(registry).handleExplicitRequest("Открой разрешения приложения Telegram.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("Telegram", received?.get("app"))
    }

    @Test fun appUninstallRequestRoutesByExactAppName() {
        var received: Map<String, String>? = null
        val uninstall = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.app_uninstall", "uninstall", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "system-confirmation")
            }
        }
        val registry = AssistantToolRegistry().apply { register(uninstall) }
        val result = AgentRuntime(registry).handleExplicitRequest("Удали приложение Telegram.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("Telegram", received?.get("app"))
    }


    @Test fun notificationStatusRequestRoutesToNotificationTool() {
        var received: Map<String, String>? = null
        val notifications = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.notifications", "notifications", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "notification-status")
            }
        }
        val registry = AssistantToolRegistry().apply { register(notifications) }
        val result = AgentRuntime(registry).handleExplicitRequest("Проверь уведомления VIRUS.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("get", received?.get("action"))
    }

    @Test fun dndModeRequestPreservesSelectedFilter() {
        var received: Map<String, String>? = null
        val dnd = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.dnd", "do not disturb", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "dnd-updated")
            }
        }
        val registry = AssistantToolRegistry().apply { register(dnd) }
        val result = AgentRuntime(registry).handleExplicitRequest("Включи режим только будильники.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("alarms", received?.get("mode"))
    }


    @Test fun wifiStatusRequestRoutesToWifiTool() {
        var received: Map<String, String>? = null
        val wifi = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("network.wifi", "wifi", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                received = arguments
                return ToolExecutionResult(true, "wifi-status")
            }
        }
        val network = FakeTool(AssistantToolDescriptor("android.network", "network state", ActionRisk.SAFE))
        val registry = AssistantToolRegistry().apply {
            register(wifi)
            register(network)
        }
        val result = AgentRuntime(registry).handleExplicitRequest("Проверь Wi-Fi.")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("get", received?.get("action"))
        assertEquals(1, network.calls)
    }

}
