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

    @Test fun approvalDigestCannotCollideAcrossNewlineDelimitedArguments() {
        val gate = PermissionGate()
        val first = mapOf("a" to "x\nb=y")
        val second = mapOf("a" to "x", "b" to "y")
        val approval = gate.approve("tool", first)
        assertFalse(gate.consume(approval, "tool", second))
        assertFalse(gate.consume(approval, "tool", first))
    }

    @Test fun expiredApprovalIsRejected() {
        var now = 100L
        val gate = PermissionGate(ttlMillis = 10L, clock = { now })
        val approval = gate.approve("tool", emptyMap())
        now = 111L
        assertFalse(gate.consume(approval, "tool", emptyMap()))
    }

    @Test fun registryRequiresApprovalForArgumentSensitiveWriteEvenWhenDescriptorIsSafe() {
        val registry = AssistantToolRegistry()
        registry.register(object : AssistantTool {
            override val descriptor = AssistantToolDescriptor(
                "android.volume", "Read or set volume", ActionRisk.SAFE
            )
            override fun requiresApproval(arguments: Map<String, String>) =
                arguments["action"] == "set"
            override fun execute(
                arguments: Map<String, String>,
                context: ToolExecutionContext
            ) = ToolExecutionResult(arguments["action"] == "get" || context.explicitlyConfirmed, "volume changed")
        })
        val readArgs = mapOf("action" to "get")
        assertFalse(registry.requiresApproval("android.volume", readArgs))
        assertTrue(registry.execute("android.volume", readArgs).success)

        val writeArgs = mapOf("action" to "set", "level" to "50")
        assertTrue(registry.requiresApproval("android.volume", writeArgs))
        assertFalse(registry.execute("android.volume", writeArgs).success)
        val approval = registry.approve("android.volume", writeArgs)
        assertNotNull(approval)
        assertTrue(registry.execute("android.volume", writeArgs, approval).success)
        assertFalse(registry.execute("android.volume", writeArgs, approval).success)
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
    @Test fun approvalBindingSnapshotsResourceIdentityAndRejectsChangedResource() {
        var currentResource = "document-A"
        val tool = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor(
                "test.resource_upload", "Upload selected resource", ActionRisk.DESTRUCTIVE
            )
            override fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> =
                arguments + ("__virus_resource_id" to currentResource)
            override fun execute(
                arguments: Map<String, String>,
                context: ToolExecutionContext
            ): ToolExecutionResult {
                val matches = arguments["__virus_resource_id"] == currentResource
                return ToolExecutionResult(matches, if (matches) "uploaded exact resource" else "resource changed")
            }
        }
        val registry = AssistantToolRegistry().apply { register(tool) }
        val original = registry.bindApprovalArguments(
            "test.resource_upload", mapOf("destination" to "https://example.com")
        )!!
        val approval = registry.approve("test.resource_upload", original)
        assertNotNull(approval)

        currentResource = "document-B"
        val rejected = registry.execute("test.resource_upload", original, approval)
        assertFalse(rejected.success)
        assertEquals("resource changed", rejected.message)
    }

    @Test fun unexpectedExceptionDuringApprovedActionIsMarkedUnknown() {
        val registry = AssistantToolRegistry()
        registry.register(object : AssistantTool {
            override val descriptor = AssistantToolDescriptor(
                "test.approved_side_effect", "Perform an external action", ActionRisk.DESTRUCTIVE
            )
            override fun execute(
                arguments: Map<String, String>,
                context: ToolExecutionContext
            ): ToolExecutionResult {
                throw IllegalStateException("provider disconnected after request")
            }
        })
        val args = mapOf("target" to "remote-resource")
        val approval = registry.approve("test.approved_side_effect", args)
        assertNotNull(approval)

        val result = registry.execute("test.approved_side_effect", args, approval)
        assertFalse(result.success)
        assertTrue(result.outcomeUnknown)
        assertTrue(result.message.contains("provider disconnected"))
    }

    @Test fun resourceFingerprintUsesSha256() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ApprovalResourceFingerprint.sha256("abc".toByteArray(Charsets.UTF_8))
        )
    }

    @Test fun boundedFingerprintReadAcceptsLimitAndRejectsOversize() {
        val exact = ApprovalResourceFingerprint.readBounded("1234".byteInputStream(), maxBytes = 4)
        assertEquals("1234", String(exact, Charsets.UTF_8))

        try {
            ApprovalResourceFingerprint.readBounded("12345".byteInputStream(), maxBytes = 4)
            fail("Expected an oversized resource to be rejected.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("превышает лимит"))
        }
    }

    @Test fun streamingResourceCopyPreservesBytesAndRejectsOversize() {
        val target = java.io.File.createTempFile("virus-resource-test-", ".bin")
        try {
            val copied = ApprovalResourceFingerprint.copyBounded(
                "immutable apk bytes".byteInputStream(), target, maxBytes = 64
            )
            assertEquals(19L, copied)
            assertEquals("immutable apk bytes", target.readText())
            assertEquals(
                ApprovalResourceFingerprint.sha256("immutable apk bytes".toByteArray()),
                ApprovalResourceFingerprint.sha256(target)
            )

            try {
                ApprovalResourceFingerprint.copyBounded(
                    "this resource is too large".byteInputStream(), target, maxBytes = 4
                )
                fail("Expected an oversized resource to be rejected.")
            } catch (expected: IllegalArgumentException) {
                assertFalse(target.exists())
            }
        } finally {
            target.delete()
        }
    }

}
