package dev.thorreader.app.engine

import dev.thorreader.app.listen.Mark
import dev.thorreader.app.listen.SpokenText
import dev.thorreader.app.listen.TextMatch
import java.lang.Character.UnicodeScript

/**
 * The text of a chapter as MuPDF drew it: its words, and where they are. Places in it are counted in letters (letters and
 * digits, as in [TextMatch]): the same ones in the same order whatever the font, its size and the margins, unlike the lines
 * and the hyphens. (Checked over sizes, widths and fonts: PLAN.md, "Words".) Pure, unit-tested (ChapterTextTest).
 */
class ChapterText private constructor(
    private val n: Int, private val cps: IntArray, private val box: FloatArray, private val line: IntArray, private val spaced: BooleanArray,
    private val linePage: IntArray, private val lineY: FloatArray, private val blocks: IntArray,
) {
    /** Takes the characters as MuPDF walks through them. */
    class Builder {
        private var n = 0
        private var cps = IntArray(4096)
        private var box = FloatArray(4096 * 4)
        private var line = IntArray(4096)
        private var spaced = BooleanArray(4096)
        private var lines = 0
        private var linePage = IntArray(256)
        private var lineY = FloatArray(512)
        private var space = true
        private val blocks = IntList()

        /** What follows is apart from what came before, as far as MuPDF can tell: a paragraph, a title. */
        fun block() = blocks.add(n)

        fun line(page: Int, y0: Float, y1: Float) {
            if (lines == linePage.size) {
                linePage = linePage.copyOf(lines * 2)
                lineY = lineY.copyOf(lines * 4)
            }
            linePage[lines] = page
            lineY[lines * 2] = y0
            lineY[lines * 2 + 1] = y1
            lines++
            space = true
        }

        fun char(cp: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
            if (Character.isWhitespace(cp) || cp == 0xA0 || lines == 0) {
                space = true
                return
            }
            if (n == cps.size) {
                cps = cps.copyOf(n * 2)
                box = box.copyOf(n * 8)
                line = line.copyOf(n * 2)
                spaced = spaced.copyOf(n * 2)
            }
            cps[n] = cp
            box[n * 4] = x0; box[n * 4 + 1] = y0; box[n * 4 + 2] = x1; box[n * 4 + 3] = y1
            line[n] = lines - 1
            spaced[n] = space
            space = false
            n++
        }

        fun build() = ChapterText(
            n, cps.copyOf(n), box.copyOf(n * 4), line.copyOf(n), spaced.copyOf(n), linePage.copyOf(lines), lineY.copyOf(lines * 2), blocks.toArray(),
        )
    }

    /** How many letters come before each character. */
    private val rank = IntArray(n + 1)

    /** How long the text is before each character, its spaces counted. */
    private val chars = IntArray(n + 1)

    /** The first and the last character of each word. */
    private val first: IntArray
    private val last: IntArray

    val letters: Int
    val words: Int get() = first.size

    init {
        for (k in 0 until n) {
            rank[k + 1] = rank[k] + if (TextMatch.letter(cps[k]) != 0) 1 else 0
            chars[k + 1] = chars[k] + Character.charCount(cps[k]) + if (spaced[k]) 1 else 0
        }
        letters = rank[n]
        val from = IntList()
        val to = IntList()
        var k = 0
        while (k < n) {
            if (TextMatch.letter(cps[k]) == 0) {
                k++
                continue
            }
            val end = endOfWord(k)
            from.add(k)
            to.add(end)
            k = end + 1
        }
        first = from.toArray()
        last = to.toArray()
    }

    private fun endOfWord(start: Int): Int {
        var e = start
        val single = alone(cps[start])
        while (e + 1 < n) {
            val j = e + 1
            if (spaced[j]) break
            if (joins(cps[j])) {
                e = j
                continue
            }
            if (single) break
            if (TextMatch.letter(cps[j]) != 0 && !alone(cps[j])) {
                e = j
                continue
            }
            // "it's", "well-known", "3.14"; and a word that goes on on the next line, after its hyphen.
            val on = j + 1 < n && TextMatch.letter(cps[j + 1]) != 0 && !alone(cps[j + 1])
            if (!on || cps[j] !in INSIDE || (spaced[j + 1] && !cut(j))) break
            e = j + 1
        }
        return e
    }

    /** The hyphen [k] ends its line, and the text goes on on the next one. */
    private fun cut(k: Int): Boolean = cps[k] in HYPHENS && k + 1 < n && line[k + 1] == line[k] + 1

    // ---- letters and words ------------------------------------------------------------------------

    /** Word [w] is the letters from this one... */
    fun from(w: Int): Int = rank[first[w]]

    /** ...until this one, which isn't in it. */
    fun until(w: Int): Int = rank[last[w] + 1]

    /** The word with the letter [at], or the nearest. */
    fun wordAt(at: Int): Int {
        var lo = 0
        var hi = words - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (until(mid) > at) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** The character that is the letter [at]. */
    private fun glyph(at: Int): Int {
        var lo = 0
        var hi = n - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (rank[mid + 1] > at) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** The words of the letters [from] until [until], as they read: no hyphen that only a line's end put there. */
    fun text(from: Int, until: Int): String {
        if (from !in 0 until until || until > letters) return ""
        val a = glyph(from)
        val b = last[wordAt(until - 1)].takeIf { rank[it + 1] == until } ?: glyph(until - 1)
        return readGlyphs(a, b)
    }

    /** Where the letters [from] until [until] are, a [Mark] for each line. [whole]: with the quotes, full stops... that touch them. */
    fun lines(from: Int, until: Int, whole: Boolean = false): List<Mark> {
        if (from !in 0 until until || until > letters) return emptyList()
        return if (whole) glyphLines(before(glyph(from)), after(glyph(until - 1))) else glyphLines(glyph(from), glyph(until - 1))
    }

    private fun before(k: Int): Int {
        var a = k
        while (a > 0 && !spaced[a] && TextMatch.letter(cps[a - 1]) == 0) a--
        return a
    }

    private fun after(k: Int): Int {
        var b = k
        while (b + 1 < n && !spaced[b + 1] && TextMatch.letter(cps[b + 1]) == 0) b++
        return b
    }

    /** How much of the whole [lines] of the letters [from] until [until] comes before the letter [at], 0..1, counted as [Mark.chars]. */
    fun share(from: Int, until: Int, at: Int): Float {
        if (from !in 0 until until || until > letters || at <= from) return 0f
        val a = before(glyph(from))
        return (glyph(minOf(at, until - 1)) - a).toFloat() / (after(glyph(until - 1)) - a + 1)
    }

    // ---- reading aloud ----------------------------------------------------------------------------

    /**
     * The whole text, for a voice: no hyphen that only a line's end put there. [paragraphs]: the letters its paragraphs and
     * titles start with (see the function of that name); null: MuPDF's blocks.
     */
    fun spoken(paragraphs: IntArray? = null): SpokenText {
        val begins = BooleanArray(n)
        if (paragraphs == null) for (k in blocks) if (k < n) begins[k] = true
        paragraphs?.forEach { at ->
            if (at !in 0 until letters) return@forEach
            // Between the letter before and this one: a paragraph is on a new line, with its dash or its quote.
            val gap = (if (at == 0) 0 else glyph(at - 1) + 1)..glyph(at)
            for (k in gap) if (k == 0 || line[k] != line[k - 1]) begins[k] = true
        }
        val out = StringBuilder(n + n / 4)
        val ranks = IntList()
        val starts = IntList()
        for (k in 0 until n) {
            if (k > 0 && (begins[k] || (spaced[k] && !cut(k - 1) && !(alone(cps[k]) && alone(cps[k - 1]))))) {
                out.append(' ')
                ranks.add(rank[k])
            }
            if (k == 0 || begins[k]) starts.add(out.length)
            if (cps[k] == SOFT) continue
            out.appendCodePoint(cps[k])
            repeat(Character.charCount(cps[k])) { ranks.add(rank[k]) }
        }
        return SpokenText(out.toString(), ranks.toArray(), starts.toArray(), letters)
    }

    /** The letters that paragraphs and titles start with, from the chapter's [html]; null: it doesn't read like the pages. */
    fun paragraphs(html: String): IntArray? {
        val breaks = ArrayList<Int>()
        val there = TextMatch.scan(html, emptySet(), breaks = breaks).letters
        val at = TextMatch.align(there, lettersHere)
        if (at.count { it >= 0 } < letters / 2) return null
        val out = IntList()
        for (b in breaks) {
            var i = b
            while (i < at.size && at[i] < 0) i++
            if (i < at.size) out.add(at[i])
        }
        return out.toArray()
    }

    fun lines(word: Int): List<Mark> = glyphLines(first[word], last[word])

    private fun glyphLines(a: Int, b: Int): List<Mark> {
        val out = ArrayList<Mark>()
        var k = a
        while (k <= b) {
            val l = line[k]
            var x0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            val start = k
            while (k <= b && line[k] == l) {
                x0 = minOf(x0, box[k * 4])
                x1 = maxOf(x1, box[k * 4 + 2])
                k++
            }
            out += Mark(linePage[l], x0, lineY[l * 2], x1, lineY[l * 2 + 1], k - start)
        }
        return out
    }

    /** The words that start on [unit], in the order of the text. */
    fun wordsOn(unit: SliceUnit): IntArray {
        val out = IntList()
        for (w in 0 until words) {
            val l = line[first[w]]
            if (linePage[l] != unit.page) continue
            val middle = (lineY[l * 2] + lineY[l * 2 + 1]) / 2f
            if (middle >= unit.y0 && middle < unit.y1) out.add(w)
        }
        return out.toArray()
    }

    /** The line word [word] starts on, as far as the word goes on it. */
    fun box(word: Int): Mark = glyphLines(first[word], last[word])[0]

    /** The word of [unit] nearest to ([x], [y]), in its page's points, at most [reach] away; null: none. */
    fun wordNear(unit: SliceUnit, x: Float, y: Float, reach: Float = Float.MAX_VALUE): Int? {
        var best = -1
        var from = Float.MAX_VALUE
        for (w in 0 until words) {
            if (linePage[line[first[w]]] > unit.page) break
            if (linePage[line[last[w]]] < unit.page) continue
            for (k in first[w]..last[w]) {
                val l = line[k]
                if (linePage[l] != unit.page) continue
                val y0 = lineY[l * 2]
                val y1 = lineY[l * 2 + 1]
                if ((y0 + y1) / 2f < unit.y0 || (y0 + y1) / 2f >= unit.y1) continue
                val dy = maxOf(y0 - y, y - y1, 0f)
                val dx = maxOf(box[k * 4] - x, x - box[k * 4 + 2], 0f)
                if (dx > reach || dy > reach) continue
                // The nearest line first, then the nearest word of it.
                val d = dy * 1000f + dx
                if (d < from) { from = d; best = w }
            }
        }
        return best.takeIf { it >= 0 }
    }

    /** From word [start] towards [to]: the furthest one so that the words between them are [max] characters at most. */
    fun reach(start: Int, to: Int, max: Int): Int {
        val step = if (to < start) -1 else 1
        var w = start
        while (w != to && textLength(minOf(start, w + step), maxOf(start, w + step)) <= max) w += step
        return w
    }

    /** Keep whole words, including punctuation, without reading into the next page. */
    internal fun lastLines(page: SliceUnit, limit: Int = 240): String? {
        val range = wordsOn(page)
        val end = range.lastOrNull { w ->
            val l = line[last[w]]
            linePage[l] == page.page && (lineY[l * 2] + lineY[l * 2 + 1]) / 2f < page.y1
        } ?: return null
        val start = reach(end, range.first(), limit)
        if (textLength(start, end) > limit) return null
        return readGlyphs(before(first[start]), after(last[end]))
    }

    private fun readGlyphs(a: Int, b: Int): String = buildString {
        for (k in a..b) {
            if (k > a && spaced[k] && !cut(k - 1) && !(alone(cps[k]) && alone(cps[k - 1]))) append(' ')
            if (cps[k] != SOFT) appendCodePoint(cps[k])
        }
    }

    /** At least as long as [text] of the words [a] to [b]. */
    private fun textLength(a: Int, b: Int): Int = chars[last[b] + 1] - chars[first[a]]

    /** Word [w] is written from right to left. */
    fun rtl(w: Int): Boolean = when (Character.getDirectionality(cps[first[w]])) {
        Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
        else -> false
    }

    // ---- finding a highlight again -----------------------------------------------------------------

    /** Where the words [quote], once the letters [from] until [until], are now: there, else the nearest ones that read the same; null: gone. */
    fun find(from: Int, until: Int, quote: String?): IntRange? {
        val there = (from until until).takeIf { from >= 0 && from < until && until <= letters }
        val want = quote?.let(::lettersOf)?.takeIf { it.isNotEmpty() } ?: return there
        val all = lettersHere
        fun at(k: Int): Boolean {
            if (k < 0 || k + want.size > all.size) return false
            for (i in want.indices) if (all[k + i] != want[i]) return false
            return true
        }
        if (there != null && until - from == want.size && at(from)) return there
        val near = from.coerceIn(0, all.size)
        for (d in 0..all.size) {
            if (at(near - d)) return near - d until near - d + want.size
            if (at(near + d)) return near + d until near + d + want.size
        }
        return null
    }

    private val lettersHere: IntArray by lazy {
        val out = IntArray(letters)
        for (k in 0 until n) TextMatch.letter(cps[k]).let { if (it != 0) out[rank[k]] = it }
        out
    }

    private class IntList {
        private var a = IntArray(256)
        private var n = 0
        fun add(v: Int) {
            if (n == a.size) a = a.copyOf(n * 2)
            a[n++] = v
        }
        fun toArray(): IntArray = a.copyOf(n)
    }

    companion object {
        /** MuPDF's sign for a hyphen that isn't in the text. */
        private const val SOFT = 0xAD
        private val HYPHENS = setOf(SOFT, '-'.code, 0x2010)

        /** Between two letters, these don't end a word. */
        private val INSIDE = HYPHENS + setOf('\''.code, 0x2019, '.'.code, ','.code, 0xB7, 0x2011, '_'.code, '@'.code)

        /** Accents written apart from their letter. */
        private fun joins(cp: Int): Boolean = when (Character.getType(cp)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt() -> true
            else -> false
        }

        /** Written without spaces: each letter is a word of its own. */
        private fun alone(cp: Int): Boolean = cp >= 0xE00 && when (UnicodeScript.of(cp)) {
            UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER,
            UnicodeScript.MYANMAR,
            -> true
            else -> cp == 0x30FC // the long vowel of kana
        }

        fun lettersOf(s: String): IntArray = s.codePoints().map(TextMatch::letter).filter { it != 0 }.toArray()
    }
}
