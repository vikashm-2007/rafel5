package com.example.tools

/**
 * Canonical Phase 3 execution status for all RAFEL real-world tools and device actions.
 * Guarantees RAFEL never masks failures, missing permissions, or unverified drafts as complete success.
 */
enum class ActionStatus {
    SUCCESS,
    PARTIAL_SUCCESS,
    NEEDS_CONFIRMATION,
    NEEDS_PERMISSION,
    FAILED
}

/**
 * Explicit WhatsApp delivery lifecycle state so RAFEL never claims a message was sent
 * when only a chat or pre-filled draft was opened.
 */
enum class WhatsAppActionState {
    OPENED,
    READY_TO_SEND,
    SENT,
    FAILED
}

data class ActionResult(
    val status: ActionStatus,
    val toolName: String,
    val summary: String,
    val rawOutput: String = summary,
    val missingPermission: String? = null,
    val confirmationId: String? = null,
    val whatsAppState: WhatsAppActionState? = null,
    val verificationDetail: String? = null
) {
    fun toLegacyString(): String = rawOutput

    /**
     * Converts raw machine-prefixed results into honest, conversational user-facing feedback
     * while preserving exact truthfulness about confirmation, permissions, drafts, and failures.
     */
    fun toUserFacingMessage(): String {
        val cleaned = rawOutput
            .removePrefix("SUCCESS: ")
            .removePrefix("PARTIAL_SUCCESS: ")
            .removePrefix("NEEDS_CONFIRMATION: ")
            .removePrefix("NEEDS_PERMISSION: ")
            .removePrefix("PERMISSION_DENIED: ")
            .removePrefix("PERMISSION_REQUIRED: ")
            .removePrefix("NOT_INSTALLED: ")
            .removePrefix("NOT_FOUND: ")
            .removePrefix("AMBIGUOUS: ")
            .removePrefix("ERROR: ")
            .removePrefix("FAILED: ")
            .removePrefix("DENIED: ")
            .removePrefix("LIMITATION: ")
            .removePrefix("OPENED: ")
            .removePrefix("READY_TO_SEND: ")
            .removePrefix("SENT: ")
            .removePrefix("CALL_INITIATED: ")
            .removePrefix("DIALER_FALLBACK: ")
            .removePrefix("DIALER_OPENED: ")
            .removePrefix("SCREEN_SHARE_INACTIVE: ")
            .removePrefix("ACCESSIBILITY_OFF: ")
            .removePrefix("CLIPBOARD_TEXT: ")
            .removePrefix("CLIPBOARD_EMPTY: ")
            .removePrefix("CLIPBOARD_RESTRICTED: ")
            .removePrefix("EMPTY: ")
            .trim()
        return cleaned.ifBlank { summary }
    }

    companion object {
        fun fromRawOutput(toolName: String, raw: String): ActionResult {
            val trimmed = raw.trim()
            val lower = trimmed.lowercase()

            val waState: WhatsAppActionState? = if (
                toolName in setOf("sendWhatsAppMessage", "composeMessage", "confirmPendingAction") &&
                (lower.contains("whatsapp") || trimmed.startsWith("OPENED:") ||
                    trimmed.startsWith("READY_TO_SEND:") || trimmed.startsWith("SENT:"))
            ) {
                when {
                    trimmed.startsWith("SENT:") ||
                        trimmed.startsWith("SUCCESS: Message verified and sent on WhatsApp") ||
                        trimmed.startsWith("SUCCESS: Message sent on WhatsApp") -> WhatsAppActionState.SENT
                    trimmed.startsWith("READY_TO_SEND:") ||
                        lower.contains("draft") ||
                        lower.contains("tap send") -> WhatsAppActionState.READY_TO_SEND
                    trimmed.startsWith("OPENED:") ||
                        trimmed.startsWith("SUCCESS: WhatsApp chat opened") -> WhatsAppActionState.OPENED
                    trimmed.startsWith("NOT_INSTALLED:") ||
                        trimmed.startsWith("NOT_FOUND:") ||
                        trimmed.startsWith("PERMISSION_DENIED:") ||
                        trimmed.startsWith("PERMISSION_REQUIRED:") ||
                        trimmed.startsWith("ERROR:") ||
                        trimmed.startsWith("FAILED:") -> WhatsAppActionState.FAILED
                    else -> null
                }
            } else null

            val status = when {
                trimmed.startsWith("NEEDS_CONFIRMATION:") ||
                    trimmed.startsWith("AMBIGUOUS:") ||
                    (lower.contains("please confirm") && !trimmed.startsWith("ERROR:") && !trimmed.startsWith("FAILED:")) ->
                    ActionStatus.NEEDS_CONFIRMATION

                trimmed.startsWith("NEEDS_PERMISSION:") ||
                    trimmed.startsWith("PERMISSION_DENIED:") ||
                    trimmed.startsWith("PERMISSION_REQUIRED:") ||
                    trimmed.startsWith("SCREEN_SHARE_INACTIVE:") ||
                    trimmed.startsWith("ACCESSIBILITY_OFF:") ||
                    trimmed.startsWith("CLIPBOARD_RESTRICTED:") ->
                    ActionStatus.NEEDS_PERMISSION

                trimmed.startsWith("PARTIAL_SUCCESS:") ||
                    trimmed.startsWith("READY_TO_SEND:") ||
                    trimmed.startsWith("DIALER_FALLBACK:") ||
                    trimmed.startsWith("LIMITATION:") ||
                    (trimmed.startsWith("DIALER_OPENED:") && lower.contains("fallback")) ||
                    (lower.contains("draft") && lower.contains("tap send")) ->
                    ActionStatus.PARTIAL_SUCCESS

                trimmed.startsWith("ERROR:") ||
                    trimmed.startsWith("FAILED:") ||
                    trimmed.startsWith("RESTRICTED:") ||
                    trimmed.startsWith("DENIED:") ||
                    trimmed.startsWith("NOT_INSTALLED:") ||
                    trimmed.startsWith("NOT_FOUND:") ||
                    trimmed.startsWith("Error:") ||
                    lower.startsWith("error executing ") ||
                    trimmed.startsWith("Unable to ") ||
                    trimmed.startsWith("Failed to ") ||
                    trimmed.startsWith("Torch unavailable") ||
                    lower.startsWith("tool request rejected") ||
                    lower.startsWith("denied:") ->
                    ActionStatus.FAILED

                else -> ActionStatus.SUCCESS
            }

            val missingPerm = when {
                trimmed.contains("READ_CONTACTS") -> android.Manifest.permission.READ_CONTACTS
                trimmed.contains("CALL_PHONE") -> android.Manifest.permission.CALL_PHONE
                trimmed.contains("SEND_SMS") -> android.Manifest.permission.SEND_SMS
                trimmed.contains("CAMERA") -> android.Manifest.permission.CAMERA
                trimmed.contains("RECORD_AUDIO") -> android.Manifest.permission.RECORD_AUDIO
                trimmed.contains("POST_NOTIFICATIONS") -> android.Manifest.permission.POST_NOTIFICATIONS
                trimmed.contains("READ_CALL_LOG") -> android.Manifest.permission.READ_CALL_LOG
                trimmed.contains("READ_PHONE_STATE") -> android.Manifest.permission.READ_PHONE_STATE
                trimmed.contains("ACCESS_FINE_LOCATION") || trimmed.contains("Location permission") ->
                    android.Manifest.permission.ACCESS_FINE_LOCATION
                trimmed.contains("BLUETOOTH_CONNECT") -> android.Manifest.permission.BLUETOOTH_CONNECT
                trimmed.contains("WRITE_SETTINGS") || trimmed.contains("Modify System Settings") ->
                    android.Manifest.permission.WRITE_SETTINGS
                else -> null
            }

            return ActionResult(
                status = status,
                toolName = toolName,
                summary = trimmed,
                rawOutput = trimmed,
                missingPermission = missingPerm,
                whatsAppState = waState
            )
        }
    }
}
