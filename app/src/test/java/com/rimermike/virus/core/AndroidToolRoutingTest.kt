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
}
