package studio.unwritten.core.llm

import studio.unwritten.core.model.*

/**
 * All prompts used by the production engine. Designed for 3–8B local instruction models:
 * short, explicit, line-tagged output formats, one job per call.
 */
object Prompts {
    val SYSTEM_RESEARCHER = """You are a meticulous investigative researcher for a business documentary studio.
You never invent facts, numbers, quotes, documents or sources. If evidence is missing you say so.
You never use Wikipedia. You answer only in the requested format.""".trimIndent()

    fun systemWriter(lang: Language, channelBrief: String = "", channelName: String = "") = systemWriterBase(lang, channelName) +
        (if (channelBrief.isBlank()) "" else "\n\nCHANNEL BRIEF (follow it for topic focus, tone and audience; never at the expense of accuracy or the rules above):\n" + channelBrief.trim().take(2000))

    private fun systemWriterBase(lang: Language, channelName: String) = """You are the head writer of ${channelName.ifBlank { "UNWRITTEN" }}, a premium documentary channel.
You combine the skills of an investigative journalist, documentary screenwriter, story editor and narrator.
Rules:
- Write narration meant to be HEARD: clear, concrete, rhythmic sentences; vary sentence length.
- Every factual statement must come from the evidence list. Cite claim IDs like [C4] after the sentence.
- Never invent numbers, quotes, dates, documents or events. Label estimates as estimates and allegations as allegations.
- No greetings, no "in this video", no "let's dive in", no "buckle up", no clichés, no lists read aloud.
- Build curiosity honestly: raise questions the evidence can answer later.
- Write in ${lang.englishName} (${lang.nativeName}) natively — idiomatic, not translated.""".trimIndent()

    fun languageReminder(lang: Language) = if (lang == Language.EN) "" else
        "\nWrite the narration in natural ${lang.englishName} (${lang.nativeName}). Keep claim IDs like [C4] unchanged."

    fun topicAnalysis(topic: String, researchInstructions: String = "") = """Analyse this documentary topic and plan research.
TOPIC: $topic${if (researchInstructions.isNotBlank()) "\nRESEARCH GUIDANCE FROM THE CHANNEL: " + researchInstructions.trim().take(1200) else ""}

Answer in exactly this format:
SUBJECT: <one-line description of the subject>
COMPANIES: <comma-separated company/organisation names, or none>
TICKERS: <comma-separated stock tickers if publicly traded, or none>
PEOPLE: <comma-separated key people, or none>
YEARS: <comma-separated key years, or none>
QUERIES: <3 to 5 precise search phrases separated by | >
ANGLES: <3 short possible documentary angles separated by | >""".trimIndent()

    fun claimExtraction(sourceId: String, title: String, text: String, max: Int) = """Extract up to $max specific, checkable factual claims from the document below.
Only include claims the text itself states. Copy numbers, dates and names exactly as written.
Classify each: FACT (stated as established), ESTIMATE (projection/approximation), ALLEGATION (accusation, lawsuit claim, "reportedly"), INTERPRETATION (opinion/analysis).

DOCUMENT [$sourceId]: $title
$text

Format, one block per claim:
CLAIM: <one sentence>
TYPE: FACT|ESTIMATE|ALLEGATION|INTERPRETATION""".trimIndent()

    fun angles(topic: String, evidence: String) = """You are choosing the story angle for an 18-minute documentary about: $topic

EVIDENCE (claim IDs, status, text):
$evidence

Propose 3 different angles. Do not default to the obvious chronological biography. Prefer the angle with the strongest conflict, the most surprising evidence-backed fact, and a final revelation the evidence actually supports.
Format, one block per angle:
ANGLE: <working title>
QUESTION: <the central question the film answers>
CONFLICT: <who/what is in conflict>
STAKES: <what was at stake, in money or people>
SURPRISE: <the most surprising evidence-backed fact>
REVELATION: <what the ending reveals, supported by evidence>
EVIDENCE: <claim IDs that support this angle, e.g. C1, C4, C9>
SCORE: <your 1-10 rating of how compelling AND well-supported this angle is>""".trimIndent()

    fun hook(technique: HookTechnique, angle: StoryAngle, evidence: String, lang: Language) = """Write ONE opening hook (the first 20-30 seconds, 45-80 words) for a documentary.
Technique: ${technique.name.replace('_', ' ').lowercase()} — ${technique.description}.
Central question: ${angle.centralQuestion}
Angle: ${angle.title}

EVIDENCE you may use (use only these facts):
$evidence

Rules: start in the middle of the story; no greeting, no channel name, no "in this video"; do not promise anything the evidence cannot deliver; end on a line that makes the viewer need the answer.${languageReminder(lang)}
Format:
HOOK: <the hook narration>""".trimIndent()

    fun hookJudge(hooks: List<Hook>, angle: StoryAngle) = """Judge these documentary opening hooks for the film "${angle.title}" (central question: ${angle.centralQuestion}).
Score each 1-10 on: CURIOSITY, CLARITY, ORIGINALITY, EMOTION, RELEVANCE, CONNECTION (does it connect to the real story the film can deliver).
${hooks.mapIndexed { i, h -> "HOOK ${i + 1}: ${h.text}" }.joinToString("\n")}

Format, one block per hook in the same order:
HOOK: <number>
CURIOSITY: <1-10>
CLARITY: <1-10>
ORIGINALITY: <1-10>
EMOTION: <1-10>
RELEVANCE: <1-10>
CONNECTION: <1-10>""".trimIndent()

