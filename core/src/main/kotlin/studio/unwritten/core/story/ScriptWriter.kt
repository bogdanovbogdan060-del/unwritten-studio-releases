package studio.unwritten.core.story

import studio.unwritten.core.model.*

/** Builds the complete documentary script: angle → 5 hooks → structure → chapters. */
class ScriptWriter(private val story: StoryEngine) {
    data class Draft(val script: Script, val notes: List<String>)

    suspend fun write(d: ResearchDossier, settings: ProductionSettings, angle: StoryAngle, hooks: List<Hook>, progress: (String) -> Unit): Draft {
        val lang = settings.language
        val notes = mutableListOf<String>()
        val requested = Pacing.targetWords(settings.targetMinutes, lang, settings.voiceSpeed)
        val (words, note) = Pacing.evidenceAdjustedWords(requested, Evidence.usable(d).size)
        note?.let { notes += it }
        val hook = hooks.maxBy { it.total }
        progress("Planning structure (~$words words)")
        val plans = story.outline(d, angle, hook, lang, words)
        val chapters = mutableListOf<Chapter>()
        var summary = ""
        for (p in plans) {
            progress("Writing chapter ${p.index}/${plans.size}: ${p.title}")
            val ch = story.writeChapter(d, angle, p, plans, summary, lang)
            chapters += ch
            summary = (summary + " " + story.summarize(ch)).trim().split(' ').takeLast(160).joinToString(" ")
        }
        val targetSec = (Pacing.secondsFor(words, lang, settings.voiceSpeed)).toInt()
        return Draft(Script(angle.title, lang, angle, hooks, hook, chapters, targetSec), notes)
    }
}
