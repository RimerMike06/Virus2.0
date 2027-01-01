package com.rimermike.virus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AgentRuntimeTest {
    private class RecordingTool : AssistantTool {
        var received: String? = null
        override val descriptor = AssistantToolDescriptor("terminal.read_only", "test terminal", ActionRisk.SAFE)
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
            received = arguments["command"]
            return ToolExecutionResult(true, "ok")
        }
    }

    @Test fun routesOnlyExplicitTerminalRequests() {
        val tool = RecordingTool()
        val registry = AssistantToolRegistry().apply { register(tool) }
        val runtime = AgentRuntime(registry)
        val result = runtime.handleExplicitRequest("Выполни команду в терминале: pwd")
        assertEquals(AgentStage.TOOL_EXECUTED, result.stage)
        assertEquals("pwd", tool.received)
    }

    @Test fun exposesExplicitRequestsWithoutExecutingThem() {
        val tool = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("android.app_launch", "Launch app", ActionRisk.REQUIRES_CONFIRMATION)
            var executed = false
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
                executed = true
                return ToolExecutionResult(true, "launched")
            }
        }
        val runtime = AgentRuntime(AssistantToolRegistry().apply { register(tool) })
        val requests = runtime.resolveExplicitRequests("Открой приложение Chrome")
        assertEquals(1, requests.size)
        assertEquals("android.app_launch", requests.single().toolId)
        assertEquals("Chrome", requests.single().arguments["app"])
        assertEquals(false, tool.executed)
    }

    @Test fun doesNotExecuteImplicitOrUnrelatedRequests() {
        val tool = RecordingTool()
        val runtime = AgentRuntime(AssistantToolRegistry().apply { register(tool) })
        val result = runtime.handleExplicitRequest("Проверь телефон")
        assertEquals(AgentStage.NO_TOOL_REQUEST, result.stage)
        assertNull(tool.received)
    }

    @Test fun reportsRejectedToolWithoutClaimingSuccess() {
        val tool = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("terminal.read_only", "test", ActionRisk.SAFE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext) =
                ToolExecutionResult(false, "Команда запрещена")
        }
        val runtime = AgentRuntime(AssistantToolRegistry().apply { register(tool) })
        val result = runtime.handleExplicitRequest("терминал: rm -rf files")
        assertEquals(AgentStage.TOOL_REJECTED, result.stage)
        assertEquals("Команда запрещена", result.output)
    }
}
