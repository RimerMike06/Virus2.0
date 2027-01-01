package com.rimermike.virus.ai

import com.rimermike.virus.core.ActionRisk
import com.rimermike.virus.core.AssistantToolDescriptor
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
