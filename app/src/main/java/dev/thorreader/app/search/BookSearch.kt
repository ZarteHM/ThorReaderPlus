package dev.thorreader.app.search

import dev.thorreader.app.listen.TextMatch
import java.text.Normalizer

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
)

/** The text of a chapter as it is read, without its HTML. */
class ChapterText(val text: String)

/**
 * Searching in a book: straight in the text of its chapters, nothing has to be laid out. Capitals,
 * accents and the shape of quotes don't count ("eleve" finds "Élève"). Pure, unit-tested.
 */
object BookSearch {
    const val AROUND = 60

    private val HIDDEN = Regex("""(?is)<(head|script|style|template)\b.*?</\1\s*>|<!--.*?-->|<\?.*?\?>""")
    private val BLOCK = Regex("""(?i)</?(p|div|h[1-6]|li|br|tr|td|th|section|article|blockquote|hr|dd|dt)\b[^>]*>""")
    private val TAG = Regex("<[^>]*>")
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|[a-zA-Z]+);")
    private val SPACES = Regex("""[\s\u00A0]+""")

    fun text(html: String): ChapterText {
        val plain = html.replace(HIDDEN, " ").replace(BLOCK, " ").replace(TAG, "")
        val read = ENTITY.replace(plain) { m -> TextMatch.entity(m.groupValues[1])?.let { String(Character.toChars(it)) } ?: " " }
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

    /** [s] in the form that is compared; [from] tells which character of [s] each of its own comes from. */
    private class Folded(s: String) {
        private var out = CharArray(s.length + 16)
        var from = IntArray(s.length + 16)
            private set
        var length = 0
            private set

        init {
            for (i in s.indices) fold(s[i], i)
        }

        fun string() = String(out, 0, length)

        private fun add(c: Char, i: Int) {
            if (length == out.size) {
                out = out.copyOf(length * 2)
                from = from.copyOf(length * 2)
            }
            out[length] = c
            from[length++] = i
        }

        private fun fold(c: Char, i: Int) {
            when {
                c < '\u0080' -> add(if (c in 'A'..'Z') c + 32 else c, i)
                c == '’' || c == '‘' || c == 'ʼ' -> add('\'', i)
                c == '“' || c == '”' || c == '«' || c == '»' -> add('"', i)
                c == '–' || c == '—' || c == '‑' || c == '−' -> add('-', i)
                c == '\u00AD' || c == '\u200B' || c == '\uFEFF' -> Unit
                c == '\u0153' || c == '\u0152' -> { add('o', i); add('e', i) }
                c == 'æ' || c == 'Æ' -> { add('a', i); add('e', i) }
                c == 'ß' -> { add('s', i); add('s', i) }
                // Latin, Greek and Cyrillic letters lose their accents. (Not kana: か and が are two letters.)
                c < '\u2000' && c.isLetter() -> for (d in Normalizer.normalize(c.toString(), Normalizer.Form.NFD)) {
                    if (Character.getType(d) != Character.NON_SPACING_MARK.toInt()) add(d.lowercaseChar(), i)
                }
                c in '\u0300'..'\u036F' -> Unit
                else -> add(c.lowercaseChar(), i)
            }
        }
    }
}
