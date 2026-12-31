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
}
