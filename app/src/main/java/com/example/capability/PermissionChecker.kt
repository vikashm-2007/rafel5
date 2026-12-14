package com.example.capability

import android.Manifest
import android.content.Context
import android.os.Build
import com.example.screen.ScreenCaptureManager
import com.example.util.PermissionHelper

/**
 * Passive, read-only Android permission checker for RAFEL Phase 2.
 * Checks both runtime permissions and special OS permissions using existing
 * PermissionHelper and manager states without ever requesting permissions automatically.
 */
class PermissionChecker(private val context: Context) {

    private val appContext: Context = context.applicationContext ?: context

    fun checkRequirement(req: PermissionRequirement): PermissionCheckResult {
        val granted = when (req.permissionType) {
            PermissionType.RUNTIME -> checkRuntimeRequirement(req)
            PermissionType.SPECIAL_OVERLAY -> PermissionHelper.isOverlayGranted(appContext)
            PermissionType.SPECIAL_ACCESSIBILITY -> PermissionHelper.isAccessibilityEnabled(appContext)
            PermissionType.SPECIAL_NOTIFICATION_LISTENER -> PermissionHelper.isNotificationAccessGranted(appContext)
            PermissionType.SPECIAL_BATTERY_OPTIMIZATION -> PermissionHelper.isBatteryOptimizationIgnored(appContext)
            PermissionType.INTERACTIVE_MEDIA_PROJECTION -> ScreenCaptureManager.getInstance(appContext).isSharingFlow.value
        }

        val detail = if (granted) {
            "Granted"
        } else {
            when (req.permissionType) {
                PermissionType.RUNTIME -> "Runtime permission '${req.label}' is not granted"
                PermissionType.SPECIAL_OVERLAY -> "Display over other apps (Overlay) is disabled"
                PermissionType.SPECIAL_ACCESSIBILITY -> "Rafel Accessibility Service is disabled in Android Settings"
                PermissionType.SPECIAL_NOTIFICATION_LISTENER -> "Notification Access Listener is disabled"
                PermissionType.SPECIAL_BATTERY_OPTIMIZATION -> "Battery optimization is still restricting background execution"
                PermissionType.INTERACTIVE_MEDIA_PROJECTION -> "Requires interactive Screen Share consent on Home screen"
            }
        }

        return PermissionCheckResult(
            id = req.id,
            label = req.label,
            permissionType = req.permissionType,
            manifestPermission = req.manifestPermission,
            isGranted = granted,
            optionalForBasicUse = req.optionalForBasicUse,
            details = detail
        )
    }

    fun checkAll(requirements: List<PermissionRequirement>): List<PermissionCheckResult> =
        requirements.map { checkRequirement(it) }

