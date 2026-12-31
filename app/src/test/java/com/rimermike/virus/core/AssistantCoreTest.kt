package com.rimermike.virus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantCoreTest {
    @Test fun blankTaskIsRejected() {
        assertEquals(TaskStatus.REJECTED, AssistantCore(ModuleRegistry()).submit("  ").status)
    }

    @Test fun missingModuleIsReported() {
        assertEquals(TaskStatus.UNSUPPORTED, AssistantCore(ModuleRegistry()).submit("Погода").status)
    }

    @Test fun registeredModuleHandlesTask() {
        val registry = ModuleRegistry()
        registry.register(object : AssistantModule {
            override val id = "test.echo"
            override val description = "Test module"
            override fun canHandle(task: AssistantTask) = task.text == "тест"
            override fun execute(task: AssistantTask) =
                TaskExecutionResult(task.id, TaskStatus.COMPLETED, "Принято")
        })
        val result = AssistantCore(registry).submit("тест")
        assertEquals(TaskStatus.COMPLETED, result.status)
        assertEquals("Принято", result.message)
    }

    @Test fun destructiveActionNeedsConfirmation() {
        assertFalse(SafetyPolicy.isAllowed(ActionRisk.DESTRUCTIVE, false))
        assertTrue(SafetyPolicy.isAllowed(ActionRisk.DESTRUCTIVE, true))
        assertTrue(SafetyPolicy.isAllowed(ActionRisk.SAFE, false))
    }

    @Test fun destructiveToolRequiresOneTimeApproval() {
        var executed = false
        val registry = AssistantToolRegistry()
        registry.register(object : AssistantTool {
            override val descriptor = AssistantToolDescriptor(
                "test.delete", "Test destructive tool", ActionRisk.DESTRUCTIVE
            )
            override fun execute(
                arguments: Map<String, String>,
                context: ToolExecutionContext
            ): ToolExecutionResult {
                executed = true
                return ToolExecutionResult(true, "done")
            }
        })

        val denied = registry.execute("test.delete", emptyMap(), null)
        assertFalse(denied.success)
        assertFalse(executed)

        val approval = registry.approve("test.delete", emptyMap())
        assertTrue(approval != null)
        val allowed = registry.execute("test.delete", emptyMap(), approval)
        assertTrue(allowed.success)
        assertTrue(executed)

        val replay = registry.execute("test.delete", emptyMap(), approval)
        assertFalse(replay.success)
    }

    @Test fun unknownToolIsRejected() {
        assertFalse(AssistantToolRegistry().execute("missing", emptyMap(), null).success)
    }
}
