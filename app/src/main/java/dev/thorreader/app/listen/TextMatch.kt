package dev.thorreader.app.listen

/**
 * Finds the sentences of a chapter among the characters MuPDF drew. MuPDF only tells how far down
 * a page an id is, not where in the line, so the text itself is matched: letters and digits only,
 * in lower case (spaces, hyphens and punctuation can differ between the HTML and the page).
 */
object TextMatch {
    /** The letters of a chapter's HTML, and for each id asked for, which of them are inside it. */
    class Html(val letters: IntArray, val ranges: Map<String, IntRange>)

    /** What counts of a character: its lower case if it is a letter or a digit, else 0. */
    fun letter(cp: Int): Int = if (Character.isLetterOrDigit(cp)) Character.toLowerCase(cp) else 0

    private val VOID = setOf("br", "hr", "img", "input", "link", "meta", "col", "area", "base", "embed", "source", "track", "wbr", "param")
    private val HIDDEN = setOf("head", "script", "style", "template")
    /** Tags that part two words when the text is read without them. */
    private val BLOCKS = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "br", "hr", "tr", "td", "th", "table", "section", "article", "aside",
        "blockquote", "dd", "dt", "figure", "figcaption", "header", "footer", "nav", "body",
    )
    private val ID = Regex("""\sid\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val ENTITIES = mapOf(
        "amp" to '&', "lt" to '<', "gt" to '>', "quot" to '"', "apos" to '\'', "nbsp" to ' ', "eacute" to 'é', "egrave" to 'è',
        "ecirc" to 'ê', "euml" to 'ë', "agrave" to 'à', "acirc" to 'â', "auml" to 'ä', "aacute" to 'á', "ccedil" to 'ç', "ocirc" to 'ô',
        "ouml" to 'ö', "oacute" to 'ó', "ugrave" to 'ù', "ucirc" to 'û', "uuml" to 'ü', "uacute" to 'ú', "icirc" to 'î', "iuml" to 'ï',
        "iacute" to 'í', "ntilde" to 'ñ', "szlig" to 'ß', "oelig" to 'œ', "aelig" to 'æ', "oslash" to 'ø', "aring" to 'å', "atilde" to 'ã', "otilde" to 'õ',
    )

    private class Open(val name: String, val id: String?, val from: Int)

    /**
     * Lenient: a book's HTML is not always well formed. [text]: also gets the text itself, as it is read. [breaks]: also gets
     * how many letters come before each start or end of a paragraph, a title... (an empty line counts, one `br` doesn't).
     */
    fun scan(html: String, ids: Set<String>, text: StringBuilder? = null, breaks: MutableList<Int>? = null): Html {
        var letters = IntArray(html.length / 2 + 16)
        var n = 0
        fun add(cp: Int) {
            text?.appendCodePoint(cp)
            val l = letter(cp)
            if (l == 0) return
            if (n == letters.size) letters = letters.copyOf(n * 2)
            letters[n++] = l
        }
        val ranges = HashMap<String, IntRange>()
        val open = ArrayList<Open>()
        fun close(o: Open) {
            if (o.id != null && o.id !in ranges) ranges[o.id] = o.from until n
        }
        var lastBr = -1
        var i = 0
        while (i < html.length) {
            val c = html[i]
            if (c == '<') {
                if (html.startsWith("<!--", i)) {
                    i = html.indexOf("-->", i + 4).let { if (it < 0) html.length else it + 3 }
                    continue
                }
                if (html.startsWith("<![CDATA[", i)) { i += 9; continue }
                val end = tagEnd(html, i)
                val tag = html.substring(i + 1, end)
                i = end + 1
                if (tag.isEmpty() || tag[0] == '!' || tag[0] == '?') continue
                val closing = tag[0] == '/'
                val name = tag.drop(if (closing) 1 else 0).takeWhile { !it.isWhitespace() && it != '/' }.substringAfter(':').lowercase()
                if (text != null && name in BLOCKS) text.append(' ')
                if (breaks != null && name in BLOCKS) {
                    if ((name != "br" || lastBr == n) && breaks.lastOrNull() != n) breaks += n
                    if (name == "br") lastBr = n
                }
                if (closing) {
                    val at = open.indexOfLast { it.name == name }
                    // (A closing tag that was never opened is ignored; what was left open inside ends too.)
                    if (at >= 0) while (open.size > at) close(open.removeAt(open.size - 1))
                    continue
                }
                val alone = tag.endsWith("/") || name in VOID
                if (name in HIDDEN && !alone) {
                    i = html.indexOf("</$name", i, ignoreCase = true).let { if (it < 0) html.length else tagEnd(html, it) + 1 }
                    continue
                }
                val id = ID.find(tag)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }?.takeIf { it in ids }
                val o = Open(name, id, n)
                if (alone) close(o) else open += o
            } else if (c == '&') {
                val semi = html.indexOf(';', i)
                val name = if (semi in i + 2..i + 12) html.substring(i + 1, semi) else null
                val cp = name?.let(::entity)
                if (cp != null) { add(cp); i = semi + 1 } else i++
            } else {
                val cp = html.codePointAt(i)
                add(cp)
                i += Character.charCount(cp)
            }
        }
        while (open.isNotEmpty()) close(open.removeAt(open.size - 1))
        return Html(letters.copyOf(n), ranges)
    }

    internal fun entity(name: String): Int? = when {
        name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
        name.startsWith("#") -> name.drop(1).toIntOrNull()
        // Any other name is punctuation, or a letter the matching gets past.
        else -> (ENTITIES[name] ?: ENTITIES[name.lowercase()] ?: ' ').code
    }?.takeIf(Character::isValidCodePoint)

    /** The ">" that ends the tag at [from] (one inside quotes doesn't). */
    private fun tagEnd(s: String, from: Int): Int {
        var quote = '\u0000'
        for (k in from until s.length) {
            val c = s[k]
            when {
                quote != '\u0000' -> if (c == quote) quote = '\u0000'
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return k
            }
        }
        return s.length - 1
    }

    /**
     * For each letter of [a] (the HTML), its place in [b] (the page), or -1. The two are nearly
     * always the same; after a difference (a list's number, hidden text), the next [KEY] letters
     * found in both pick it up again.
     */
    fun align(a: IntArray, b: IntArray): IntArray {
        val out = IntArray(a.size) { -1 }
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            if (a[i] == b[j]) {
                out[i++] = j++
                continue
            }
            var found = false
            for (di in 0..minOf(LOOK, a.size - i - 1)) {
                val k = find(a, i + di, b, j, minOf(b.size, j + LOOK))
                if (k >= 0) {
                    i += di
                    j = k
                    found = true
                    break
                }
            }
            if (!found) {
                i += LOOK
            }
        }
        return out
    }

    /** Where the [KEY] letters at [at] in [a] ([SHORT] at least at its very end) are in [b], from [from] on. */
    private fun find(a: IntArray, at: Int, b: IntArray, from: Int, to: Int): Int {
        val len = minOf(KEY, a.size - at)
        if (len < SHORT) return -1 // a few letters are found anywhere
        for (k in from until to) {
            if (k + len > b.size) return -1
            var m = 0
            while (m < len && a[at + m] == b[k + m]) m++
            if (m == len) return k
        }
        return -1
    }

    private const val KEY = 12
    private const val SHORT = 5
    private const val LOOK = 3000
}

/** One line (or part of one) of a sentence, in points of MuPDF's tall page [page]. */
data class Mark(val page: Int, val x0: Float, val y0: Float, val x1: Float, val y1: Float, val chars: Int)

/** Collects the characters of a chapter as MuPDF walks through them, then gives each id its lines. */
class ChapterGlyphs {
    private var n = 0
    private var cps = IntArray(4096)
    private var box = FloatArray(4096 * 4)
    private var line = IntArray(4096)
    private var spaced = BooleanArray(4096)
    private val linePage = ArrayList<Int>()
    private val lineY = ArrayList<FloatArray>()
    private var space = true

    fun line(page: Int, y0: Float, y1: Float) {
        linePage += page
        lineY += floatArrayOf(y0, y1)
        space = true
    }

    fun char(cp: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        if (Character.isWhitespace(cp) || cp == 0xA0 || lineY.isEmpty()) {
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
        line[n] = lineY.size - 1
        spaced[n] = space
        space = false
        n++
    }

    /** The lines of each part of the text of [html], given as the letters in it. Empty: not on the pages. */
    fun places(html: String, parts: List<IntRange>): List<List<Mark>> {
        val glyphOf = letterGlyphs()
        val at = TextMatch.align(TextMatch.scan(html, emptySet()).letters, IntArray(glyphOf.size) { TextMatch.letter(cps[glyphOf[it]]) })
        return parts.map { part ->
            val on = part.filter { it in at.indices && at[it] >= 0 }
            if (on.isEmpty()) emptyList() else lines(glyphOf[at[on.first()]], glyphOf[at[on.last()]])
        }
    }

    private fun letterGlyphs() = (0 until n).filter { TextMatch.letter(cps[it]) != 0 }.toIntArray()

    /** The lines of every id of [ids] that has text in [html]. */
    fun marks(html: String, ids: Set<String>): Map<String, List<Mark>> {
        val text = TextMatch.scan(html, ids)
        val glyphOf = letterGlyphs()
        val at = TextMatch.align(text.letters, IntArray(glyphOf.size) { TextMatch.letter(cps[glyphOf[it]]) })
        val out = HashMap<String, List<Mark>>()
        for ((id, range) in text.ranges) {
            val first = range.firstOrNull { at[it] >= 0 } ?: continue
            val last = range.last { at[it] >= 0 }
            var from = glyphOf[at[first]]
            var to = glyphOf[at[last]]
            // The quotes, full stops... that touch it.
            while (from > 0 && !spaced[from] && TextMatch.letter(cps[from - 1]) == 0) from--
            while (to + 1 < n && !spaced[to + 1] && TextMatch.letter(cps[to + 1]) == 0) to++
            out[id] = lines(from, to)
        }
        return out
    }

    private fun lines(from: Int, to: Int): List<Mark> {
        val out = ArrayList<Mark>()
        var k = from
        while (k <= to) {
            val l = line[k]
            var x0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE
            val start = k
            while (k <= to && line[k] == l) {
                x0 = minOf(x0, box[k * 4])
                x1 = maxOf(x1, box[k * 4 + 2])
                k++
            }
            out += Mark(linePage[l], x0, lineY[l][0], x1, lineY[l][1], k - start)
        }
        return out
    }
}
