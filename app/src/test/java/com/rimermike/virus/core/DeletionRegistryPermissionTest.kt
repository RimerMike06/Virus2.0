package com.rimermike.virus.core

import org.junit.Assert.*
import org.junit.Test

class DeletionRegistryPermissionTest {
    private class DeleteTool : AssistantTool {
        override val descriptor = AssistantToolDescriptor("files.delete", "Delete exact target", ActionRisk.DESTRUCTIVE, "target")
        var count = 0
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult {
            count++
            return ToolExecutionResult(true, "deleted")
        }
    }

    private class ReadTool : AssistantTool {
        override val descriptor = AssistantToolDescriptor("device.read", "Read device", ActionRisk.SAFE)
        override fun execute(arguments: Map<String, String>, context: ToolExecutionContext) = ToolExecutionResult(true, "read")
    }

    @Test fun deletionGrantIsExactAndRevocable() {
        val store = InMemoryDeletionPermissionStore()
        val registry = AssistantToolRegistry(deletionPermissionStore = store)
        val tool = DeleteTool()
        registry.register(tool)
        val target = mapOf("target" to "content://files/a")
        assertTrue(registry.grantDeletionPermission("files.delete", target))
        assertTrue(registry.execute("files.delete", target, null).success)
        assertFalse(registry.execute("files.delete", mapOf("target" to "content://files/b"), null).success)
        registry.revokeDeletionPermission("files.delete", "content://files/a")
        assertFalse(registry.execute("files.delete", target, null).success)
        assertEquals(1, tool.count)
    }

    @Test fun nonDeletionToolsStillRequireOneTimeApproval() {
        val registry = AssistantToolRegistry(deletionPermissionStore = InMemoryDeletionPermissionStore())
        registry.register(ReadTool())
        assertFalse(registry.execute("device.read", emptyMap(), null).success)
        val approval = registry.approve("device.read", emptyMap())
        assertTrue(registry.execute("device.read", emptyMap(), approval).success)
    }
}
