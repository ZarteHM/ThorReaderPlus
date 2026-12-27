package dev.thorreader.app.search

import dev.thorreader.app.listen.TextMatch

/** One place where the words searched for are, with the text around it. */
data class Hit(
    /** Place of the words in the chapter's text ([ChapterText.text]). */
    val start: Int,
    val end: Int,
    val before: String,
    val words: String,
    val after: String,
    /** Which letter of the chapter it starts at: what [TextMatch] places on the pages. */
    val letter: Int,
    /** 0..1 through the chapter. */
    val fraction: Float,
) {
    /** The letters of [words], counted through the chapter. */
    val letters: IntRange get() = letter until letter + words.codePoints().filter { TextMatch.letter(it) != 0 }.count().toInt()
}

/** The text of a chapter as it is read, without its HTML. */
class ChapterText(val text: String)

/**
 * Searching in a book: straight in the text of its chapters, nothing has to be laid out. Capitals,
 * accents and the shape of quotes don't count ("eleve" finds "Élève"). Pure, unit-tested.
 */
object BookSearch {
    const val AROUND = 60

    private val SPACES = Regex("""[\s\u00A0]+""")

    fun text(html: String): ChapterText {
        // (The same reader as the one that finds the letters on the pages: they count alike.)
        val read = StringBuilder(html.length / 2 + 16)
        TextMatch.scan(html, emptySet(), read)
        return ChapterText(read.replace(SPACES, " ").trim())
    }

    /** At most [max] places of [query] in [chapter]. Fewer than 2 letters find nothing. */
    fun find(chapter: ChapterText, query: String, max: Int = 200): List<Hit> {
        val q = Folded(query.trim().replace(SPACES, " "))
        if (q.length < 2) return emptyList()
        val wanted = q.string()
        val text = chapter.text
        val t = Folded(text)
        val all = t.string()
        val out = ArrayList<Hit>()
        var letters = 0
        var counted = 0
        var at = all.indexOf(wanted)
        while (at >= 0 && out.size < max) {
            val start = t.from[at]
            val end = t.from[at + wanted.length - 1] + 1
            while (counted < start) {
                val cp = text.codePointAt(counted)
                if (TextMatch.letter(cp) != 0) letters++
                counted += Character.charCount(cp)
            }
            out += Hit(
                start, end, before(text, start), text.substring(start, end), after(text, end), letters, start.toFloat() / text.length,
            )
            at = all.indexOf(wanted, at + wanted.length)
        }
        return out
    }

    /** Whole words only on the outer side, so that a line of the results doesn't start in the middle of one. */
    private fun before(text: String, start: Int): String {
        val from = (start - AROUND).coerceAtLeast(0)
        if (from == 0) return text.substring(0, start)
        val space = text.indexOf(' ', from)
        return "…" + if (space in from until start - 1) text.substring(space + 1, start) else text.substring(from, start)
    }

    private fun after(text: String, end: Int): String {
        val to = (end + AROUND).coerceAtMost(text.length)
        if (to == text.length) return text.substring(end)
        val space = text.lastIndexOf(' ', to)
        return (if (space > end) text.substring(end, space) else text.substring(end, to)) + "…"
    }
}
