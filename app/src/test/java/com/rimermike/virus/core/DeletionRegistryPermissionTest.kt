package com.rimermike.virus.core

import org.junit.Assert.*
import org.junit.Test

class DeletionRegistryPermissionTest {
    private class DeleteTool : AssistantTool {
        override val descriptor = AssistantToolDescriptor("files.delete", "Delete exact target", ActionRisk.DESTRUCTIVE)
        var count = 0
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
            count++
            assertTrue(context.explicitlyConfirmed)
            return ToolExecutionResult(true, "deleted")
        }
    }
    private class ReadTool : AssistantTool {
        override val descriptor = AssistantToolDescriptor("device.read", "Read device", ActionRisk.SAFE)
        var count = 0
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
            count++
            assertFalse(context.explicitlyConfirmed)
            return ToolExecutionResult(true, "read")
        }
    }
    @Test fun deletionRequiresFreshExactOneUseApproval() {
        val registry = AssistantToolRegistry()
        val tool = DeleteTool()
        registry.register(tool)
        val args = mapOf("target" to "content://files/a")
        assertFalse(registry.execute("files.delete", args).success)
        val approval = registry.approve("files.delete", args)
        assertNotNull(approval)
        assertFalse(registry.execute("files.delete", mapOf("target" to "content://files/b"), approval).success)
        assertTrue(registry.execute("files.delete", args, registry.approve("files.delete", args)).success)
        assertFalse(registry.execute("files.delete", args, approval).success)
        assertEquals(1, tool.count)
    }
    @Test fun ordinaryReadDoesNotRequireConfirmation() {
        val registry = AssistantToolRegistry()
        val tool = ReadTool()
        registry.register(tool)
        assertTrue(registry.execute("device.read", emptyMap()).success)
        assertEquals(1, tool.count)
        assertNull(registry.approve("device.read", emptyMap()))
    }
}
