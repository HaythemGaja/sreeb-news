package com.mizan.sreebnews

/** v1.30 pure helpers: mic-first voice search + keyboard fallback.
 *  Voice uses the system recognizer (RecognizerIntent, Fanous/Radio
 *  method) — no RECORD_AUDIO permission, no audio handled by the app. */
object V130 {
    /** Pick the best spoken query from recognizer results. */
    fun pickQuery(results: List<String>?): String? =
        results?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

    /** Primary + preference language tags: keyboard language wins,
     *  Arabic and English always both offered (Haythem: AR + EN). */
    fun voiceLangs(keyboardTag: String, localeTag: String): Pair<String, String> {
        val kb = keyboardTag.lowercase()
        val loc = localeTag.lowercase()
        return when {
            kb.startsWith("ar") -> "ar" to "en"
            kb.startsWith("en") -> "en" to "ar"
            loc.startsWith("ar") -> "ar" to "en"
            else -> "en" to "ar"
        }
    }

    sealed interface VoiceOutcome {
        data class Query(val text: String) : VoiceOutcome
        /** Fall back to keyboard search with this honest reason. */
        data class Fallback(val reason: String) : VoiceOutcome
    }

    /** Recognizer result -> query, or keyboard fallback + reason.
     *  Cancelled (Back on the recognizer) also falls back: the user
     *  asked to search, so typing must always be reachable. */
    fun voiceOutcome(resultOk: Boolean, results: List<String>?): VoiceOutcome {
        val spoken = if (resultOk) pickQuery(results) else null
        return if (spoken != null) VoiceOutcome.Query(spoken)
        else VoiceOutcome.Fallback(
            if (resultOk) "Didn't catch that — type your search"
            else "Voice search cancelled — type your search")
    }

    const val UNAVAILABLE = "Voice search not available on this TV — type your search"

    fun noMatchesReason(query: String): String =
        "No matches for \"$query\" — edit it with the keyboard"
}
