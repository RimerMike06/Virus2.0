package com.rimermike.virus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class McpClientTest {
    @Test
    fun acceptsPublicHttpsEndpoint() {
        assertEquals("https://example.com/mcp", McpHttpClient.validateEndpoint("https://example.com/mcp"))
    }

    @Test
    fun rejectsPlainHttpAndEmbeddedCredentials() {
        assertThrows(IllegalArgumentException::class.java) {
            McpHttpClient.validateEndpoint("http://example.com/mcp")
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpHttpClient.validateEndpoint("https://user:password@example.com/mcp")
        }
    }

    @Test
    fun rejectsLoopbackAndPrivateHosts() {
        assertThrows(IllegalArgumentException::class.java) {
            McpHttpClient.validateEndpoint("https://localhost/mcp")
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpHttpClient.validateEndpoint("https://127.0.0.1/mcp")
        }
        assertThrows(IllegalArgumentException::class.java) {
            McpHttpClient.validateEndpoint("https://192.168.1.10/mcp")
        }
    }

    @Test
    fun remoteMcpToolsRequireConfirmationBeforeArgumentValidationOrNetworkCall() {
        val schema = org.json.JSONObject()
            .put("type", "object")
            .put("properties", org.json.JSONObject().put("query", org.json.JSONObject().put("type", "string")))
            .put("required", org.json.JSONArray().put("query"))
            .put("additionalProperties", false)
        val definition = McpRemoteToolDefinition(
            serverId = "test",
            name = "search",
            id = "mcp.test.search",
            description = "test",
            inputSchema = schema
        )
        val tool = McpRemoteAssistantTool(McpHttpClient("https://example.com/mcp"), definition)
        assertEquals(ActionRisk.REQUIRES_CONFIRMATION, tool.descriptor.risk)
        val result = tool.execute(mapOf("query" to "hello"), ToolExecutionContext(false))
        org.junit.Assert.assertFalse(result.success)
        org.junit.Assert.assertTrue(result.message.contains("подтверждения"))
    }

    @Test
    fun remoteMcpToolsRejectMissingRequiredAndUnknownArgumentsAfterApproval() {
        val schema = org.json.JSONObject()
            .put("type", "object")
            .put("properties", org.json.JSONObject().put("query", org.json.JSONObject().put("type", "string")))
            .put("required", org.json.JSONArray().put("query"))
            .put("additionalProperties", false)
        val definition = McpRemoteToolDefinition(
            serverId = "test",
            name = "search",
            id = "mcp.test.search",
            description = "test",
            inputSchema = schema
        )
        val tool = McpRemoteAssistantTool(McpHttpClient("https://example.com/mcp"), definition)
        val missing = tool.execute(emptyMap(), ToolExecutionContext(true))
        org.junit.Assert.assertFalse(missing.success)
        org.junit.Assert.assertTrue(missing.message.contains("обязательный параметр"))
        val unknown = tool.execute(mapOf("query" to "hello", "unexpected" to "value"), ToolExecutionContext(true))
        org.junit.Assert.assertFalse(unknown.success)
        org.junit.Assert.assertTrue(unknown.message.contains("не разрешает параметр"))
    }

    @Test
    fun createsStableServerIdFromEndpoint() {
        assertEquals(
            McpHttpClient.serverId("https://example.com/mcp"),
            McpHttpClient.serverId("https://example.com/mcp")
        )
    }
}