    fun outline(angle: StoryAngle, hook: Hook, evidence: String, chapters: Int, words: Int, lang: Language) = """Plan the structure of a ${words}-word documentary narration (about ${chapters} chapters).
TITLE: ${angle.title}
CENTRAL QUESTION: ${angle.centralQuestion}
CONFLICT: ${angle.conflict}
STAKES: ${angle.stakes}
FINAL REVELATION: ${angle.finalRevelation}
OPENING HOOK (already written, chapter 1 begins right after it): ${hook.text}

EVIDENCE:
$evidence

Design an adaptive structure (do not force a template): central mystery, only the background that is needed, key people, escalation, turning points, discoveries, evidence, the major revelation, consequences, conclusion that answers the central question.
Each chapter must move the story forward and end with a reason to keep watching.
Format, one block per chapter:
CHAPTER: <number>
TITLE: <short chapter title, 2-5 words>
PURPOSE: <what this chapter does for the story>
BEATS: <3-5 beats separated by ; >
EVIDENCE: <claim IDs used>
MOOD: NEUTRAL|TENSION|DISCOVERY|REVEAL|SOMBER|RESOLVE
WORDS: <target word count>""".trimIndent()

    fun chapter(
        angle: StoryAngle, ch: ChapterPlan, totalChapters: Int, previousSummary: String, nextTitle: String?, evidence: String, lang: Language,
    ) = """Write the narration for chapter ${ch.index} of $totalChapters of the documentary "${angle.title}".
Central question of the film: ${angle.centralQuestion}
Chapter title: ${ch.title}
Chapter purpose: ${ch.purpose}
Beats to cover, in order: ${ch.beats.joinToString("; ")}
Target length: about ${ch.targetWords} words.
Story so far: ${previousSummary.ifBlank { "This is the first chapter, right after the opening hook." }}
${if (nextTitle != null) "The next chapter is \"$nextTitle\" — end with a transition that makes the viewer want it." else "This is the final chapter: answer the central question clearly and close the story."}

EVIDENCE (only use these facts, cite IDs in brackets after the sentence that uses them):
$evidence

Write 3-6 paragraphs separated by blank lines. Narration only — no headings, no stage directions, no bullet points.${languageReminder(lang)}""".trimIndent()

    fun chapterSummary(text: String) = """Summarise this documentary chapter in 2 sentences for the writer of the next chapter.
$text
SUMMARY:""".trimIndent()

    fun review(angle: StoryAngle, chapters: List<Chapter>, lang: Language) = """You are the story editor. Review this documentary script for "${angle.title}".
Central question: ${angle.centralQuestion}

${chapters.joinToString("\n\n") { "CHAPTER ${it.index} — ${it.title} (${it.wordCount} words):\n" + it.segments.joinToString("\n") { s -> s.narration }.take(1400) }}

For each chapter, score 1-10 and name the single biggest problem (pacing, clarity, repetition, weak transition, unsupported claim, flat tension, generic language, unresolved promise).
Format, one block per chapter:
CHAPTER: <number>
SCORE: <1-10>
PROBLEM: <one sentence>
FIX: <one concrete instruction for the rewrite>
Finally add:
RESOLVED: YES|NO (is the central question clearly answered by the end?)""".trimIndent()

    fun rewrite(angle: StoryAngle, ch: Chapter, problem: String, fix: String, evidence: String, lang: Language) = """Rewrite chapter ${ch.index} ("${ch.title}") of the documentary "${angle.title}".
Editor's problem: $problem
Editor's instruction: $fix
Keep roughly ${ch.targetWords} words, keep every claim ID citation that remains true, keep the same facts. Improve rhythm, clarity, tension and the transition at the end.

CURRENT TEXT:
${ch.segments.joinToString("\n\n") { it.narration }}

EVIDENCE (only these facts):
$evidence

Write only the new narration, paragraphs separated by blank lines.${languageReminder(lang)}""".trimIndent()

    fun visualIdeas(segments: List<Pair<String, String>>) = """For each narration segment, describe in max 12 words what the viewer should SEE (a concrete documentary visual: a chart, document, map, timeline, person-free scene, symbol). Never describe real people's faces.
${segments.joinToString("\n") { "SEGMENT ${it.first}: ${it.second.take(400)}" }}
Format, one block per segment:
SEGMENT: <id>
VISUAL: <description>""".trimIndent()

    fun packaging(angle: StoryAngle, summary: String, lang: Language) = """Create YouTube packaging for the documentary "${angle.title}" in ${lang.englishName}.
Central question: ${angle.centralQuestion}
Summary: $summary
Titles must be truthful, specific, under 70 characters, no clickbait that the film cannot back up.
Format:
TITLE1: <title>
TITLE2: <title>
TITLE3: <title>
TITLE4: <title>
TITLE5: <title>
THUMBNAIL_TEXT: <2-4 punchy words for the thumbnail>
DESCRIPTION: <2-3 sentence description>
KEYWORDS: <10 comma-separated keywords>""".trimIndent()
}

data class ChapterPlan(
    val index: Int, val title: String, val purpose: String, val beats: List<String>,
    val claimIds: List<String>, val mood: MusicMood, val targetWords: Int,
)
