package com.example.composio

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.util.Locale

enum class ComposioAppCategory(val label: String) {
    SOCIAL("Social"),
    GOOGLE("Google"),
    MEDIA("Media"),
    PRODUCTIVITY("Work & Dev")
}

data class ComposioToolkitSpec(
    val slug: String,
    val displayName: String,
    val category: ComposioAppCategory,
    val description: String,
    val androidPackages: List<String>,
    val aliases: List<String>,
    val sampleActions: List<String>
)

data class ComposioConnectedAccount(
    val id: String,
    val toolkitSlug: String,
    val status: String,
    val authConfigId: String? = null
) {
    val isActive: Boolean
        get() = status.equals("ACTIVE", ignoreCase = true) ||
            status.equals("CONNECTED", ignoreCase = true)

    val isPending: Boolean
        get() = status.equals("INITIATED", ignoreCase = true) ||
            status.equals("PENDING", ignoreCase = true)
}

data class ComposioDeviceApp(
    val spec: ComposioToolkitSpec,
    val isInstalledOnDevice: Boolean,
    val installedPackageName: String?,
    val connectedAccount: ComposioConnectedAccount?
) {
    val isConnected: Boolean
        get() = connectedAccount?.isActive == true

    val isPending: Boolean
        get() = connectedAccount?.isPending == true
}

/**
 * Maps installed Android apps (YouTube, WhatsApp, Instagram, Gmail, Spotify, Telegram, etc.)
 * to their official Composio v3 toolkit slugs without requiring QUERY_ALL_PACKAGES.
 */
object ComposioAppCatalog {

