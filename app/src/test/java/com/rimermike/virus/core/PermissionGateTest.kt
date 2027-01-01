package com.rimermike.virus.core

import org.junit.Assert.*
import org.junit.Test

class PermissionGateTest {
    @Test fun approvalIsOneUseAndBoundToArguments() {
        val gate = PermissionGate()
        val args = mapOf("path" to "/safe/file")
        val approval = gate.approve("files.read", args)
        assertFalse(gate.consume(approval, "files.read", mapOf("path" to "/other/file")))
        assertFalse(gate.consume(approval, "files.read", args))
    }

    @Test fun approvalCannotBeUsedForAnotherTool() {
        val gate = PermissionGate()
        val args = emptyMap<String, String>()
        val approval = gate.approve("android.device_info", args)
        assertFalse(gate.consume(approval, "files.read", args))
        assertTrue(gate.consume(approval, "android.device_info", args))
    }

    @Test fun expiredApprovalIsRejected() {
        var now = 100L
        val gate = PermissionGate(ttlMillis = 10L, clock = { now })
        val approval = gate.approve("tool", emptyMap())
        now = 111L
        assertFalse(gate.consume(approval, "tool", emptyMap()))
    }

    @Test fun registryRequiresOneUseApprovalForRequiresConfirmationRisk() {
        val registry = AssistantToolRegistry()
        registry.register(object : AssistantTool {
            override val descriptor = AssistantToolDescriptor(
                "screen.tap", "Tap screen", ActionRisk.REQUIRES_CONFIRMATION
            )
            override fun execute(
                arguments: Map<String, String>,
                context: ToolExecutionContext
            ): ToolExecutionResult = ToolExecutionResult(
                context.explicitlyConfirmed,
                if (context.explicitlyConfirmed) "approved" else "not approved"
            )
        })
        val args = mapOf("text" to "Continue")
        assertFalse(registry.execute("screen.tap", args).success)
        val approval = registry.approve("screen.tap", args)
        assertNotNull(approval)
        assertTrue(registry.execute("screen.tap", args, approval).success)
        assertFalse(registry.execute("screen.tap", args, approval).success)
    }
}
