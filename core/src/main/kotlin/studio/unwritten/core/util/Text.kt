package studio.unwritten.core.util

import studio.unwritten.core.model.Language

object Text {
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "inc", "corp", "co", "ltd", "jr", "sr", "st", "vs", "etc", "u.s", "u.k",
        "no", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
        "sra", "sr", "dra", "ee.uu", "bzw", "z.b", "usw", "ca", "nr", "dt",
    )

    /** Sentence splitter aware of abbreviations, decimals ("4.2"), and initials ("J. P. Morgan"). */
    fun sentences(text: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        val s = text.replace(Regex("\\s+"), " ").trim()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            sb.append(c)
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                // absorb closing quotes/brackets and repeated punctuation
                while (i + 1 < s.length && s[i + 1] in ".!?\"'”’)]") { i++; sb.append(s[i]) }
                val next = s.getOrNull(i + 1)
                val nextNext = s.getOrNull(i + 2)
                val atEnd = next == null
                val boundary = atEnd || (next == ' ' && nextNext != null && (nextNext.isUpperCase() || nextNext.isDigit() || nextNext in "\"“‘¿¡('"))
                if (boundary && c == '.') {
                    val word = sb.toString().trimEnd('.', '"', '\'', '”', '’', ')', ']').split(' ').last().lowercase()
                    val isAbbrev = word in abbreviations || (word.length == 1 && word[0].isLetter())
                    if (isAbbrev && !atEnd) { i++; continue }
                }
                if (boundary) {
                    out += sb.toString().trim(); sb.clear()
                }
            }
            i++
        }
        if (sb.isNotBlank()) out += sb.toString().trim()
        return out.filter { it.isNotBlank() }
    }

    fun paragraphs(text: String): List<String> =
        text.split(Regex("\\n\\s*\\n")).map { it.trim().replace(Regex("\\s*\\n\\s*"), " ") }.filter { it.isNotBlank() }

    private val numberRegex = Regex("""(?<![\w.])[$€£]?(?:\d{1,3}(?:[,.]\d{3})+|\d+)(?:[.,]\d+)?(?!\d)(?:\s*(?:%|(?:percent|billion|million|trillion|thousand|bn|mil millones|millones|Milliarden|Millionen|Prozent|por ciento)\b))?""", RegexOption.IGNORE_CASE)
    private val yearRegex = Regex("""\b(1[89]\d{2}|20\d{2})\b""")

    /** Extracts numeric expressions (money, percentages, scaled numbers) excluding bare years. */
    fun numbers(text: String): List<String> = numberRegex.findAll(text).map { it.value.trim() }
        .filter { v -> v.any(Char::isDigit) && !(yearRegex.matches(v) ) && v.length > 1 }
        .toList()

    fun years(text: String): List<String> = yearRegex.findAll(text).map { it.value }.toList()

    /**
     * Normalizes a numeric expression to a canonical double in base units where possible,
     * so "$1.2 billion", "1,200 million" and "1.2bn" compare equal.
     */
    fun numericValue(expr: String, language: Language = Language.EN): Double? {
        val lower = expr.lowercase()
        val m = Regex("""(\d{1,3}(?:[,.\s]\d{3})*(?:[.,]\d+)?|\d+(?:[.,]\d+)?)""").find(lower) ?: return null
        var raw = m.value.replace(" ", "")
        // Decide decimal separator: German/Spanish use ',' as decimal.
        val lastComma = raw.lastIndexOf(','); val lastDot = raw.lastIndexOf('.')
        raw = when {
            lastComma >= 0 && lastDot >= 0 -> if (lastComma > lastDot) raw.replace(".", "").replace(',', '.') else raw.replace(",", "")
            lastComma >= 0 -> {
                val decimals = raw.length - lastComma - 1
                if (decimals == 3 && language == Language.EN) raw.replace(",", "") else if (decimals == 3 && raw.count { it == ',' } > 1) raw.replace(",", "") else if (decimals == 3) raw.replace(",", "") else raw.replace(',', '.')
            }
            lastDot >= 0 -> {
                val decimals = raw.length - lastDot - 1
                if (decimals == 3 && language != Language.EN && raw.count { it == '.' } >= 1 && !lower.contains("billion") && !lower.contains("million")) raw.replace(".", "") else raw
            }
            else -> raw
        }
        val base = raw.toDoubleOrNull() ?: return null
        val mult = when {
            Regex("trillion|billones|billionen").containsMatchIn(lower) -> 1e12
            Regex("billion|\\bbn\\b|mil millones|milliarden|\\d\\s*b\\b").containsMatchIn(lower) -> 1e9
            Regex("million|millones|millionen|\\d\\s*m\\b").containsMatchIn(lower) -> 1e6
            Regex("thousand|\\bk\\b|mil\\b|tausend").containsMatchIn(lower) -> 1e3
            else -> 1.0
        }
        return base * mult
    }

    fun normalizeForCompare(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Word n-gram shingles for repetition / duplicate detection. */
    fun shingles(s: String, n: Int = 3): Set<String> {
        val w = normalizeForCompare(s).split(' ').filter { it.isNotBlank() }
        if (w.size < n) return setOf(w.joinToString(" "))
        return (0..w.size - n).map { w.subList(it, it + n).joinToString(" ") }.toSet()
    }

    private val stop = setOf("the", "a", "an", "of", "in", "on", "at", "to", "and", "or", "was", "were", "is", "its", "it", "by", "for", "with", "that", "this", "de", "la", "el", "los", "las", "en", "y", "der", "die", "das", "und", "im", "von", "mit")

    /** Content-word set with naive stemming, for claim similarity. */
    fun contentWords(s: String): Set<String> = normalizeForCompare(s).split(' ').filter { it.isNotBlank() && it !in stop }
        .map { if (it.length > 4 && it.endsWith("s")) it.dropLast(1) else it }.toSet()

    fun jaccard(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() && b.isEmpty()) 1.0 else a.intersect(b).size.toDouble() / a.union(b).size

    /** 64-bit SimHash over word 3-grams for near-duplicate document detection. */
    fun simHash(s: String): Long {
        val v = IntArray(64)
        for (sh in shingles(s, 3)) {
            var h = 1125899906842597L
            for (ch in sh) h = 31 * h + ch.code
            h = h xor (h ushr 33); h *= -0xae502812aa7333L; h = h xor (h ushr 33)
            for (bit in 0 until 64) v[bit] += if ((h ushr bit) and 1L == 1L) 1 else -1
        }
        var out = 0L
        for (bit in 0 until 64) if (v[bit] > 0) out = out or (1L shl bit)
        return out
    }

    fun hamming(a: Long, b: Long) = java.lang.Long.bitCount(a xor b)

    fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style|noscript|svg|nav|footer|header)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>|</li>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: " " }
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n\n")
        .trim()

    fun truncateWords(s: String, maxWords: Int): String {
        val w = s.trim().split(Regex("\\s+"))
        return if (w.size <= maxWords) s.trim() else w.take(maxWords).joinToString(" ") + "…"
    }
}
