package com.rimermike.virus.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidNetworkToolsTest {
    @Test fun httpToolRejectsPlainHttpAndLocalHosts() {
        val tool = AndroidHttpRequestTool()
        val plainHttp = tool.execute(mapOf("url" to "http://example.com"), ToolExecutionContext())
        val local = tool.execute(mapOf("url" to "https://localhost/private"), ToolExecutionContext())
        assertFalse(plainHttp.success)
        assertTrue(plainHttp.message.contains("HTTPS"))
        assertFalse(local.success)
        assertTrue(local.message.contains("Локальные адреса"))
    }

    @Test fun apiToolRejectsMissingUrl() {
        val result = AndroidApiConnectorTool().execute(emptyMap(), ToolExecutionContext())
        assertFalse(result.success)
        assertTrue(result.message.contains("Не указан URL"))
    }

    @Test fun uploadRequiresOneTimeDestructiveApproval() {
        val registry = AssistantToolRegistry()
        val tool = object : AssistantTool {
            override val descriptor = AssistantToolDescriptor("network.upload", "upload", ActionRisk.DESTRUCTIVE)
            override fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult =
                ToolExecutionResult(context.explicitlyConfirmed, "executed")
        }
        registry.register(tool)
        val args = mapOf("url" to "https://example.com/upload")
        assertFalse(registry.execute("network.upload", args).success)
        val approval = registry.approve("network.upload", args)
        assertTrue(registry.execute("network.upload", args, approval).success)
        assertFalse(registry.execute("network.upload", args, approval).success)
    }
}