    val TOOLKITS: List<ComposioToolkitSpec> = listOf(
        ComposioToolkitSpec(
            slug = "youtube",
            displayName = "YouTube",
            category = ComposioAppCategory.MEDIA,
            description = "Search videos, manage playlists, subscriptions & channel activity",
            androidPackages = listOf("com.google.android.youtube"),
            aliases = listOf("youtube", "you tube", "yt", "यूट्यूब", "यू ट्यूब"),
            sampleActions = listOf("YOUTUBE_SEARCH_YOU_TUBE", "YOUTUBE_LIST_USER_SUBSCRIPTIONS")
        ),
        ComposioToolkitSpec(
            slug = "whatsapp",
            displayName = "WhatsApp",
            category = ComposioAppCategory.SOCIAL,
            description = "Connect WhatsApp account for messaging workflows & templates",
            androidPackages = listOf("com.whatsapp", "com.whatsapp.w4b"),
            aliases = listOf(
                "whatsapp", "wa", "whats app", "what s app", "watsapp", "whatsapp business",
                "व्हाट्सएप", "व्हाट्सऐप", "वॉट्सऐप", "वाट्सएप", "व्हाट्स ऐप"
            ),
            sampleActions = listOf("WHATSAPP_SEND_MESSAGE", "WHATSAPP_GET_BUSINESS_PROFILE")
        ),
        ComposioToolkitSpec(
            slug = "instagram",
            displayName = "Instagram",
            category = ComposioAppCategory.SOCIAL,
            description = "View posts, media insights, comments & publish updates",
            androidPackages = listOf("com.instagram.android"),
            aliases = listOf("instagram", "insta", "ig", "इंस्टाग्राम", "इंस्टा", "इन्स्टा"),
            sampleActions = listOf("INSTAGRAM_GET_USER_MEDIA", "INSTAGRAM_GET_USER_INFO")
        ),
        ComposioToolkitSpec(
            slug = "gmail",
            displayName = "Gmail",
            category = ComposioAppCategory.GOOGLE,
            description = "Read inbox, draft replies, search threads & send emails",
            androidPackages = listOf("com.google.android.gm"),
            aliases = listOf("gmail", "email", "mail", "जीमेल", "ईमेल"),
            sampleActions = listOf("GMAIL_FETCH_EMAILS", "GMAIL_SEND_EMAIL")
        ),
        ComposioToolkitSpec(
            slug = "googlecalendar",
            displayName = "Google Calendar",
            category = ComposioAppCategory.GOOGLE,
            description = "Check schedule, create meetings & manage reminders",
            androidPackages = listOf("com.google.android.calendar"),
            aliases = listOf("google calendar", "calendar", "googlecalendar", "कैलेंडर"),
            sampleActions = listOf("GOOGLECALENDAR_LIST_EVENTS", "GOOGLECALENDAR_CREATE_EVENT")
        ),
        ComposioToolkitSpec(
            slug = "googledrive",
            displayName = "Google Drive",
            category = ComposioAppCategory.GOOGLE,
            description = "Find files, organize folders & access cloud documents",
            androidPackages = listOf("com.google.android.apps.docs"),
            aliases = listOf("google drive", "drive", "googledrive", "ड्राइव"),
            sampleActions = listOf("GOOGLEDRIVE_FIND_FILE", "GOOGLEDRIVE_LIST_FILES")
        ),
        ComposioToolkitSpec(
            slug = "googlesheets",
            displayName = "Google Sheets",
            category = ComposioAppCategory.GOOGLE,
            description = "Read spreadsheets, append rows & update trackers",
            androidPackages = listOf("com.google.android.apps.docs.editors.sheets"),
            aliases = listOf("google sheets", "sheets", "googlesheets", "शीट्स"),
            sampleActions = listOf("GOOGLESHEETS_BATCH_GET", "GOOGLESHEETS_BATCH_UPDATE")
        ),
        ComposioToolkitSpec(
            slug = "googledocs",
            displayName = "Google Docs",
            category = ComposioAppCategory.GOOGLE,
            description = "Create notes, read documents & draft content",
            androidPackages = listOf("com.google.android.apps.docs.editors.docs"),
            aliases = listOf("google docs", "docs", "googledocs", "डॉक्स"),
            sampleActions = listOf("GOOGLEDOCS_CREATE_DOCUMENT", "GOOGLEDOCS_GET_DOCUMENT_BY_ID")
        ),
        ComposioToolkitSpec(
            slug = "spotify",
            displayName = "Spotify",
            category = ComposioAppCategory.MEDIA,
            description = "Control playlists, search tracks & view listening queue",
            androidPackages = listOf("com.spotify.music"),
            aliases = listOf("spotify", "स्पॉटिफाई"),
            sampleActions = listOf("SPOTIFY_SEARCH_FOR_ITEM", "SPOTIFY_GET_CURRENTLY_PLAYING_TRACK")
        ),
        ComposioToolkitSpec(
            slug = "telegram",
            displayName = "Telegram",
            category = ComposioAppCategory.SOCIAL,
            description = "Send updates, read bot chats & manage channels",
            androidPackages = listOf("org.telegram.messenger", "org.thunderdog.challegram"),
            aliases = listOf("telegram", "tg", "टेलीग्राम"),
            sampleActions = listOf("TELEGRAM_SEND_MESSAGE", "TELEGRAM_GET_UPDATES")
        ),
        ComposioToolkitSpec(
            slug = "twitter",
            displayName = "X (Twitter)",
            category = ComposioAppCategory.SOCIAL,
            description = "Post tweets, read mentions & search trending topics",
            androidPackages = listOf("com.twitter.android"),
            aliases = listOf("twitter", "x", "ट्विटर"),
            sampleActions = listOf("TWITTER_CREATION_OF_A_POST", "TWITTER_RECENT_SEARCH")
        ),
        ComposioToolkitSpec(
            slug = "linkedin",
            displayName = "LinkedIn",
            category = ComposioAppCategory.SOCIAL,
            description = "Share posts & check profile details",
            androidPackages = listOf("com.linkedin.android"),
            aliases = listOf("linkedin", "लिंक्डइन"),
            sampleActions = listOf("LINKEDIN_GET_MY_INFO", "LINKEDIN_CREATE_LINKED_IN_POST")
        ),
        ComposioToolkitSpec(
            slug = "reddit",
            displayName = "Reddit",
            category = ComposioAppCategory.SOCIAL,
            description = "Browse subreddits, search posts & save discussions",
            androidPackages = listOf("com.reddit.frontpage"),
            aliases = listOf("reddit", "रेडिट"),
            sampleActions = listOf("REDDIT_RETRIEVE_REDDIT_POST", "REDDIT_SEARCH_ACROSS_SUBREDDITS")
        ),
        ComposioToolkitSpec(
            slug = "discord",
            displayName = "Discord",
            category = ComposioAppCategory.SOCIAL,
            description = "Manage server channels & messages via Composio",
            androidPackages = listOf("com.discord"),
            aliases = listOf("discord", "डिस्कॉर्ड"),
            sampleActions = listOf("DISCORD_LIST_MY_GUILDS")
        ),
        ComposioToolkitSpec(
            slug = "slack",
            displayName = "Slack",
            category = ComposioAppCategory.PRODUCTIVITY,
            description = "Read channels, send team messages & search workspace",
            androidPackages = listOf("com.Slack"),
            aliases = listOf("slack", "स्लैक"),
            sampleActions = listOf("SLACK_SENDS_A_MESSAGE_TO_A_SLACK_CHANNEL", "SLACK_LIST_ALL_SLACK_TEAM_CHANNELS_WITH_VARIOUS_FILTERS")
        ),
        ComposioToolkitSpec(
            slug = "notion",
            displayName = "Notion",
            category = ComposioAppCategory.PRODUCTIVITY,
            description = "Search pages, create notes & update workspace databases",
            androidPackages = listOf("notion.id"),
            aliases = listOf("notion", "नोशन"),
            sampleActions = listOf("NOTION_SEARCH_NOTION_PAGE", "NOTION_CREATE_NOTION_PAGE")
        ),
        ComposioToolkitSpec(
            slug = "github",
            displayName = "GitHub",
            category = ComposioAppCategory.PRODUCTIVITY,
            description = "List repos, check issues, pull requests & star projects",
            androidPackages = listOf("com.github.android"),
            aliases = listOf("github", "गिटहब"),
            sampleActions = listOf("GITHUB_LIST_REPOSITORIES_FOR_THE_AUTHENTICATED_USER", "GITHUB_CREATE_AN_ISSUE")
        ),
        ComposioToolkitSpec(
            slug = "dropbox",
            displayName = "Dropbox",
            category = ComposioAppCategory.PRODUCTIVITY,
            description = "Browse cloud files & share links",
            androidPackages = listOf("com.dropbox.android"),
            aliases = listOf("dropbox", "ड्रॉपबॉक्स"),
            sampleActions = listOf("DROPBOX_LIST_FILES_IN_FOLDER")
        ),
        ComposioToolkitSpec(
            slug = "trello",
            displayName = "Trello",
            category = ComposioAppCategory.PRODUCTIVITY,
            description = "Manage boards, lists & task cards",
            androidPackages = listOf("com.trello"),
            aliases = listOf("trello", "ट्रेलो"),
            sampleActions = listOf("TRELLO_GET_MEMBERS_BOARDS_BY_ID_MEMBER")
        )
    )

