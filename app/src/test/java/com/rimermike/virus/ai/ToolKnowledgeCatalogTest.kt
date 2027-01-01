package com.rimermike.virus.ai

import com.rimermike.virus.core.ActionRisk
import com.rimermike.virus.core.AssistantToolDescriptor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolKnowledgeCatalogTest {
    @Test
    fun documentsEveryRegisteredToolIdInCurrentFoundation() {
        val expected = setOf(
            "android.device_info", "android.app_list", "android.app_launch", "android.settings",
            "android.app_info", "android.app_details", "android.app_uninstall", "android.app_install",
            "android.clipboard_read", "android.clipboard_write", "android.share_text", "android.share_file",
            "android.volume", "android.brightness", "android.sound_mode",
            "android.file_read", "android.file_write", "android.file_delete", "android.file_list",
            "android.folder_create", "android.file_rename", "android.file_copy", "android.file_move",
            "android.file_search", "android.file_batch_delete",
            "network.browser", "network.http_get", "network.api_get", "network.download",
            "network.upload", "network.wifi", "network.diagnostics",
            "android.battery", "android.memory", "android.storage", "android.cpu",
            "android.thermal", "android.sensors", "android.network",
            "android.notifications", "android.dnd", "terminal.read_only"
        )
        assertEquals(42, expected.size)
        assertEquals(expected, ToolKnowledgeCatalog.documentedToolIds)
    }

    @Test
    fun rendersOnlyToolsActuallyProvidedByRegistry() {
        val catalog = ToolKnowledgeCatalog.render(
            listOf(AssistantToolDescriptor("android.battery", "Read battery", ActionRisk.SAFE))
        )
        assertTrue(catalog.contains("android.battery"))
        assertTrue(catalog.contains("Заряд"))
        assertFalse(catalog.contains("android.file_delete"))
    }

    @Test
    fun unknownToolGetsExplicitNoGuessingFallback() {
        val catalog = ToolKnowledgeCatalog.render(
            listOf(AssistantToolDescriptor("future.unknown", "Future tool", ActionRisk.SAFE))
        )
        assertTrue(catalog.contains("future.unknown"))
        assertTrue(catalog.contains("не угадывай их"))
    }
}
    @Test
    fun mapsFunctionNamesBackToExactToolIdsIncludingUnderscores() {
        val ids = listOf("android.file_batch_delete", "terminal.read_only", "android.device_info")
        ids.forEach { id ->
            assertEquals(id, ToolKnowledgeCatalog.toolIdForFunction(ToolKnowledgeCatalog.functionName(id)))
        }
    }

    @Test
    fun exposesFunctionSchemasForRegisteredTools() {
        val definitions = ToolKnowledgeCatalog.providerDefinitions(
            listOf(AssistantToolDescriptor("android.file_list", "List files", ActionRisk.SAFE))
        )
        assertEquals(1, definitions.size)
        assertEquals("virus_android_file_list", definitions.single().functionName)
        assertEquals("object", definitions.single().parameters.getString("type"))
        assertTrue(definitions.single().parameters.getBoolean("additionalProperties") == false)
        assertTrue(definitions.single().parameters.getJSONObject("properties").has("path"))
    }

    @Test
    fun automaticExecutionAllowsOnlyReadOnlyArgumentsAndSafeRisk() {
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("android.battery", emptyMap(), ActionRisk.SAFE))
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("android.volume", mapOf("action" to "get"), ActionRisk.SAFE))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.volume", mapOf("action" to "set", "level" to "50"), ActionRisk.SAFE))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.file_delete", mapOf("uri" to "content://x"), ActionRisk.DESTRUCTIVE))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.file_list", emptyMap(), ActionRisk.REQUIRES_CONFIRMATION))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("network.wifi", mapOf("action" to "open"), ActionRisk.SAFE))
    }

    @Test
    fun terminalAllowsOnlySimpleReadOnlyCommands() {
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "pwd"), ActionRisk.SAFE))
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "ls -la"), ActionRisk.SAFE))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "rm -rf ."), ActionRisk.SAFE))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "pwd; rm -rf ."), ActionRisk.SAFE))
    }

