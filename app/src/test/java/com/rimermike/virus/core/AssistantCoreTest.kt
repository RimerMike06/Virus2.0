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
}
