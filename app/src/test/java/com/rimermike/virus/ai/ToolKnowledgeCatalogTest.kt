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
            "android.notifications", "android.dnd", "terminal.read_only",
            "android.screen_tree", "android.screen_screenshot", "android.screen_tap", "android.screen_swipe",
            "android.screen_analyze"
        )
        assertEquals(47, expected.size)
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

    @Test
    fun mapsFunctionNamesBackToExactToolIdsIncludingUnderscores() {
        val ids = listOf("android.file_batch_delete", "terminal.read_only", "android.device_info")
        ids.forEach { id ->
            assertEquals(id, ToolKnowledgeCatalog.toolIdForFunction(ToolKnowledgeCatalog.functionName(id), ids.map { AssistantToolDescriptor(it, "test", ActionRisk.SAFE) }))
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
        assertFalse(definitions.single().parameters.getBoolean("additionalProperties"))
        assertTrue(definitions.single().parameters.getJSONObject("properties").has("path"))
    }

    @Test
    fun toolSchemasAreSpecificAndRejectUnknownArguments() {
        val definitions = ToolKnowledgeCatalog.providerDefinitions(
            listOf(
                AssistantToolDescriptor("android.file_delete", "Delete file", ActionRisk.DESTRUCTIVE),
                AssistantToolDescriptor("android.device_info", "Device info", ActionRisk.SAFE)
            )
        )
        val deleteSchema = definitions.first { it.id == "android.file_delete" }.parameters
        assertTrue(deleteSchema.getJSONObject("properties").has("uri"))
        assertTrue(deleteSchema.getJSONArray("required").toString().contains("uri"))
        assertFalse(deleteSchema.getJSONObject("properties").has("command"))
        assertFalse(deleteSchema.getBoolean("additionalProperties"))
        val deviceSchema = definitions.first { it.id == "android.device_info" }.parameters
        assertEquals(0, deviceSchema.getJSONObject("properties").length())
    }

    @Test
    fun localArgumentValidationRejectsUnknownMissingAndWronglyTypedFields() {
        val delete = AssistantToolDescriptor("android.file_delete", "Delete", ActionRisk.DESTRUCTIVE)
        assertTrue(ToolKnowledgeCatalog.validateArguments(delete, emptyMap())!!.contains("обязательный"))
        assertTrue(ToolKnowledgeCatalog.validateArguments(delete, mapOf("uri" to "content://x", "extra" to "x"))!!.contains("отсутствует"))
        assertEquals(null, ToolKnowledgeCatalog.validateArguments(delete, mapOf("uri" to "content://x")))

        val swipe = AssistantToolDescriptor("android.screen_swipe", "Swipe", ActionRisk.REQUIRES_CONFIRMATION)
        assertTrue(ToolKnowledgeCatalog.validateArguments(
            swipe,
            mapOf("x1" to "left", "y1" to "1", "x2" to "2", "y2" to "3", "duration_ms" to "500")
        )!!.contains("типу"))
    }

    @Test
    fun automaticExecutionAllowsOnlyReadOnlyArgumentsAndSafeRisk() {
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("android.battery", emptyMap(), ActionRisk.SAFE, "Проверь заряд батареи"))
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("android.volume", mapOf("action" to "get"), ActionRisk.SAFE, "Какая сейчас громкость?"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.volume", mapOf("action" to "set", "level" to "50"), ActionRisk.SAFE, "Установи громкость 50%"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.file_delete", mapOf("uri" to "content://x"), ActionRisk.DESTRUCTIVE, "Удали файл"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.file_list", emptyMap(), ActionRisk.REQUIRES_CONFIRMATION, "Покажи список файлов"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("network.wifi", mapOf("action" to "open"), ActionRisk.SAFE, "Открой Wi-Fi"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.screen_tree", emptyMap(), ActionRisk.REQUIRES_CONFIRMATION, "Прочитай экран"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("android.screen_tap", mapOf("text" to "Отправить"), ActionRisk.REQUIRES_CONFIRMATION, "Нажми отправить"))
    }

    @Test
    fun terminalAllowsOnlySimpleReadOnlyCommands() {
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "pwd"), ActionRisk.SAFE, "Выполни команду pwd в терминале"))
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "ls -la"), ActionRisk.SAFE, "Запусти ls -la в терминале"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "rm -rf ."), ActionRisk.SAFE, "Выполни команду rm -rf . в терминале"))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute("terminal.read_only", mapOf("command" to "pwd; rm -rf ."), ActionRisk.SAFE, "Выполни команду pwd; rm -rf . в терминале"))
    }
    @Test
    fun privateReadToolsRequireExplicitUserIntent() {
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute(
            "android.clipboard_read", emptyMap(), ActionRisk.SAFE, "Прочитай буфер обмена"
        ))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute(
            "android.clipboard_read", emptyMap(), ActionRisk.SAFE, "Привет, как дела?"
        ))
        assertTrue(ToolKnowledgeCatalog.mayAutoExecute(
            "android.file_read", emptyMap(), ActionRisk.SAFE, "Прочитай выбранный файл"
        ))
        assertFalse(ToolKnowledgeCatalog.mayAutoExecute(
            "android.file_read", emptyMap(), ActionRisk.SAFE, "Составь план на завтра"
        ))
    }

}
