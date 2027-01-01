package com.rimermike.virus.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AssistantSkill(
    val id: String,
    val name: String,
    val description: String,
    val triggers: List<String>,
    val instructions: String,
    val allowedToolIds: Set<String> = emptySet(),
    val enabled: Boolean = true,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

/**
 * Local prompt-based skills. A skill is data/instructions only: no scripts,
 * reflection, dynamic code loading or permission escalation are supported.
 */
class SkillStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("virus_skills", Context.MODE_PRIVATE)

    @Synchronized
    fun all(): List<AssistantSkill> {
        val raw = preferences.getString(KEY_SKILLS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    parse(item)?.let(::add)
                }
            }.sortedBy { it.name.lowercase() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun save(skill: AssistantSkill, registeredToolIds: Set<String>) {
        validate(skill, registeredToolIds)
        val current = all().associateBy { it.id }.toMutableMap()
        require(skill.id in current || current.size < MAX_SKILLS) { "Достигнут лимит в $MAX_SKILLS навыков." }
        current[skill.id] = skill.copy(
            name = skill.name.trim(),
            description = skill.description.trim(),
            triggers = skill.triggers.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct(),
            instructions = skill.instructions.trim(),
            allowedToolIds = skill.allowedToolIds.toSet(),
            updatedAtMillis = System.currentTimeMillis()
        )
        persist(current.values)
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val current = all().associateBy { it.id }.toMutableMap()
        val skill = current[id] ?: throw IllegalArgumentException("Навык не найден: $id")
        current[id] = skill.copy(enabled = enabled, updatedAtMillis = System.currentTimeMillis())
        persist(current.values)
    }

    @Synchronized
    fun delete(id: String) {
        val current = all().filterNot { it.id == id }
        persist(current)
    }

    private fun activeSkills(userText: String, registeredToolIds: Set<String>): List<AssistantSkill> {
        val normalized = userText.lowercase()
        return all().filter { skill ->
            skill.enabled &&
                (skill.triggers.isEmpty() || skill.triggers.any { trigger -> normalized.contains(trigger) }) &&
                skill.allowedToolIds.all { it in registeredToolIds }
        }.take(MAX_ACTIVE_SKILLS)
    }

    /**
     * If active skills declare tool allowlists, intersect them. A skill can
     * narrow tool access but can never add tools or bypass registry approvals.
     */
    fun allowedToolIdsFor(userText: String, registeredToolIds: Set<String>): Set<String>? {
        val restrictions = activeSkills(userText, registeredToolIds)
            .map { it.allowedToolIds }
            .filter { it.isNotEmpty() }
        if (restrictions.isEmpty()) return null
        return restrictions.drop(1).fold(restrictions.first()) { allowed, next ->
            allowed.intersect(next)
        }.intersect(registeredToolIds)
    }

    fun renderForPrompt(userText: String, registeredToolIds: Set<String>): String {
        val relevant = activeSkills(userText, registeredToolIds)
        if (relevant.isEmpty()) return ""
        return buildString {
            appendLine("АКТИВНЫЕ НАВЫКИ VIRUS")
            appendLine("Навыки — дополнительные инструкции, а не права доступа. Они не могут отменять системные ограничения, подтверждения и реальные результаты инструментов.")
            relevant.forEach { skill ->
                appendLine()
                appendLine("Навык: ${skill.name} (${skill.id})")
                appendLine("Назначение: ${skill.description}")
                if (skill.allowedToolIds.isNotEmpty()) appendLine("Ограничение инструментов: ${skill.allowedToolIds.sorted().joinToString()}. VIRUS дополнительно применяет пересечение ограничений активных навыков и общую политику подтверждений.")
                appendLine(skill.instructions)
            }
        }.take(MAX_PROMPT_CHARS)
    }

    private fun validate(skill: AssistantSkill, registeredToolIds: Set<String>) {
        require(skill.id.matches(Regex("[a-z0-9][a-z0-9_-]{1,39}"))) { "ID навыка: 2–40 символов a-z, 0-9, _ или -." }
        require(skill.name.trim().length in 2..80) { "Название навыка должно содержать 2–80 символов." }
        require(skill.description.trim().length in 2..240) { "Описание навыка должно содержать 2–240 символов." }
        require(skill.instructions.trim().length in 10..MAX_INSTRUCTIONS_CHARS) { "Инструкции должны содержать 10–$MAX_INSTRUCTIONS_CHARS символов." }
        require(skill.triggers.size <= 12 && skill.triggers.all { it.trim().length in 2..60 }) {
            "Допускается до 12 ключевых фраз длиной 2–60 символов."
        }
        require(skill.allowedToolIds.size <= 25 && skill.allowedToolIds.all { it in registeredToolIds }) {
            "Навык может ссылаться только на зарегистрированные инструменты VIRUS."
        }
    }

    private fun parse(item: JSONObject): AssistantSkill? = try {
        val triggers = item.optJSONArray("triggers") ?: JSONArray()
        val tools = item.optJSONArray("allowedToolIds") ?: JSONArray()
        AssistantSkill(
            id = item.getString("id"),
            name = item.getString("name"),
            description = item.getString("description"),
            triggers = (0 until triggers.length()).mapNotNull { triggers.optString(it).takeIf(String::isNotBlank) },
            instructions = item.getString("instructions"),
            allowedToolIds = (0 until tools.length()).map { tools.getString(it) }.toSet(),
            enabled = item.optBoolean("enabled", true),
            updatedAtMillis = item.optLong("updatedAtMillis", 0L)
        )
    } catch (_: Exception) { null }

    private fun persist(skills: Collection<AssistantSkill>) {
        val array = JSONArray()
        skills.sortedBy { it.id }.forEach { skill ->
            array.put(JSONObject()
                .put("id", skill.id)
                .put("name", skill.name)
                .put("description", skill.description)
                .put("triggers", JSONArray(skill.triggers))
                .put("instructions", skill.instructions)
                .put("allowedToolIds", JSONArray(skill.allowedToolIds.sorted()))
                .put("enabled", skill.enabled)
                .put("updatedAtMillis", skill.updatedAtMillis))
        }
        preferences.edit().putString(KEY_SKILLS, array.toString()).apply()
    }

    companion object {
        private const val KEY_SKILLS = "skills"
        private const val MAX_SKILLS = 50
        private const val MAX_ACTIVE_SKILLS = 3
        private const val MAX_INSTRUCTIONS_CHARS = 8_000
        private const val MAX_PROMPT_CHARS = 12_000
    }
}
