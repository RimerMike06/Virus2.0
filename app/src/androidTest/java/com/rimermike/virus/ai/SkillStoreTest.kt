package com.rimermike.virus.ai

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SkillStoreTest {
    @Test
    fun activeSkillAllowlistsAreIntersectedAndCannotAddUnregisteredTools() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SkillStore(context)
        val registered = setOf("android.device_info", "android.volume", "android.app_list")
        try {
            store.save(
                AssistantSkill(
                    id = "audit_one",
                    name = "Audit one",
                    description = "First test skill",
                    triggers = listOf("audit"),
                    instructions = "Use only the tools allowed by this skill.",
                    allowedToolIds = setOf("android.device_info", "android.volume")
                ),
                registered
            )
            val invalidSkill = AssistantSkill(
                id = "audit_bad",
                name = "Invalid",
                description = "References an unregistered tool",
                triggers = listOf("audit"),
                instructions = "This skill must not gain access to unknown tools.",
                allowedToolIds = setOf("android.not_registered")
            )
            assertTrue(runCatching { store.save(invalidSkill, registered) }.isFailure)

            store.save(
                AssistantSkill(
                    id = "audit_two",
                    name = "Audit two",
                    description = "Second test skill",
                    triggers = listOf("audit"),
                    instructions = "Use only the tools allowed by this skill.",
                    allowedToolIds = setOf("android.volume", "android.app_list", "android.not_registered")
                        .filter { it in registered }.toSet()
                ),
                registered
            )

            assertEquals(setOf("android.volume"), store.allowedToolIdsFor("please audit this", registered))
            assertNull(store.allowedToolIdsFor("ordinary request", registered))
        } finally {
            store.delete("audit_one")
            store.delete("audit_two")
        }
    }
}
