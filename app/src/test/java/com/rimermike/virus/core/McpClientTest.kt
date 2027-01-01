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
    fun createsStableServerIdFromEndpoint() {
        assertEquals(
            McpHttpClient.serverId("https://example.com/mcp"),
            McpHttpClient.serverId("https://example.com/mcp")
        )
    }
}
