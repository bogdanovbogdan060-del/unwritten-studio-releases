package studio.unwritten.core.visual

import studio.unwritten.core.model.*
import studio.unwritten.core.narration.NarrationTrack
import studio.unwritten.core.narration.SentenceTiming
import studio.unwritten.core.util.Text
import studio.unwritten.core.util.newId

/**
 * Turns the timed narration into a scene-by-scene visual plan. Decisions are driven by what each beat
 * actually says (figures, dates, places, documents, entities) and by the evidence behind it, then
 * balanced for rhythm and variety. Every scene records a rationale.
 */
class ScenePlanner(
    private val dossier: ResearchDossier,
    private val script: Script,
    private val narration: NarrationTrack,
    private val settings: ProductionSettings,
    /** Optional per-segment visual ideas from the language model (segmentId -> description). */
    private val visualIdeas: Map<String, String> = emptyMap(),
    /** Optional generated illustrations (segmentId -> image path). */
    private val illustrations: Map<String, String> = emptyMap(),
) {
    private data class Beat(val segmentId: String, val chapter: Int, val sentences: List<SentenceTiming>, val claims: List<Claim>, val mood: MusicMood, val firstInChapter: Boolean, val lastInFilm: Boolean)

    private val usedFormats = ArrayList<VisualFormat>()
    private val usedBroll = ArrayList<BrollKind>()
    private val usedDocs = HashSet<String>()
    private val usedNumbers = HashSet<String>()
    private var lastTransition = TransitionType.CUT
    private var characterSec = 0.0
    private var presenterCarry: Int? = null
    private var cameraIdx = 0

    fun plan(endCardSec: Double = 6.0): ScenePlan {
        val beats = buildBeats()
        val scenes = ArrayList<Scene>()
        val hookEnd = narration.segment("hook")?.endSec ?: 0.0
        for ((i, b) in beats.withIndex()) {
            val start = if (i == 0) 0.0 else b.sentences.first().startSec - 0.15
            val end = beats.getOrNull(i + 1)?.sentences?.first()?.startSec?.minus(0.15) ?: narration.totalSec
            var cursor = start
            // Opening title after the cold open; chapter titles for chapters ≥ 2.
            if (b.firstInChapter && b.chapter >= 2) {
                val ch = script.chapters.first { it.index == b.chapter }
                val dur = minOf(3.6, (end - cursor) * 0.6)
                scenes += Scene(newId("sc"), b.segmentId, b.chapter, cursor, dur, VisualFormat.TITLE_CARD, SceneSpec.Title(chapterWord(b.chapter), ch.title), CameraMove.PUSH_IN, pickTransition(chapterStart = true), "Chapter ${b.chapter} opens")
                cursor += dur
            }
            if (settings.branding.openingTitle && b.segmentId != "hook" && b.chapter == 1 && b.firstInChapter) {
                val dur = minOf(4.2, (end - cursor) * 0.6)
                scenes += Scene(newId("sc"), b.segmentId, b.chapter, cursor, dur, VisualFormat.TITLE_CARD, SceneSpec.Title(openingKicker(), script.title), CameraMove.PUSH_IN, TransitionType.DIP_TO_BLACK, "Film title after the cold open")
                cursor += dur
            }
            if (end - cursor < 0.5) { if (scenes.isNotEmpty()) scenes[scenes.lastIndex] = scenes.last().let { it.copy(durationSec = end - it.startSec) }; continue }
            val (fmt, spec, why) = choose(b, end - cursor)
            scenes += Scene(newId("sc"), b.segmentId, b.chapter, cursor, end - cursor, fmt, spec, nextCamera(fmt), pickTransition(reveal = b.mood == MusicMood.REVEAL && fmt != VisualFormat.CHARACTER), why)
            usedFormats += fmt
            if (fmt == VisualFormat.CHARACTER) characterSec += end - cursor
        }
        // End card (a channel can turn it off; the film then ends with the narration)
        val endStart = narration.totalSec
        val endSec = if (settings.branding.endCard) endCardSec else 0.0
        if (endSec > 0) scenes += if (settings.characterEnabled) Scene(newId("sc"), "end", script.chapters.last().index, endStart, endSec, VisualFormat.CHARACTER,
            SceneSpec.Character(CharacterPose.PRESENTING, CharacterExpression.KNOWING, CharacterFraming.MEDIUM, "", sidePanel = endCardText()), CameraMove.PULL_OUT, TransitionType.DIP_TO_BLACK, "End card")
        else Scene(newId("sc"), "end", script.chapters.last().index, endStart, endSec, VisualFormat.KINETIC_TEXT,
            SceneSpec.Kinetic(endCardText()), CameraMove.PULL_OUT, TransitionType.DIP_TO_BLACK, "End card (channel without presenter)")
        // Validate continuity: no gaps/overlaps
        val fixed = scenes.sortedBy { it.startSec }.toMutableList()
        for (k in 0 until fixed.size - 1) fixed[k] = fixed[k].copy(durationSec = fixed[k + 1].startSec - fixed[k].startSec)
        if (fixed.first().startSec > 0) fixed[0] = fixed[0].copy(durationSec = fixed[0].durationSec + fixed[0].startSec, startSec = 0.0)
        // last scene runs to the end of the narration when there is no end card
        if (endSec == 0.0 && fixed.isNotEmpty()) fixed[fixed.lastIndex] = fixed.last().let { it.copy(durationSec = endStart - it.startSec) }
        return ScenePlan(fixed.filter { it.durationSec > 0.05 }, endStart + endSec).also { require(hookEnd >= 0) }
    }

    private fun chapterWord(i: Int) = when (script.language) { Language.EN -> "Chapter $i"; Language.ES -> "Capítulo $i"; Language.DE -> "Kapitel $i" }
    /** First content beat after the opening title: the presenter introduces the film. */
    private fun introBeat(b: Beat) = b.chapter == 1 && b.firstInChapter && b.segmentId != "hook"

    private fun openingKicker(): String {
        settings.branding.kicker.takeIf { it.isNotBlank() }?.let { return it }
        val n = settings.channelName.ifBlank { "UNWRITTEN" }
        return when (script.language) { Language.EN -> "A $n documentary"; Language.ES -> "Un documental de $n"; Language.DE -> "Eine Dokumentation von $n" }
    }
    private fun endCardText() = when (script.language) { Language.EN -> "Sources and documents are listed in the description."; Language.ES -> "Las fuentes y documentos están en la descripción."; Language.DE -> "Quellen und Dokumente stehen in der Beschreibung." }

    /** Groups sentences into beats; target length depends on the chapter's mood (tension cuts faster). */
    private fun buildBeats(): List<Beat> {
        val out = ArrayList<Beat>()
        val segById = script.allSegments().associateBy { it.id }
        val lastSeg = narration.segments.last().segmentId
        var prevChapter = -1
        for (seg in narration.segments) {
            val mood = if (seg.segmentId == "hook") MusicMood.TENSION else script.chapters.firstOrNull { it.index == seg.chapterIndex }?.mood ?: MusicMood.NEUTRAL
            val target = settings.pacing.beatScale * when (mood) { MusicMood.TENSION -> 5.0; MusicMood.REVEAL -> 5.5; MusicMood.SOMBER -> 8.5; MusicMood.RESOLVE -> 8.0; else -> 7.0 }
            val claims = (segById[seg.segmentId]?.claimIds ?: script.selectedHook.let { emptyList() }).mapNotNull { dossier.claim(it) }
            var group = ArrayList<SentenceTiming>()
            var first = seg.chapterIndex != prevChapter
            for ((i, s) in seg.sentences.withIndex()) {
                group += s
                val dur = group.last().endSec - group.first().startSec
                val remaining = seg.sentences.drop(i + 1).sumOf { it.endSec - it.startSec }
                if (dur >= target && (remaining >= target * 0.5 || remaining == 0.0)) {
                    out += Beat(seg.segmentId, seg.chapterIndex, group, claimsFor(group, claims), mood, first, false); first = false; group = ArrayList()
                }
            }
            if (group.isNotEmpty()) out += Beat(seg.segmentId, seg.chapterIndex, group, claimsFor(group, claims), mood, first, seg.segmentId == lastSeg)
            prevChapter = seg.chapterIndex
        }
        return out
    }

    /** Assigns the segment's claims to the beat whose words overlap them most. */
    private fun claimsFor(group: List<SentenceTiming>, claims: List<Claim>): List<Claim> {
        val text = group.joinToString(" ") { it.text }
        val sh = Text.shingles(text, 1)
        return claims.filter { c -> Text.jaccard(Text.shingles(c.text, 1), sh) > 0.08 || c.numbers.any { n -> text.contains(n.filter(Char::isDigit).take(3)) } }
            .ifEmpty { claims.take(1) }
    }

    private fun recent(n: Int) = usedFormats.takeLast(n)
    private fun allowed(f: VisualFormat) = !(recent(2).size == 2 && recent(2).all { it == f }) && !(f != VisualFormat.BROLL && recent(1).firstOrNull() == f && f in setOf(VisualFormat.DOCUMENT, VisualFormat.MAP, VisualFormat.TIMELINE, VisualFormat.QUOTE, VisualFormat.NETWORK))

    private fun choose(b: Beat, dur: Double): Triple<VisualFormat, SceneSpec, String> {
        val text = b.sentences.joinToString(" ") { it.text }
        val lower = text.lowercase()
        val idea = visualIdeas[b.segmentId].orEmpty().lowercase()
        val runtime = narration.totalSec

        // 1. Presenter moments: closing statement, chapter conclusions with REVEAL/RESOLVE, sparing overall (~12%).
        val presenterBudgetOk = characterSec < runtime * settings.presenter.share
        val trigger = b.lastInFilm || introBeat(b) || (b.firstInChapter && b.chapter >= 2 && b.chapter % 2 == 0) || (b.mood == MusicMood.REVEAL && text.wordCount() < 60) ||
            (settings.presenter.share >= 0.2 && b.firstInChapter) || presenterCarry == b.chapter
        // A chapter's opening beat is often mostly covered by its title card; then the presenter takes the next beat.
        if (settings.characterEnabled && trigger && dur < 4.0 && !b.lastInFilm) presenterCarry = b.chapter
        if (settings.characterEnabled && presenterBudgetOk && allowed(VisualFormat.CHARACTER) && trigger && dur >= 4.0) {
            presenterCarry = null
            val (pose, expr) = when (b.mood) {
                MusicMood.TENSION -> CharacterPose.ARMS_CROSSED to CharacterExpression.SERIOUS
                MusicMood.DISCOVERY -> CharacterPose.POINTING to CharacterExpression.SKEPTICAL
                MusicMood.REVEAL -> CharacterPose.PRESENTING to CharacterExpression.SURPRISED
                MusicMood.SOMBER -> CharacterPose.THINKING to CharacterExpression.SERIOUS
                MusicMood.RESOLVE -> CharacterPose.PRESENTING to CharacterExpression.KNOWING
                MusicMood.NEUTRAL -> CharacterPose.STANDING to CharacterExpression.NEUTRAL
            }
            val framing = listOf(CharacterFraming.MEDIUM, CharacterFraming.FULL_BODY, CharacterFraming.CLOSE)[(b.chapter + usedFormats.size) % 3]
            val panel = shortest(b.sentences)?.takeIf { it.wordCount() <= 18 } ?: ""
            return Triple(VisualFormat.CHARACTER, SceneSpec.Character(pose, expr, framing, "", panel), "Presenter beat (${b.mood.name.lowercase()})")
        }
        // 2. Real data series → chart
        val series = dossier.series.firstOrNull { s -> metricWords(s.title).any { lower.contains(it) } }
        if (series != null && allowed(VisualFormat.LINE_CHART) && allowed(VisualFormat.BAR_CHART) && series.id !in usedNumbers) {
            usedNumbers += series.id
            val src = dossier.source(series.sourceId)
            val label = src?.let { "${it.publisher} (${it.id})" } ?: "SEC XBRL"
            return if (series.points.size <= 8) Triple(VisualFormat.BAR_CHART, SceneSpec.Bars(series.title, series.unit, series.points, -1, label), "Narration discusses ${series.title}; real reported data")
            else Triple(VisualFormat.LINE_CHART, SceneSpec.Line(series.title, series.unit, series.points, label), "Trend of ${series.title}; real reported data")
        }
        // 3. A sourced figure → big number (only from a claim, never invented)
        val numClaim = b.claims.firstOrNull { c -> c.numbers.any { n -> isMoneyOrPercent(n) && (c.id + n) !in usedNumbers } && c.displayable }
        if (numClaim != null && allowed(VisualFormat.BIG_NUMBER)) {
            val n = numClaim.numbers.first { isMoneyOrPercent(it) }
            parseDisplayNumber(n, script.language)?.let { (value, prefix, suffix, dec) ->
                usedNumbers += numClaim.id + n
                val label = b.sentences.firstOrNull { s -> s.text.contains(n.filter(Char::isDigit).take(2)) }?.text?.let { Text.truncateWords(it, 14) } ?: Text.truncateWords(numClaim.text, 14)
                val src = numClaim.sourceIds.firstOrNull()?.let { dossier.source(it) }
                val qualifier = when (numClaim.status) { ClaimStatus.ESTIMATE -> " · ESTIMATE"; ClaimStatus.ALLEGATION -> " · ALLEGED"; ClaimStatus.UNVERIFIED -> " · NOT LIVE-VERIFIED"; else -> "" }
                return Triple(VisualFormat.BIG_NUMBER, SceneSpec.BigNumber(value, prefix, suffix, dec, label, (src?.let { "${it.publisher} (${it.id})" } ?: "") + qualifier), "Sourced figure from ${numClaim.id}")
            }
        }
        // 4. Two figures contrasted → comparison
        if (allowed(VisualFormat.COMPARISON) && Regex("""\b(while|whereas|compared|versus|vs\.?|instead|mientras|frente a|während|verglichen)\b""").containsMatchIn(lower)) {
            val nums = b.claims.flatMap { it.numbers }.filter { isMoneyOrPercent(it) }.distinct()
            if (nums.size >= 2) {
                val c0 = b.claims.first { it.numbers.contains(nums[0]) }; val c1 = b.claims.first { it.numbers.contains(nums[1]) }
                return Triple(VisualFormat.COMPARISON, SceneSpec.Comparison(Text.truncateWords(c0.text, 6), nums[0], Text.truncateWords(c1.text, 6), nums[1], Text.truncateWords(text, 14)), "Narration contrasts two sourced figures")
            }
        }
        // 5. Dates → timeline
        val years = Text.years(text)
        if (years.isNotEmpty() && dossier.timeline.size >= 3 && allowed(VisualFormat.TIMELINE)) {
            val evs = dossier.timeline.take(12)
            val focus = evs.indexOfFirst { e -> years.any { y -> e.date.contains(y) } && (b.claims.any { it.id == e.claimId } || true) }
                .let { f -> evs.indexOfFirst { e -> b.claims.any { it.id == e.claimId } }.takeIf { it >= 0 } ?: f }
            if (focus >= 0) return Triple(VisualFormat.TIMELINE, SceneSpec.Timeline(evs.map { it.copy(label = Text.truncateWords(it.label, 7)) }, focus), "Narration anchors events in ${years.first()}")
        }
        // 6. Places → map
        val places = MapData.places.keys.filter { k -> k.length > 3 && Regex("\\b${Regex.escape(k)}\\b").containsMatchIn(lower) }
            .sortedByDescending { it.length }.distinctBy { MapData.places[it] }.take(4)
        if (places.isNotEmpty() && allowed(VisualFormat.MAP) && (places.size >= 2 || idea.contains("map") || usedFormats.none { it == VisualFormat.MAP })) {
            return Triple(VisualFormat.MAP, SceneSpec.MapScene(places.map { it.replaceFirstChar(Char::uppercase) }, ""), "Narration references ${places.joinToString()}")
        }
        // 7. Primary documents → document close-up with the real excerpt
        fun docOk(s: Source) = (s.kind.tier <= 6 && s.id !in usedDocs) || (s.kind == SourceKind.USER_PROVIDED && usedFormats.count { it == VisualFormat.DOCUMENT } < 6 && usedFormats.takeLast(6).none { it == VisualFormat.DOCUMENT })
        val docClaim = b.claims.firstOrNull { c -> c.displayable && c.sourceIds.any { s -> dossier.source(s)?.let(::docOk) == true } }
        if (docClaim != null && allowed(VisualFormat.DOCUMENT)) {
            val src = docClaim.sourceIds.mapNotNull { dossier.source(it) }.first(::docOk)
            // Show the passage around the cited claim, so the highlighted line is the evidence itself.
            val all = Text.sentences(if (src.kind == SourceKind.USER_PROVIDED) src.excerpt + " " + dossier.claims.filter { it.sourceIds.contains(src.id) }.joinToString(" ") { it.text } else src.excerpt).distinct()
            val hi = all.indices.maxByOrNull { Text.jaccard(Text.shingles(all[it], 1), Text.shingles(docClaim.text, 1)) } ?: 0
            val lines = all.subList((hi - 3).coerceAtLeast(0), (hi + 5).coerceAtMost(all.size))
            val highlight = all.getOrElse(hi) { "" }
            val stamp = when (src.kind) { SourceKind.SEC_FILING -> "SEC filing"; SourceKind.COURT -> "Court record"; SourceKind.GOVERNMENT -> "Official record"; SourceKind.REGULATORY -> "Regulator"; SourceKind.FINANCIAL_REPORT -> "Financial report"; SourceKind.USER_PROVIDED -> "Research notes"; else -> "Document" }
            if (src.kind != SourceKind.USER_PROVIDED) usedDocs += src.id
            return Triple(VisualFormat.DOCUMENT, SceneSpec.Document(src.title, lines, highlight, stamp, "${src.publisher} (${src.id})"), "Evidence ${docClaim.id} shown in its source (${src.kind.label})")
        }
        // 8. Quotes — only when the quoted words exist verbatim in a source excerpt
        //    and the speaker is named in the evidence ("<Name> wrote/said/warned ... : "quote"").
        Regex("""[“"]([^”"]{25,240})[”"]""").find(text)?.let { m ->
            val q = m.groupValues[1].trim()
            val claim = dossier.claims.firstOrNull { it.text.contains(q.take(30)) && it.displayable }
            val src = claim?.sourceIds?.mapNotNull { dossier.source(it) }?.firstOrNull { s -> s.excerpt.contains(q.take(30)) || claim.text.contains(q.take(30)) }
            val speaker = claim?.let { Regex("""([A-Z][a-z]+(?:\s[A-Z][a-z.]+){1,3})\s+(?:wrote|said|warned|told|stated|testified|declared)""").find(it.text)?.groupValues?.get(1) }
            if (src != null && speaker != null && q.split(' ').size >= 5 && allowed(VisualFormat.QUOTE)) {
                val year = claim.dates.firstOrNull()?.let { ", $it" } ?: ""
                return Triple(VisualFormat.QUOTE, SceneSpec.Quote(q, "$speaker$year"), "Verbatim quote by $speaker found in ${src.id} (${claim.id})")
            }
        }
        // 9. Several organisations → network
        val ents = dossier.keyEntities.filter { e -> e.length > 2 && lower.contains(e.lowercase()) }.distinct()
        if (ents.size >= 3 && allowed(VisualFormat.NETWORK)) return Triple(VisualFormat.NETWORK, SceneSpec.Network(ents.first(), ents.drop(1).take(6), ""), "Relationships between ${ents.size} entities")
        // 10. Short, strong statement or question → kinetic typography
        val strong = shortest(b.sentences)
        val kineticShare = usedFormats.count { it == VisualFormat.KINETIC_TEXT }.toDouble() / usedFormats.size.coerceAtLeast(1)
        if (strong != null && strong.wordCount() in 4..16 && allowed(VisualFormat.KINETIC_TEXT) && kineticShare < 0.2 && usedFormats.takeLast(2).none { it == VisualFormat.KINETIC_TEXT } &&
            (strong.endsWith("?") || b.mood in setOf(MusicMood.REVEAL, MusicMood.TENSION) || usedFormats.takeLast(4).none { it == VisualFormat.KINETIC_TEXT })) {
            return Triple(VisualFormat.KINETIC_TEXT, SceneSpec.Kinetic(strong, emphasis(strong)), "Key line set as typography")
        }
        // 11. Generated illustration if available
        illustrations[b.segmentId]?.let { return Triple(VisualFormat.ILLUSTRATION, SceneSpec.Illustration(it, ""), "Generated still illustration with camera motion (not video)") }
        // 12. Atmospheric procedural b-roll matched to meaning
        val kind = brollFor(lower + " " + idea)
        usedBroll += kind
        return Triple(VisualFormat.BROLL, SceneSpec.Broll(kind, ""), "Atmosphere: ${kind.name.lowercase()} for ${b.mood.name.lowercase()} beat")
    }

    private fun brollFor(s: String): BrollKind {
        val ranked = listOf(
            BrollKind.TICKER_TAPE to listOf("stock", "share", "market", "investor", "price", "trading", "wall street", "acci", "börse", "aktie"),
            BrollKind.PAPER_STORM to listOf("document", "accounting", "filing", "report", "audit", "shred", "paper", "contrat", "bilanz", "contab"),
            BrollKind.BOARDROOM to listOf("board", "executive", "ceo", "meeting", "director", "management", "chairman", "consejo", "vorstand"),
            BrollKind.SKYLINE_NIGHT to listOf("city", "headquarters", "tower", "office", "building", "houston", "new york", "ciudad", "stadt"),
            BrollKind.DATA_GRID to listOf("technology", "data", "software", "network", "online", "digital", "energy", "trading platform"),
            BrollKind.TRADING_FLOOR_LIGHTS to listOf("money", "wealth", "fortune", "party", "success", "dinero", "geld"),
        ).map { (k, words) -> k to words.count { s.contains(it) } }.sortedByDescending { it.second }
        val last = usedBroll.lastOrNull()
        return ranked.firstOrNull { it.second > 0 && it.first != last }?.first
            ?: BrollKind.entries.filter { it != last }[(usedBroll.size * 3) % (BrollKind.entries.size - 1)]
    }

    private fun nextCamera(f: VisualFormat): CameraMove = when (f) {
        VisualFormat.BAR_CHART, VisualFormat.LINE_CHART, VisualFormat.TIMELINE, VisualFormat.MAP, VisualFormat.NETWORK -> CameraMove.STATIC
        VisualFormat.CHARACTER -> listOf(CameraMove.PUSH_IN, CameraMove.STATIC)[cameraIdx++ % 2]
        else -> listOf(CameraMove.PUSH_IN, CameraMove.PAN_LEFT, CameraMove.DRIFT_UP, CameraMove.PULL_OUT, CameraMove.PAN_RIGHT, CameraMove.DRIFT_DOWN)[cameraIdx++ % 6]
    }

    private fun pickTransition(chapterStart: Boolean = false, reveal: Boolean = false): TransitionType {
        val t = when {
            chapterStart -> if (lastTransition == TransitionType.GOLD_WIPE) TransitionType.DIP_TO_BLACK else TransitionType.GOLD_WIPE
            reveal -> if (lastTransition == TransitionType.ZOOM_THROUGH) TransitionType.CROSSFADE else TransitionType.ZOOM_THROUGH
            else -> listOf(TransitionType.CUT, TransitionType.CROSSFADE, TransitionType.CUT, TransitionType.PUSH_LEFT, TransitionType.CUT, TransitionType.CROSSFADE)[usedFormats.size % 6]
        }
        val r = if (t == lastTransition && t != TransitionType.CUT) TransitionType.CUT else t
        lastTransition = r
        return r
    }

    private fun shortest(s: List<SentenceTiming>) = s.map { it.text }.filter { it.wordCount() >= 4 }.minByOrNull { it.wordCount() }

    private fun emphasis(s: String): List<String> = s.split(' ').map { it.trim('.', ',', '"', '?', '!', ':', ';', '“', '”') }
        .filter { w -> w.any(Char::isDigit) || (w.length > 3 && w[0].isUpperCase() && s.indexOf(w) > 0) || w.length >= 9 }.take(3)

    private fun metricWords(title: String): List<String> {
        val t = title.lowercase()
        return when {
            "revenue" in t -> listOf("revenue", "sales", "ingresos", "umsatz")
            "net income" in t -> listOf("net income", "profit", "loss", "beneficio", "pérdida", "gewinn", "verlust")
            "assets" in t -> listOf("assets", "activos", "vermögen")
            "debt" in t -> listOf("debt", "deuda", "schulden")
            else -> listOf(t)
        }
    }

    private fun isMoneyOrPercent(n: String) = n.contains('$') || n.contains('€') || n.contains('£') || n.contains('%') ||
        Regex("(?i)billion|million|trillion|percent|bn|mil millones|millones|milliarden|millionen|prozent|por ciento").containsMatchIn(n)

    data class DisplayNumber(val value: Double, val prefix: String, val suffix: String, val decimals: Int)

    companion object {
        fun parseDisplayNumber(n: String, lang: Language): DisplayNumber? {
            val prefix = n.firstOrNull { it == '$' || it == '€' || it == '£' }?.toString() ?: ""
            val digits = Regex("""\d[\d,.]*""").find(n)?.value ?: return null
            val lower = n.lowercase()
            val suffix = when {
                lower.contains('%') || lower.contains("percent") || lower.contains("por ciento") || lower.contains("prozent") -> "%"
                Regex("trillion").containsMatchIn(lower) -> "T"
                Regex("billion|\\bbn\\b|mil millones|milliarden").containsMatchIn(lower) -> "B"
                Regex("million|millones|millionen").containsMatchIn(lower) -> "M"
                else -> ""
            }
            val v = (if (suffix in listOf("B", "M", "T")) Text.numericValue(digits, lang) else Text.numericValue(digits, lang)) ?: return null
            val dec = if (digits.contains('.') && lang == Language.EN || (lang != Language.EN && digits.contains(','))) digits.substringAfterLast(if (lang == Language.EN) '.' else ',').length.coerceAtMost(2) else 0
            return DisplayNumber(v, prefix, suffix, if (suffix == "" && v >= 1000) 0 else dec)
        }
    }
}
