package com.rimermike.virus.core

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AssistantToolDescriptor(val id: String, val description: String, val risk: ActionRisk, val deletionTargetArgument: String? = null)
data class ToolExecutionContext(val explicitlyConfirmed: Boolean = true)
data class ToolExecutionResult(val success: Boolean, val message: String)

/** Opaque, one-use approval bound to one exact tool invocation. */
class ToolApproval internal constructor(
    internal val nonce: String,
    internal val toolId: String,
    internal val argumentsDigest: String
)

interface AssistantTool {
    val descriptor: AssistantToolDescriptor
    fun execute(arguments: Map<String, String>, context: ToolExecutionContext): ToolExecutionResult
}

/**
 * In-process approval gate. Tokens expire after 60 seconds, are bound to canonical arguments,
 * and are consumed before execution. The only production call site should be an explicit UI
 * confirmation callback; model output must never mint an approval.
 */
class PermissionGate(private val ttlMillis: Long = 60_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private data class Grant(val toolId: String, val digest: String, val expiresAt: Long)
    private val grants = ConcurrentHashMap<String, Grant>()

    fun approve(toolId: String, arguments: Map<String, String>): ToolApproval {
        require(toolId.isNotBlank()) { "Tool ID must not be blank." }
        val nonce = UUID.randomUUID().toString()
        grants[nonce] = Grant(toolId, digest(arguments), clock() + ttlMillis)
        return ToolApproval(nonce, toolId, digest(arguments))
    }

    fun consume(approval: ToolApproval?, toolId: String, arguments: Map<String, String>): Boolean {
        if (approval == null || approval.toolId != toolId) return false
        val grant = grants.remove(approval.nonce) ?: return false
        val actualDigest = digest(arguments)
        return grant.expiresAt >= clock() &&
            grant.toolId == toolId &&
            grant.digest == actualDigest &&
            approval.argumentsDigest == actualDigest
    }

    private fun digest(arguments: Map<String, String>): String {
        val canonical = arguments.toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }
        return MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

/** All registered tools, including read-only tools, require a one-use UI approval. */
class AssistantToolRegistry(
    private val permissionGate: PermissionGate = PermissionGate(),
    private val deletionPermissionStore: DeletionPermissionStore? = null
) {
    private val tools = ConcurrentHashMap<String, AssistantTool>()

    fun register(tool: AssistantTool) {
        val id = tool.descriptor.id
        require(id.isNotBlank()) { "Tool ID must not be blank." }
        require(tools.putIfAbsent(id, tool) == null) { "Tool already registered: $id" }
    }

    fun descriptors(): List<AssistantToolDescriptor> =
        tools.values.map { it.descriptor }.sortedBy { it.id }

    /** Call only from a positive user-confirmation callback. */
    fun approve(id: String, arguments: Map<String, String>): ToolApproval? =
        if (tools.containsKey(id)) permissionGate.approve(id, arguments) else null

    /** Call only from an explicit user-confirmation callback for the exact deletion target. */
    fun grantDeletionPermission(id: String, arguments: Map<String, String>): Boolean {
        val tool = tools[id] ?: return false
        val targetArgument = tool.descriptor.deletionTargetArgument ?: return false
        val targetId = arguments[targetArgument]?.takeIf { it.isNotBlank() } ?: return false
        val store = deletionPermissionStore ?: return false
        store.grant(id, targetId)
        return true
    }

    fun revokeDeletionPermission(id: String, targetId: String) {
        deletionPermissionStore?.revoke(id, targetId)
    }

    fun deletionPermissions(): List<DeletionPermission> = deletionPermissionStore?.list().orEmpty()

    fun execute(
        id: String,
        arguments: Map<String, String>,
        approval: ToolApproval?
    ): ToolExecutionResult {
        val tool = tools[id] ?: return ToolExecutionResult(false, "Инструмент не найден: $id")
        val targetArgument = tool.descriptor.deletionTargetArgument
        val authorized = if (targetArgument != null) {
            val targetId = arguments[targetArgument]?.takeIf { it.isNotBlank() }
                ?: return ToolExecutionResult(false, "Не указан точный объект удаления.")
            deletionPermissionStore?.isGranted(id, targetId) == true ||
                permissionGate.consume(approval, id, arguments)
        } else {
            permissionGate.consume(approval, id, arguments)
        }
        if (!authorized) {
            return ToolExecutionResult(false, "Нет действующего подтверждения для этой операции.")
        }
        return try { tool.execute(arguments, ToolExecutionContext()) }
        catch (error: Exception) {
            ToolExecutionResult(false, "Ошибка инструмента: " + (error.message ?: "неизвестная ошибка"))
        }
    }
}