    fun hasMicrophonePermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.RECORD_AUDIO)

    fun hasCameraPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.CAMERA)

    fun hasNotificationsPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PermissionHelper.isPermissionGranted(appContext, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

    fun hasContactsPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.READ_CONTACTS)

    fun hasSmsPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.SEND_SMS)

    fun hasCallPhonePermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.CALL_PHONE)

    fun hasLocationPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ||
            PermissionHelper.isPermissionGranted(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun hasPhoneStatePermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.READ_PHONE_STATE)

    fun hasCallLogPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.READ_CALL_LOG)

    fun hasAnswerCallsPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PermissionHelper.isPermissionGranted(appContext, Manifest.permission.ANSWER_PHONE_CALLS)
        } else {
            true
        }

    fun hasBluetoothPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PermissionHelper.isPermissionGranted(appContext, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            PermissionHelper.isPermissionGranted(appContext, Manifest.permission.BLUETOOTH)
        }

    fun hasCalendarPermission(): Boolean =
        PermissionHelper.isPermissionGranted(appContext, Manifest.permission.READ_CALENDAR)

    fun isOverlayGranted(): Boolean = PermissionHelper.isOverlayGranted(appContext)

    fun isAccessibilityEnabled(): Boolean = PermissionHelper.isAccessibilityEnabled(appContext)

    fun isNotificationAccessGranted(): Boolean = PermissionHelper.isNotificationAccessGranted(appContext)

    fun isBatteryOptimizationIgnored(): Boolean = PermissionHelper.isBatteryOptimizationIgnored(appContext)

    fun isScreenCaptureActive(): Boolean = ScreenCaptureManager.getInstance(appContext).isSharingFlow.value

    private fun checkRuntimeRequirement(req: PermissionRequirement): Boolean {
        return when (req.id) {
            "mic" -> hasMicrophonePermission()
            "camera" -> hasCameraPermission()
            "notifications" -> hasNotificationsPermission()
            "contacts" -> hasContactsPermission()
            "sms" -> hasSmsPermission()
            "calls" -> hasCallPhonePermission()
            "location" -> hasLocationPermission()
            "phone_state" -> hasPhoneStatePermission()
            "call_logs" -> hasCallLogPermission()
            "answer_calls" -> hasAnswerCallsPermission()
            "bluetooth" -> hasBluetoothPermission()
            "calendar" -> hasCalendarPermission()
            else -> {
                val perm = req.manifestPermission ?: return true
                PermissionHelper.isPermissionGranted(appContext, perm)
            }
        }
    }

    companion object {
        val MIC = PermissionRequirement(
            id = "mic",
            label = "Microphone",
            manifestPermission = Manifest.permission.RECORD_AUDIO,
            permissionType = PermissionType.RUNTIME
        )
        val CAMERA = PermissionRequirement(
            id = "camera",
            label = "Camera",
            manifestPermission = Manifest.permission.CAMERA,
            permissionType = PermissionType.RUNTIME
        )
        val NOTIFICATIONS = PermissionRequirement(
            id = "notifications",
            label = "Notifications",
            manifestPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.POST_NOTIFICATIONS
            } else null,
            permissionType = PermissionType.RUNTIME
        )
        val CONTACTS = PermissionRequirement(
            id = "contacts",
            label = "Contacts",
            manifestPermission = Manifest.permission.READ_CONTACTS,
            permissionType = PermissionType.RUNTIME
        )
        val CONTACTS_OPTIONAL = CONTACTS.copy(optionalForBasicUse = true)
        val SMS = PermissionRequirement(
            id = "sms",
            label = "Send SMS",
            manifestPermission = Manifest.permission.SEND_SMS,
            permissionType = PermissionType.RUNTIME
        )
        val CALLS = PermissionRequirement(
            id = "calls",
            label = "Make Calls",
            manifestPermission = Manifest.permission.CALL_PHONE,
            permissionType = PermissionType.RUNTIME
        )
        val LOCATION = PermissionRequirement(
            id = "location",
            label = "Location",
            manifestPermission = Manifest.permission.ACCESS_FINE_LOCATION,
            permissionType = PermissionType.RUNTIME
        )
        val PHONE_STATE = PermissionRequirement(
            id = "phone_state",
            label = "Phone State",
            manifestPermission = Manifest.permission.READ_PHONE_STATE,
            permissionType = PermissionType.RUNTIME
        )
        val CALL_LOGS = PermissionRequirement(
            id = "call_logs",
            label = "Call Logs",
            manifestPermission = Manifest.permission.READ_CALL_LOG,
            permissionType = PermissionType.RUNTIME
        )
        val OVERLAY = PermissionRequirement(
            id = "overlay",
            label = "Display Over Other Apps",
            manifestPermission = Manifest.permission.SYSTEM_ALERT_WINDOW,
            permissionType = PermissionType.SPECIAL_OVERLAY
        )
        val ACCESSIBILITY = PermissionRequirement(
            id = "accessibility",
            label = "Accessibility Service",
            permissionType = PermissionType.SPECIAL_ACCESSIBILITY
        )
        val ACCESSIBILITY_OPTIONAL = ACCESSIBILITY.copy(optionalForBasicUse = true)
        val NOTIFICATION_LISTENER = PermissionRequirement(
            id = "notification_listener",
            label = "Notification Access",
            permissionType = PermissionType.SPECIAL_NOTIFICATION_LISTENER
        )
        val NOTIFICATION_LISTENER_OPTIONAL = NOTIFICATION_LISTENER.copy(optionalForBasicUse = true)
        val MEDIA_PROJECTION = PermissionRequirement(
            id = "screen_capture_consent",
            label = "Screen Share Consent",
            permissionType = PermissionType.INTERACTIVE_MEDIA_PROJECTION
        )
    }
}
