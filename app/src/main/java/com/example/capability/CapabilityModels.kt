package com.example.capability

/**
 * Authoritative runtime capability availability status for RAFEL Phase 2.
 */
enum class CapabilityStatus(val label: String) {
    AVAILABLE("Available"),
    NEEDS_PERMISSION("Needs Permission"),
    NEEDS_API_KEY("Needs API Key"),
    NEEDS_INTERNET("Needs Internet"),
    SETUP_REQUIRED("Setup Required"),
    NOT_IMPLEMENTED("Not Implemented"),
    TEMPORARILY_UNAVAILABLE("Temporarily Unavailable")
}

enum class CapabilityCategory(val title: String) {
    AI_VOICE("AI & Voice"),
    VISION_SCREEN("Vision & Screen"),
    COMMUNICATION("Messaging & Calls"),
    DEVICE_CONTROL("Device & System"),
    PRODUCTIVITY("Productivity & Memory"),
    AUTOMATION("Routines & Macros"),
    PRIVACY_SECURITY("Safety & Security"),
    INTEGRATIONS("Apps & Integrations")
}

enum class PermissionType {
    RUNTIME,
    SPECIAL_OVERLAY,
    SPECIAL_ACCESSIBILITY,
    SPECIAL_NOTIFICATION_LISTENER,
    SPECIAL_BATTERY_OPTIMIZATION,
    INTERACTIVE_MEDIA_PROJECTION
}

enum class ImplementationStatus {
    IMPLEMENTED,
    PARTIAL,
    NOT_IMPLEMENTED
}

enum class CapabilitySettingsTarget {
    NONE,
    ASSISTANT_SETTINGS,
    WORK_MESSAGES_SETTINGS,
    MEMORY_DATA_SETTINGS,
    SYSTEM_SECURITY_SETTINGS,
    PERSONAL_SETTINGS,
    COMPOSIO_HUB,
    PRIVACY_DASHBOARD,
    ANDROID_APP_SETTINGS,
    ANDROID_OVERLAY_SETTINGS,
    ANDROID_ACCESSIBILITY_SETTINGS,
    ANDROID_NOTIFICATION_SETTINGS,
    ANDROID_BATTERY_SETTINGS,
    SCREEN_SHARE_HOME,
    API_KEY_DIALOG
}

data class PermissionRequirement(
    val id: String,
    val label: String,
    val manifestPermission: String? = null,
    val permissionType: PermissionType = PermissionType.RUNTIME,
    val optionalForBasicUse: Boolean = false
)

data class PermissionCheckResult(
    val id: String,
    val label: String,
    val permissionType: PermissionType,
    val manifestPermission: String?,
    val isGranted: Boolean,
    val optionalForBasicUse: Boolean,
    val details: String = ""
)

data class CapabilityDefinition(
    val id: String,
    val name: String,
    val description: String,
    val category: CapabilityCategory,
    val requiredPermissions: List<PermissionRequirement> = emptyList(),
    val requiresApiKey: Boolean = false,
    val apiKeyName: String = "Gemini API Key",
    val requiresInternet: Boolean = false,
    val setupRequirements: List<String> = emptyList(),
    val implementationStatus: ImplementationStatus = ImplementationStatus.IMPLEMENTED,
    val sourceModules: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val defaultSettingsTarget: CapabilitySettingsTarget = CapabilitySettingsTarget.NONE
)

data class EvaluatedCapability(
    val definition: CapabilityDefinition,
    val status: CapabilityStatus,
    val statusReason: String,
    val remediationHint: String,
    val permissionResults: List<PermissionCheckResult>,
    val missingPermissions: List<PermissionCheckResult>,
    val apiKeyConfigured: Boolean,
    val internetAvailable: Boolean,
    val setupComplete: Boolean,
    val missingSetupItems: List<String>,
    val settingsTarget: CapabilitySettingsTarget
) {
    val id: String get() = definition.id
    val name: String get() = definition.name
    val description: String get() = definition.description
    val category: CapabilityCategory get() = definition.category
    val isAvailable: Boolean get() = status == CapabilityStatus.AVAILABLE
}

