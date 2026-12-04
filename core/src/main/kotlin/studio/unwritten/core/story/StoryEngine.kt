package studio.unwritten.core.story

import studio.unwritten.core.llm.*
import studio.unwritten.core.model.*
import studio.unwritten.core.util.StudioLog
import studio.unwritten.core.util.Text

class StoryEngine(
    private val llm: LlmEngine,
    private val log: StudioLog = StudioLog.Stdout,
    /** The channel's writing brief and name, applied to every writer call. */
    private val channelBrief: String = "",
    private val channelName: String = "",
) {

    private fun sys(lang: Language) = LlmMessage(LlmMessage.Role.SYSTEM, Prompts.systemWriter(lang, channelBrief, channelName))
    private fun user(s: String) = LlmMessage(LlmMessage.Role.USER, s)

    // ---------------------------------------------------------------- angle
    suspend fun selectAngle(d: ResearchDossier, lang: Language): Pair<StoryAngle, List<StoryAngle>> {
        val evidence = Evidence.format(d, maxWords = 1100)
        val req = LlmRequest("angles", listOf(sys(lang), user(Prompts.angles(d.topic, evidence))), maxTokens = 1100, temperature = 0.8f)
        val usableIds = Evidence.usable(d).map { it.id }.toSet()
        val angles = llm.generateParsed(req) { t ->
            Tagged.blocks(t, "ANGLE").mapNotNull { b ->
                val title = b["_header"] ?: b["ANGLE"] ?: return@mapNotNull null
                val q = b["QUESTION"] ?: return@mapNotNull null
                val ev = Tagged.ids(b["EVIDENCE"]).filter { it in usableIds }
                StoryAngle(title.trim('"'), q, b["CONFLICT"].orEmpty(), b["STAKES"].orEmpty(), b["SURPRISE"].orEmpty(), b["REVELATION"].orEmpty(), ev, Tagged.score(b["SCORE"]) ?: 5.0)
            }.takeIf { it.isNotEmpty() }
        }
        val maxEv = angles.maxOf { it.evidenceClaimIds.size }.coerceAtLeast(1)
        val scored = angles.map { a ->
            val avgConf = a.evidenceClaimIds.mapNotNull { d.claim(it)?.confidence }.average().takeIf { !it.isNaN() } ?: 0.0
            val evidenceScore = 10.0 * (0.6 * a.evidenceClaimIds.size / maxEv + 0.4 * avgConf)
            // An angle whose revelation has no supporting evidence cannot win: never promise what we cannot deliver.
            val total = if (a.evidenceClaimIds.isEmpty()) 0.0 else a.modelScore * 0.45 + evidenceScore * 0.55
            a.copy(evidenceScore = evidenceScore, totalScore = total)
        }.sortedByDescending { it.totalScore }
        return scored.first() to scored
    }

    // ---------------------------------------------------------------- hooks
    suspend fun generateHooks(d: ResearchDossier, angle: StoryAngle, lang: Language, count: Int = 5): List<Hook> {
        val evidence = Evidence.format(d, angle.evidenceClaimIds, maxWords = 500)
        val techniques = pickTechniques(angle, count)
        val hooks = techniques.map { tech ->
            val req = LlmRequest("hook:${tech.name}", listOf(sys(lang), user(Prompts.hook(tech, angle, evidence, lang))), maxTokens = 260, temperature = 0.9f)
            val text = llm.generateParsed(req) { t ->
                val h = Tagged.single(t)["HOOK"] ?: t.lines().dropWhile { it.isBlank() }.joinToString(" ").takeIf { it.wordCount() in 25..140 }
                h?.trim()?.trim('"')?.takeIf { it.wordCount() >= 20 }
            }
            Hook(tech, text)
        }
        return scoreHooks(hooks, angle, d, lang)
    }

    private fun pickTechniques(angle: StoryAngle, count: Int): List<HookTechnique> {
        val all = HookTechnique.entries.toMutableList()
        val preferred = buildList {
            if (angle.surprise.isNotBlank()) add(HookTechnique.UNEXPECTED_REVELATION)
            if (angle.stakes.any(Char::isDigit)) add(HookTechnique.FINANCIAL_SHOCK)
            add(HookTechnique.CONTRADICTION); add(HookTechnique.MYSTERY); add(HookTechnique.HISTORICAL_IRONY)
            add(HookTechnique.HIGH_STAKES_CONFLICT); add(HookTechnique.UNEXPECTED_CONSEQUENCE); add(HookTechnique.UNANSWERED_QUESTION)
        }
        return (preferred + all).distinct().take(count)
    }

    private val greeting = Regex("""\b(welcome|hello|hi everyone|in this video|today we|let's dive|buckle up|subscribe|bienvenid|hola|en este video|willkommen|hallo|in diesem video)\b""", RegexOption.IGNORE_CASE)

    suspend fun scoreHooks(hooks: List<Hook>, angle: StoryAngle, d: ResearchDossier, lang: Language): List<Hook> {
        val req = LlmRequest("hook_judge", listOf(sys(lang), user(Prompts.hookJudge(hooks, angle))), maxTokens = 600, temperature = 0.2f)
        val judged = runCatching {
            llm.generateParsed(req) { t -> Tagged.blocks(t, "HOOK").takeIf { it.size >= hooks.size } }
        }.getOrElse { log.w("Story", "hook judge failed, using heuristic scores only", it); emptyList() }
        val allowed = Evidence.allowedNumbers(d, lang)
        return hooks.mapIndexed { i, h ->
            val b = judged.getOrNull(i)
            val scores = b?.let {
                HookScores(Tagged.score(it["CURIOSITY"]) ?: 5.0, Tagged.score(it["CLARITY"]) ?: 5.0, Tagged.score(it["ORIGINALITY"]) ?: 5.0,
                    Tagged.score(it["EMOTION"]) ?: 5.0, Tagged.score(it["RELEVANCE"]) ?: 5.0, Tagged.score(it["CONNECTION"]) ?: 5.0)
            }
            val penalties = mutableListOf<String>()
            if (greeting.containsMatchIn(h.text)) penalties += "generic greeting / filler opening"
            val wc = h.text.wordCount()
            if (wc > 110) penalties += "too long for the first 30 seconds ($wc words)"
            if (wc < 30) penalties += "too thin ($wc words)"
            val unsupported = ScriptLint.unsupportedNumbers(h.text, allowed, lang)
            if (unsupported.isNotEmpty()) penalties += "unsupported number(s): ${unsupported.joinToString()}"
            val base = scores?.let { it.mean * 0.75 + it.storyConnection * 0.25 } ?: 5.0
            val total = base - penalties.size * 2.0 - (if (unsupported.isNotEmpty()) 10.0 else 0.0)
            h.copy(scores = scores, penalties = penalties, total = total)
        }
    }

    // ---------------------------------------------------------------- outline + chapters
    suspend fun outline(d: ResearchDossier, angle: StoryAngle, hook: Hook, lang: Language, targetWords: Int): List<ChapterPlan> {
        val n = Pacing.chapterCount(targetWords)
        val evidence = Evidence.format(d, angle.evidenceClaimIds, maxWords = 1000)
        val req = LlmRequest("outline", listOf(sys(lang), user(Prompts.outline(angle, hook, evidence, n, targetWords, lang))), maxTokens = 1500, temperature = 0.6f)
        val usableIds = Evidence.usable(d).map { it.id }.toSet()
        val plans = llm.generateParsed(req) { t ->
            Tagged.blocks(t, "CHAPTER").mapIndexedNotNull { i, b ->
                val title = b["TITLE"] ?: return@mapIndexedNotNull null
                ChapterPlan(i + 1, title.trim('"'), b["PURPOSE"].orEmpty(), b["BEATS"].orEmpty().split(';').map { it.trim() }.filter { it.isNotBlank() },
                    Tagged.ids(b["EVIDENCE"]).filter { it in usableIds },
                    runCatching { MusicMood.valueOf(b["MOOD"].orEmpty().trim().uppercase()) }.getOrDefault(MusicMood.NEUTRAL),
                    b["WORDS"]?.filter(Char::isDigit)?.toIntOrNull() ?: 0)
            }.takeIf { it.size >= 3 }
        }
        // Normalise word targets so the total matches the time budget.
        val sum = plans.sumOf { it.targetWords.coerceAtLeast(1) }.toDouble()
        val budget = targetWords - hook.text.wordCount()
        return plans.map { p ->
            val share = if (sum > plans.size) p.targetWords.coerceAtLeast(1) / sum else 1.0 / plans.size
            p.copy(targetWords = (budget * share).toInt().coerceIn(120, 600))
        }
    }

    suspend fun writeChapter(d: ResearchDossier, angle: StoryAngle, plan: ChapterPlan, all: List<ChapterPlan>, previousSummary: String, lang: Language): Chapter {
        val evidence = Evidence.format(d, plan.claimIds, maxWords = 700)
        val next = all.getOrNull(plan.index)?.title
        val req = LlmRequest("chapter:${plan.index}", listOf(sys(lang), user(Prompts.chapter(angle, plan, all.size, previousSummary, next, evidence, lang))),
            maxTokens = (plan.targetWords * 2.2).toInt().coerceAtLeast(500), temperature = 0.75f)
        val validIds = d.claims.map { it.id }.toSet()
        return llm.generateParsed(req) { t ->
            val segs = toSegments(t, plan.index, validIds, plan.mood)
            if (segs.sumOf { it.narration.wordCount() } < plan.targetWords * 0.45) null else
                Chapter(plan.index, plan.title, plan.purpose, plan.targetWords, segs, plan.mood)
        }
    }

    suspend fun summarize(ch: Chapter): String {
        val text = ch.segments.joinToString("\n") { it.narration }
        val req = LlmRequest("summary:${ch.index}", listOf(user(Prompts.chapterSummary(Text.truncateWords(text, 600)))), maxTokens = 140, temperature = 0.2f)
        return runCatching { llm.generate(req).text.substringAfter("SUMMARY:").trim().ifBlank { null } }.getOrNull()
            ?: Text.sentences(text).let { s -> (s.take(1) + s.takeLast(1)).joinToString(" ") }
    }

    /** Splits model narration into segments, extracting [C#] citations and removing them from spoken text. */
    fun toSegments(text: String, chapterIndex: Int, validIds: Set<String>, mood: MusicMood): List<ScriptSegment> {
        val cleaned = text.replace("\r", "")
            .lines().filterNot { l -> l.trim().let { it.startsWith("#") || it.matches(Regex("""(?i)^\**\s*(chapter|cap[ií]tulo|kapitel)\s*\d+.*""")) || it.matches(Regex("""(?i)^(narration|narración|erzählung)\s*:?\s*$""")) } }
            .joinToString("\n")
        return Text.paragraphs(cleaned).mapIndexedNotNull { i, p ->
            val ids = Tagged.ids(p).filter { it in validIds }
            val spoken = p.replace(Regex("""\s*\[(?:C\d+(?:\s*[,;]\s*)?)+]"""), "")
                .replace(Regex("""\s*\(C\d+(?:,\s*C\d+)*\)"""), "")
                .replace(Regex("""\*\*|__|\*"""), "")
                .replace(Regex("""\s+([.,;:!?])"""), "$1").replace(Regex("\\s+"), " ").trim()
            if (spoken.wordCount() < 3) null else ScriptSegment("ch${chapterIndex}_p${i + 1}", spoken, ids, musicMood = mood)
        }
    }

    // ---------------------------------------------------------------- review loop
    suspend fun review(script: Script, d: ResearchDossier, passes: Int, progress: (String) -> Unit = {}): Pair<Script, List<CheckResult>> {
        var s = script
        val log = s.reviewLog.toMutableList()
        val lang = s.language
        val validIds = d.claims.map { it.id }.toSet()
        for (pass in 1..passes) {
            progress("Editorial review pass $pass/$passes")
            val lint = ScriptLint.run(s, d)
            val req = LlmRequest("review:$pass", listOf(sys(lang), user(Prompts.review(s.angle, s.chapters, lang))), maxTokens = 900, temperature = 0.3f)
            val reviewBlocks = runCatching { llm.generateParsed(req, attempts = 2) { t -> Tagged.blocks(t, "CHAPTER").takeIf { it.isNotEmpty() } } }.getOrElse { emptyList() }
            val resolvedAnswer = reviewBlocks.firstNotNullOfOrNull { it["RESOLVED"] }?.trim()?.uppercase()
            val targets = mutableMapOf<Int, Pair<String, String>>()
            if (resolvedAnswer != null && resolvedAnswer.startsWith("N")) {
                val last = s.chapters.last().index
                targets[last] = "The central question is not clearly answered by the end" to "Answer the central question \"${s.angle.centralQuestion}\" explicitly with the evidence, then close the story"
            }
            for (b in reviewBlocks) {
                val idx = (b["_header"] ?: b["CHAPTER"])?.filter(Char::isDigit)?.toIntOrNull() ?: continue
                val score = Tagged.score(b["SCORE"]) ?: continue
                if (score < 7.0) targets[idx] = (b["PROBLEM"].orEmpty()) to (b["FIX"].orEmpty())
            }
            for (issue in lint.filter { !it.passed && it.severity != Severity.INFO }) {
                val idx = Regex("""chapter (\d+)""").find(issue.detail)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                val prev = targets[idx]
                targets[idx] = ((prev?.first?.plus("; ") ?: "") + issue.detail) to ((prev?.second?.plus("; ") ?: "") + ScriptLint.fixFor(issue))
            }
            if (targets.isEmpty()) { log += ReviewNote(pass, null, "No chapter below the quality bar", "none"); break }
            // Bound work per pass on mobile: worst first, max 4 rewrites.
            val ordered = targets.entries.sortedBy { e -> reviewBlocks.firstOrNull { (it["_header"] ?: it["CHAPTER"])?.filter(Char::isDigit)?.toIntOrNull() == e.key }?.let { Tagged.score(it["SCORE"]) } ?: 0.0 }.take(4)
            val chapters = s.chapters.toMutableList()
            for ((idx, pf) in ordered) {
                val ch = chapters.firstOrNull { it.index == idx } ?: continue
                progress("Rewriting chapter $idx (pass $pass)")
                val evidence = Evidence.format(d, ch.segments.flatMap { it.claimIds }, maxWords = 600)
                val rreq = LlmRequest("rewrite:$pass:$idx", listOf(sys(lang), user(Prompts.rewrite(s.angle, ch, pf.first, pf.second, evidence, lang))),
                    maxTokens = (ch.targetWords * 2.2).toInt().coerceAtLeast(500), temperature = 0.6f)
                val newCh = runCatching {
                    llm.generateParsed(rreq, attempts = 2) { t ->
                        val segs = toSegments(t, idx, validIds, ch.mood)
                        if (segs.sumOf { it.narration.wordCount() } < ch.targetWords * 0.5) null else ch.copy(segments = segs)
                    }
                }.getOrNull()
                if (newCh != null && ScriptLint.chapterIssues(newCh, d, lang).count { !it.passed && it.severity == Severity.CRITICAL } <=
                    ScriptLint.chapterIssues(ch, d, lang).count { !it.passed && it.severity == Severity.CRITICAL }) {
                    chapters[chapters.indexOf(ch)] = newCh
                    log += ReviewNote(pass, idx, pf.first.take(300), "rewritten: ${pf.second.take(200)}")
                } else if (newCh == null) log += ReviewNote(pass, idx, pf.first.take(300), "rewrite failed (model output unusable) — kept original")
                else log += ReviewNote(pass, idx, pf.first.take(300), "rewrite rejected (more critical issues than the original) — kept original")
            }
            s = s.copy(chapters = chapters)
        }
        // Deterministic safety net: never ship a sentence with a number the evidence does not contain.
        val (safe, removed) = ScriptLint.removeUnsupportedSentences(s, d)
        removed.forEach { log += ReviewNote(passes + 1, null, "Unsupported number in: \"${it.take(160)}\"", "sentence removed") }
        val final = safe.copy(reviewLog = log)
        return final to ScriptLint.run(final, d)
    }
}
