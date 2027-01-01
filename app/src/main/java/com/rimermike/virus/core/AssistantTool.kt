package com.rimermike.virus.core

import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AssistantToolDescriptor(
    val id: String,
    val description: String,
    val risk: ActionRisk,
    val inputSchema: JSONObject? = null
)
data class ToolExecutionContext(val explicitlyConfirmed: Boolean = false)
data class ToolExecutionResult(val success: Boolean, val message: String)

class ToolApproval internal constructor(internal val nonce: String, internal val toolId: String, internal val argumentsDigest: String)

interface AssistantTool {
    val descriptor: AssistantToolDescriptor

    /** Mixed read/write tools may decide from exact arguments whether approval is needed. */
    fun requiresApproval(arguments: Map<String, String>): Boolean =
        descriptor.risk != ActionRisk.SAFE

    fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult
}

class PermissionGate(private val ttlMillis: Long = 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private data class Grant(val toolId: String, val digest: String, val expiresAt: Long)
    private val grants = ConcurrentHashMap<String, Grant>()

    fun approve(toolId: String, arguments: Map<String, String>): ToolApproval {
        require(toolId.isNotBlank()) { "Tool ID must not be blank." }
        val digest = digest(arguments)
        val nonce = UUID.randomUUID().toString()
        grants[nonce] = Grant(toolId, digest, clock() + ttlMillis)
        return ToolApproval(nonce, toolId, digest)
    }

    fun consume(approval: ToolApproval?, toolId: String, arguments: Map<String, String>): Boolean {
        if (approval == null || approval.toolId != toolId) return false
        val grant = grants.remove(approval.nonce) ?: return false
        val actualDigest = digest(arguments)
        return grant.expiresAt >= clock() && grant.toolId == toolId &&
            grant.digest == actualDigest && approval.argumentsDigest == actualDigest
    }

    private fun digest(arguments: Map<String, String>): String {
        // Length-prefix each UTF-16 string to avoid delimiter/newline collisions.
        val canonical = buildString {
            arguments.toSortedMap().forEach { (key, value) ->
                append(key.length).append(':').append(key)
                append(value.length).append(':').append(value)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

/** Non-SAFE actions require a fresh, one-use approval bound to the exact arguments. */
class AssistantToolRegistry(private val permissionGate: PermissionGate = PermissionGate()) {
    private val tools = ConcurrentHashMap<String, AssistantTool>()

    fun register(tool: AssistantTool) {
        val id = tool.descriptor.id
        require(id.isNotBlank()) { "Tool ID must not be blank." }
        require(tools.putIfAbsent(id, tool) == null) { "Tool already registered: $id" }
    }

    fun descriptors(): List<AssistantToolDescriptor> = tools.values.map { it.descriptor }.sortedBy { it.id }

    fun unregister(id: String): Boolean = tools.remove(id) != null

    /** Call only after explicit user confirmation of this exact destructive operation. */
    fun requiresApproval(id: String, arguments: Map<String, String>): Boolean =
        tools[id]?.requiresApproval(arguments) ?: true

    fun approve(id: String, arguments: Map<String, String>): ToolApproval? =
        tools[id]?.takeIf { it.requiresApproval(arguments) }?.let { permissionGate.approve(id, arguments) }

    fun execute(id: String, arguments: Map<String, String>, approval: ToolApproval? = null): ToolExecutionResult {
        val tool = tools[id] ?: return ToolExecutionResult(false, "Инструмент не найден: $id")
        val requiresApproval = tool.requiresApproval(arguments)
        if (requiresApproval && !permissionGate.consume(approval, id, arguments)) {
            return ToolExecutionResult(false, "Операция отменена: требуется отдельное одноразовое подтверждение именно этого действия.")
        }
        return try {
            tool.execute(arguments, ToolExecutionContext(explicitlyConfirmed = requiresApproval))
        } catch (error: Exception) {
            ToolExecutionResult(false, "Ошибка инструмента: " + (error.message ?: "неизвестная ошибка"))
        }
    }
}
