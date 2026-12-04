package studio.unwritten.core.story

import studio.unwritten.core.model.Language
import kotlin.math.roundToInt

/** Converts target duration to word budgets using the language's narration rate and the voice speed. */
object Pacing {
    fun wordsPerMinute(lang: Language, speed: Double) = lang.baseWordsPerMinute * speed

    fun targetWords(minutes: Double, lang: Language, speed: Double) = (minutes * wordsPerMinute(lang, speed)).roundToInt()

    fun secondsFor(words: Int, lang: Language, speed: Double) = words / wordsPerMinute(lang, speed) * 60.0

    /**
     * Evidence-aware adjustment: an 18-minute film needs enough verifiable material.
     * Roughly one usable claim per ~110 narrated words keeps the film substantive without padding.
     */
    fun evidenceAdjustedWords(requested: Int, usableClaims: Int): Pair<Int, String?> {
        val supported = maxOf(600, usableClaims * 110)
        return if (supported >= requested) requested to null else
            supported to "Target shortened from $requested to $supported words: only $usableClaims usable claims — the film will not be padded with unsupported material."
    }

    fun chapterCount(words: Int) = (words / 290.0).roundToInt().coerceIn(4, 11)
}
