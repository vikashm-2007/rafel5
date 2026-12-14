package com.example.tools

import android.content.Context
import com.example.phone.PhoneControlManager
import com.example.voice.VoiceConfig

enum class MusicVibe(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val searchQuery: String,
    val aliases: List<String>
) {
    CHILL(
        id = "chill",
        displayName = "Chill",
        subtitle = "Lo-fi, acoustic & relaxed evening tunes",
        searchQuery = "chill lofi hindi acoustic playlist",
        aliases = listOf("chill", "lofi", "relax", "sukoon", "calm", "चिल", "रिलैक्स")
    ),
    GYM(
        id = "gym",
        displayName = "Gym",
        subtitle = "High-energy workout & pump beats",
        searchQuery = "gym workout motivation pump music playlist",
        aliases = listOf("gym", "workout", "exercise", "pump", "fitness", "जिम", "वर्कआउट")
    ),
    PARTY(
        id = "party",
        displayName = "Party",
        subtitle = "Bollywood dance & weekend club hits",
        searchQuery = "bollywood party dance hits non stop playlist",
        aliases = listOf("party", "dance", "club", "dj", "पार्टी", "डांस")
    ),
    ROMANTIC(
        id = "romantic",
        displayName = "Romantic",
        subtitle = "Soulful love songs & soft melodies",
        searchQuery = "best bollywood romantic love songs playlist",
        aliases = listOf("romantic", "love", "pyar", "ishq", "रोमांटिक", "प्यार")
    ),
    SAD(
        id = "sad",
        displayName = "Sad",
        subtitle = "Deep emotional & late-night heartbreak tracks",
        searchQuery = "arijit singh emotional sad hindi songs playlist",
        aliases = listOf("sad", "emotional", "dukhi", "heartbreak", "सैड", "इमोशनल", "उदास")
    ),
    STUDY_BEATS(
        id = "study_beats",
        displayName = "Study Beats",
        subtitle = "Instrumental focus & deep concentration beats",
        searchQuery = "study beats focus instrumental lofi music",
        aliases = listOf("study", "study beats", "focus", "padhai", "concentration", "पढ़ाई", "स्टडी")
    ),
    FAVOURITE(
        id = "favourite",
        displayName = "Favourite",
        subtitle = "Your saved preferred mood & top picks",
        searchQuery = "top trending hindi english favourite hits",
        aliases = listOf("favourite", "favorite", "fav", "pasandida", "फेवरेट", "पसंदीदा")
    );

    companion object {
        fun fromQuery(raw: String?): MusicVibe? {
            val clean = raw?.trim()?.lowercase().orEmpty()
            if (clean.isBlank()) return null
            return entries.firstOrNull { v ->
                v.id == clean ||
                    v.displayName.equals(clean, ignoreCase = true) ||
                    v.aliases.any { clean.contains(it) }
            }
        }
    }
}

class MusicVibesManager(
    private val context: Context,
    private val phoneControl: PhoneControlManager = PhoneControlManager(context),
    private val appLauncher: AppLauncherTool = AppLauncherTool(context)
) {
    fun playVibe(vibeQuery: String): String {
        val vibe = MusicVibe.fromQuery(vibeQuery) ?: MusicVibe.CHILL
        val effectiveVibe = if (vibe == MusicVibe.FAVOURITE) {
            val savedFav = VoiceConfig.getPreferredMusicVibe(context)
            MusicVibe.fromQuery(savedFav)?.takeIf { it != MusicVibe.FAVOURITE } ?: MusicVibe.FAVOURITE
        } else {
            vibe
        }

        val preferredApp = VoiceConfig.getPreferredMusicApp(context)
        val query = effectiveVibe.searchQuery

        val result = when (preferredApp.lowercase()) {
            "spotify" -> appLauncher.deepLinkAction("spotify", "play", query)
            "youtube", "youtube music" -> phoneControl.searchYouTube(query)
            else -> phoneControl.playMedia(query)
        }
        return if (result.startsWith("ERROR", ignoreCase = true)) {
            phoneControl.searchYouTube(query)
        } else {
            "SUCCESS: Playing ${effectiveVibe.displayName} vibe ($preferredApp): $result"
        }
    }
}