/**
 * Authoritative single-source aggregation of all registered capabilities across the 7 statuses.
 */
data class CapabilityStatusSummary(
    val totalCapabilities: Int,
    val availableCount: Int,
    val needsPermissionCount: Int,
    val needsApiKeyCount: Int,
    val needsInternetCount: Int,
    val setupRequiredCount: Int,
    val notImplementedCount: Int,
    val temporarilyUnavailableCount: Int
) {
    val accountedTotal: Int
        get() = availableCount +
            needsPermissionCount +
            needsApiKeyCount +
            needsInternetCount +
            setupRequiredCount +
            notImplementedCount +
            temporarilyUnavailableCount

    fun countFor(status: CapabilityStatus): Int = when (status) {
        CapabilityStatus.AVAILABLE -> availableCount
        CapabilityStatus.NEEDS_PERMISSION -> needsPermissionCount
        CapabilityStatus.NEEDS_API_KEY -> needsApiKeyCount
        CapabilityStatus.NEEDS_INTERNET -> needsInternetCount
        CapabilityStatus.SETUP_REQUIRED -> setupRequiredCount
        CapabilityStatus.NOT_IMPLEMENTED -> notImplementedCount
        CapabilityStatus.TEMPORARILY_UNAVAILABLE -> temporarilyUnavailableCount
    }
}

/**
 * Single authoritative status aggregation function shared by CapabilityRegistry,
 * SelfAwarenessEngine, and CapabilityCenterScreen. Guarantees every registered capability ID
 * is counted once and only once across the 7 mutually-exclusive CapabilityStatus values.
 */
object CapabilityStatusAggregator {
    fun aggregate(capabilities: List<EvaluatedCapability>): CapabilityStatusSummary {
        val unique = capabilities.distinctBy { it.id }
        var available = 0
        var needsPermission = 0
        var needsApiKey = 0
        var needsInternet = 0
        var setupRequired = 0
        var notImplemented = 0
        var temporarilyUnavailable = 0

        for (cap in unique) {
            when (cap.status) {
                CapabilityStatus.AVAILABLE -> available++
                CapabilityStatus.NEEDS_PERMISSION -> needsPermission++
                CapabilityStatus.NEEDS_API_KEY -> needsApiKey++
                CapabilityStatus.NEEDS_INTERNET -> needsInternet++
                CapabilityStatus.SETUP_REQUIRED -> setupRequired++
                CapabilityStatus.NOT_IMPLEMENTED -> notImplemented++
                CapabilityStatus.TEMPORARILY_UNAVAILABLE -> temporarilyUnavailable++
            }
        }

        return CapabilityStatusSummary(
            totalCapabilities = unique.size,
            availableCount = available,
            needsPermissionCount = needsPermission,
            needsApiKeyCount = needsApiKey,
            needsInternetCount = needsInternet,
            setupRequiredCount = setupRequired,
            notImplementedCount = notImplemented,
            temporarilyUnavailableCount = temporarilyUnavailable
        )
    }
}

data class SelfAwarenessReport(
    val evaluatedAtMs: Long,
    val capabilities: List<EvaluatedCapability>,
    val summary: CapabilityStatusSummary,
    val isInternetAvailable: Boolean,
    val isGeminiApiKeyConfigured: Boolean,
    val isCloudInferenceEnabled: Boolean,
    val isComposioKeyConfigured: Boolean
) {
    val availableCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.AVAILABLE }

    val needsPermissionCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.NEEDS_PERMISSION }

    val needsApiKeyCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.NEEDS_API_KEY }

    val needsInternetCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.NEEDS_INTERNET }

    val setupRequiredCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.SETUP_REQUIRED }

    val notImplementedCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.NOT_IMPLEMENTED }

    val temporarilyUnavailableCapabilities: List<EvaluatedCapability>
        get() = capabilities.filter { it.status == CapabilityStatus.TEMPORARILY_UNAVAILABLE }

    fun findById(id: String): EvaluatedCapability? =
        capabilities.firstOrNull { it.id == id }
}
