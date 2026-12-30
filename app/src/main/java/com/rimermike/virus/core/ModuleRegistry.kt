package com.rimermike.virus.core

import java.util.concurrent.ConcurrentHashMap

/** Thread-safe registry. Duplicate IDs are rejected rather than silently replacing a module. */
class ModuleRegistry {
    private val modules = ConcurrentHashMap<String, AssistantModule>()

    fun register(module: AssistantModule) {
        require(module.id.isNotBlank()) { "Module ID must not be blank." }
        require(modules.putIfAbsent(module.id, module) == null) {
            "Module already registered: ${module.id}"
        }
    }

    fun findHandler(task: AssistantTask): AssistantModule? =
        modules.values.asSequence().sortedBy { it.id }.firstOrNull { it.canHandle(task) }

    fun listModules(): List<ModuleInfo> =
        modules.values.map { ModuleInfo(it.id, it.description) }.sortedBy { it.id }
}

data class ModuleInfo(val id: String, val description: String)
