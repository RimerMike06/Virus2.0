package com.rimermike.virus.core

import org.json.JSONObject
import java.security.MessageDigest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AssistantToolDescriptor(
    val id: String,
    val description: String,
    val risk: ActionRisk,
    val inputSchema: JSONObject? = null
)
data class ToolExecutionContext(val explicitlyConfirmed: Boolean = false)
data class ToolExecutionResult(
    val success: Boolean,
    val message: String,
    /** True when a confirmed side effect may have occurred before an unexpected exception. */
    val outcomeUnknown: Boolean = false
)

class ToolApproval internal constructor(internal val nonce: String, internal val toolId: String, internal val argumentsDigest: String)

interface AssistantTool {
    val descriptor: AssistantToolDescriptor

    /**
     * Reconciles an operation whose process may have stopped after its durable
     * approval claim. Return null when the outcome cannot be proven safely.
     * Implementations may retry only after proving that the exact operation
     * was not applied and that its pinned preconditions still hold.
     */
    fun recoverInterruptedExecution(arguments: Map<String, String>, claimedAtMillis: Long): ToolExecutionResult? = null

    /**
     * Adds immutable resource identity to the arguments shown in the approval
     * dialog. Implementations must fail closed at execute-time if that identity
     * no longer matches the selected resource.
     */
    fun bindApprovalArguments(arguments: Map<String, String>): Map<String, String> = arguments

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

    /** Snapshot tool-specific resource identity before presenting the approval dialog. */
    fun bindApprovalArguments(id: String, arguments: Map<String, String>): Map<String, String>? =
        tools[id]?.bindApprovalArguments(arguments)

    fun approve(id: String, arguments: Map<String, String>): ToolApproval? =
        tools[id]?.takeIf { it.requiresApproval(arguments) }?.let { permissionGate.approve(id, arguments) }

    /** Attempts tool-specific recovery for a durably claimed operation. Null means unknown. */
    fun recoverInterruptedExecution(id: String, arguments: Map<String, String>, claimedAtMillis: Long): ToolExecutionResult? =
        tools[id]?.recoverInterruptedExecution(arguments, claimedAtMillis)

    fun execute(id: String, arguments: Map<String, String>, approval: ToolApproval? = null): ToolExecutionResult {
        val tool = tools[id] ?: return ToolExecutionResult(false, "Инструмент не найден: $id")
        val requiresApproval = tool.requiresApproval(arguments)
        if (requiresApproval && !permissionGate.consume(approval, id, arguments)) {
            return ToolExecutionResult(false, "Операция отменена: требуется отдельное одноразовое подтверждение именно этого действия.")
        }
        return try {
            tool.execute(arguments, ToolExecutionContext(explicitlyConfirmed = requiresApproval))
        } catch (error: Exception) {
            // An unexpected exception can happen after an external side effect.
            // For an approved operation, fail closed and prevent automatic replay.
            ToolExecutionResult(
                false,
                "Ошибка инструмента: " + (error.message ?: "неизвестная ошибка"),
                outcomeUnknown = requiresApproval
            )
        }
    }
}


/** Bounded fingerprints used to bind approvals to the exact file bytes. */
internal object ApprovalResourceFingerprint {
    const val MAX_RESOURCE_BYTES = 10 * 1024 * 1024

    fun readBounded(input: InputStream, maxBytes: Int = MAX_RESOURCE_BYTES): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= maxBytes) { "Файл превышает лимит $maxBytes байт." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies a selected large resource to private storage without holding it all in RAM. */
    fun copyBounded(input: InputStream, target: File, maxBytes: Long): Long {
        require(maxBytes > 0) { "Resource size limit must be positive." }
        var total = 0L
        try {
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= maxBytes) { "Файл превышает лимит $maxBytes байт." }
                    output.write(buffer, 0, count)
                }
            }
            return total
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }
}
