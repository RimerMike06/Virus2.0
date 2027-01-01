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
}
