package com.example.messaging

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.messaging.model.AppPlatform
import com.example.messaging.model.ComposeResult
import com.example.messaging.registry.MessagingCapabilityRegistry
import com.example.notification.RafelNotificationListenerService
import com.example.phone.PhoneControlManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MessagingHub(private val context: Context) {

    private val registry = MessagingCapabilityRegistry.getInstance()
    private val phoneManager = PhoneControlManager(context)

    suspend fun composeMessage(
        platformName: String,
        recipientName: String,
        messageText: String
    ): String = withContext(Dispatchers.IO) {
        val adapter = registry.findAdapterByName(platformName)
        val platform = adapter.platform

        // 1. Check if the app is installed
        if (!adapter.isInstalled(context)) {
            return@withContext "NOT_INSTALLED: ${platform.displayName} aapke phone par installed nahi hai. Please Google Play Store se install karein."
        }

        // 2. Resolve Contact Recipient if direct phone/contact supported
        var resolvedPhone: String? = null
        var effectiveRecipientName = recipientName.trim()

        val isRawNumber = effectiveRecipientName.replace(Regex("[^0-9+]"), "").length >= 3 &&
                effectiveRecipientName.matches(Regex("^[0-9+\\-*#\\s()]+$"))

        if (adapter.getCapability(context).supportsDirectPhoneRecipient) {
            if (isRawNumber) {
                resolvedPhone = effectiveRecipientName
            } else {
                val hasContactsPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CONTACTS
                ) == PackageManager.PERMISSION_GRANTED

                if (!hasContactsPermission) {
                    return@withContext "PERMISSION_DENIED: READ_CONTACTS permission zaroori hai '${effectiveRecipientName}' ka contact number dhundhne ke liye."
                }
                val matches = phoneManager.findContacts(effectiveRecipientName)
                if (matches.isEmpty()) {
                    return@withContext "NOT_FOUND: '${effectiveRecipientName}' naam ka koi contact nahi mila. Please naam ya spelling check karein."
                }
                if (matches.size > 1) {
                    val summary = matches.take(3).joinToString("; ") { pair ->
                        val cleanNum = pair.second.replace(Regex("[^0-9+]"), "")
                        val masked = if (cleanNum.length > 4) "***${cleanNum.takeLast(4)}" else "***"
                        "${pair.first} ($masked)"
                    }
                    return@withContext "AMBIGUOUS: '${effectiveRecipientName}' ke ${matches.size} contacts mile: $summary. Aap kisse message bhejna chahte hain?"
                }
                effectiveRecipientName = matches.first().first
                resolvedPhone = matches.first().second
            }
        }

        // 3. Delegate to Adapter
        val result = adapter.composeMessage(
            context = context,
            recipientName = effectiveRecipientName,
            phoneNumber = resolvedPhone,
            message = messageText
        )

        return@withContext when (result) {
            is ComposeResult.DraftPrepared -> {
                "SUCCESS: ${result.explanation}"
            }
            is ComposeResult.AppOpenedWithLimitation -> {
                "LIMITATION: ${result.explanation}"
            }
            is ComposeResult.NotInstalled -> {
                "NOT_INSTALLED: ${result.platform.displayName} is not installed."
            }
            is ComposeResult.AmbiguousRecipient -> {
                "AMBIGUOUS: ${result.promptText}"
            }
            is ComposeResult.PermissionDenied -> {
                "PERMISSION_DENIED: ${result.message}"
            }
            is ComposeResult.Error -> {
                "ERROR: ${result.errorMessage}"
            }
        }
    }

    suspend fun readRecentMessages(
        platformName: String? = null,
        limit: Int = 3
    ): String = withContext(Dispatchers.IO) {
        val hasNotificationAccess = RafelNotificationListenerService.isNotificationAccessGranted(context)
        if (!hasNotificationAccess) {
            return@withContext "PERMISSION_REQUIRED: Notification access enabled nahi hai. Naye messages sunne ke liye Settings mein jakar Rafel ko Notification access dein."
        }

        if (RafelNotificationListenerService.isReadingPaused(context)) {
            return@withContext "PAUSED: Message reading abhi paused hai. Settings se resume kar sakte hain."
        }

        val platform = if (!platformName.isNullOrBlank()) AppPlatform.fromUserQuery(platformName) else null
        val messages = RafelNotificationListenerService.getRecentMessages(platform, limit)

        if (messages.isEmpty()) {
            val appLabel = platform?.displayName ?: "kisi bhi app"
            return@withContext "EMPTY: Abhi $appLabel se koi naya unread message notification nahi hai."
        }

        val sb = StringBuilder()
        if (platform != null) {
            sb.append("${platform.displayName} ke naye messages:\n")
        } else {
            sb.append("Aapke naye message notifications:\n")
        }

        messages.forEachIndexed { index, item ->
            val sender = item.senderName
            val text = item.previewText
            val app = item.platform.displayName
            val groupInfo = if (item.isGroup && !item.groupTitle.isNullOrBlank()) " (${item.groupTitle})" else ""
            sb.append("${index + 1}. $sender$groupInfo [$app]: \"$text\"\n")
        }

        sb.append("(Note: Yeh notification preview hai. Poora chat dekhne ke liye app khol sakte hain).")
        return@withContext sb.toString().trim()
    }

    suspend fun explainLastMessage(customText: String? = null): String = withContext(Dispatchers.IO) {
        val targetText = if (!customText.isNullOrBlank()) {
            customText
        } else {
            val last = RafelNotificationListenerService.getLatestMessage()
            last?.previewText
        }

        if (targetText.isNullOrBlank()) {
            return@withContext "Samjhane ke liye koi recent message nahi mila. Kripya message text specify karein."
        }

        return@withContext "Message content: \"$targetText\". Iska saral matlab yeh hai ki sender aapse yeh kehna chahta hai."
    }

    fun clearMessageCache(): String {
        RafelNotificationListenerService.clearNotifications()
        return "Message notifications cache cleanly clear kar diya gaya hai."
    }

    fun configureAutoReply(
        mode: String,
        customMessage: String? = null,
        skipGroups: Boolean? = null
    ): String {
        val manager = AutoReplyManager(context)
        val parsed = when (mode.trim().lowercase()) {
            "off", "band", "disable", "stop", "none" -> AutoReplyMode.OFF
            "driving", "drive", "car", "bike" -> AutoReplyMode.DRIVING
            "busy", "meeting", "work" -> AutoReplyMode.BUSY
            "custom", "on", "enable", "start" -> AutoReplyMode.CUSTOM
            else -> AutoReplyMode.fromId(mode)
        }
        manager.setMode(parsed)
        if (!customMessage.isNullOrBlank()) {
            manager.setCustomTemplate(customMessage)
        }
        if (skipGroups != null) {
            manager.setSkipGroupsEnabled(skipGroups)
        }
        if (parsed == AutoReplyMode.OFF) {
            return "SUCCESS: WhatsApp/Messages auto-reply band kar diya gaya hai."
        }
        val activeTemplate = manager.resolveActiveReplyText()
        val groupNote = if (manager.isSkipGroupsEnabled()) "Groups ko skip kiya jayega." else "Groups mein bhi auto-reply active hai."
        val permNote = if (!RafelNotificationListenerService.isNotificationAccessGranted(context)) {
            " Note: Notification Access enable karna zaroori hai."
        } else {
            ""
        }
        return "SUCCESS: Auto-reply '${parsed.displayName}' par ON ho gaya. Message: \"$activeTemplate\". $groupNote$permNote"
    }

    suspend fun summarizeGroupMessages(groupName: String? = null): String = withContext(Dispatchers.IO) {
        val hasAccess = RafelNotificationListenerService.isNotificationAccessGranted(context)
        if (!hasAccess) {
            return@withContext "PERMISSION_REQUIRED: Group messages summarize karne ke liye Settings mein Notification Access enable karein."
        }
        val groupMsgs = RafelNotificationListenerService.getGroupMessages(groupQuery = groupName, limit = 25)
        if (groupMsgs.isEmpty()) {
            val target = if (groupName.isNullOrBlank()) "kisi bhi group" else "'$groupName' group"
            return@withContext "EMPTY: Abhi $target ka koi recent unread message notification nahi mila."
        }
        val grouped = groupMsgs.groupBy { it.groupTitle?.takeIf { t -> t.isNotBlank() } ?: it.senderName }
        val sb = StringBuilder()
        sb.append("Group Summary Digest (${groupMsgs.size} messages across ${grouped.size} group(s)):\n")
        grouped.entries.take(5).forEach { (grpTitle, msgs) ->
            val uniqueSenders = msgs.map { it.senderName }.distinct().take(4).joinToString(", ")
            sb.append("• $grpTitle (${msgs.size} msgs, from: $uniqueSenders):\n")
            msgs.take(3).forEach { item ->
                sb.append("   - ${item.senderName}: \"${item.previewText.take(100)}\"\n")
            }
        }
        sb.toString().trim()
    }
}