    fun findToolkit(queryOrSlug: String): ComposioToolkitSpec? {
        val clean = queryOrSlug.trim()
            .lowercase(Locale.ROOT)
            .replace("'", " ")
            .replace("’", " ")
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\s_]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (clean.isBlank()) return null

        TOOLKITS.firstOrNull { it.slug.equals(clean, ignoreCase = true) }?.let { return it }
        TOOLKITS.firstOrNull { spec ->
            spec.displayName.equals(clean, ignoreCase = true) ||
                spec.aliases.any { it.equals(clean, ignoreCase = true) }
        }?.let { return it }

        return TOOLKITS.firstOrNull { spec ->
            spec.aliases.any { alias -> clean.contains(alias) && alias.length >= 2 } ||
                clean.contains(spec.slug)
        }
    }

    /**
     * Scans launchable apps installed on this Android device using Play-compliant MAIN/LAUNCHER
     * and manifest <queries> visibility, then pairs them with Composio toolkits and live connections.
     */
    fun scanDeviceApps(
        context: Context,
        connectedBySlug: Map<String, ComposioConnectedAccount> = emptyMap()
    ): List<ComposioDeviceApp> {
        val pm = context.packageManager
        val discoveredPackages = mutableSetOf<String>()

        try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = pm.queryIntentActivities(launcherIntent, 0)
            activities.forEach { info ->
                info.activityInfo?.packageName?.let { discoveredPackages.add(it) }
            }
        } catch (_: Exception) {
            // Fall through to individual package checks
        }

        return TOOLKITS.map { spec ->
            val matchedPkg = spec.androidPackages.firstOrNull { pkg ->
                pkg in discoveredPackages || isPackageInstalled(pm, pkg)
            }
            ComposioDeviceApp(
                spec = spec,
                isInstalledOnDevice = matchedPkg != null,
                installedPackageName = matchedPkg,
                connectedAccount = connectedBySlug[spec.slug.lowercase(Locale.ROOT)]
            )
        }.sortedWith(
            compareByDescending<ComposioDeviceApp> { it.isInstalledOnDevice }
                .thenByDescending { it.isConnected }
                .thenBy { TOOLKITS.indexOf(it.spec) }
        )
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean {
        return try {
            if (pm.getLaunchIntentForPackage(pkg) != null) return true
            pm.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    }
}
