package com.example.tools

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Immutable context representing a single user interaction turn.
 * Binds the unique userTurnId, authoritative transcript, and toolCallId into
 * an immutable decision envelope to prevent stale or race-conditioned tool execution.
 */
data class UserTurnContext(
    val userTurnId: String,
    val transcript: String?,
    val toolCallId: String,
    private val consumedFlag: AtomicBoolean? = null,
    private val executedToolCallIds: MutableSet<String>? = null
) {
    /**
     * Atomically marks this user turn context as consumed by a tool execution.
     * Kept for single-action safety tests.
     */
    fun markConsumed(): Boolean {
        return consumedFlag?.compareAndSet(false, true) ?: true
    }

    val isConsumed: Boolean
        get() = consumedFlag?.get() ?: false

    fun hasExecutedToolCall(id: String): Boolean {
        if (id.isBlank()) return false
        val set = executedToolCallIds ?: return false
        return synchronized(set) { set.contains(id) }
    }

    fun recordToolCallExecuted(id: String): Boolean {
        if (id.isBlank()) return true
        val set = executedToolCallIds ?: return true
        return synchronized(set) { set.add(id) }
    }
}
