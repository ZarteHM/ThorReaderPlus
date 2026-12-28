package dev.thorreader.app.notebook

import dev.thorreader.app.data.BookMark
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** A book as it is exported. [pages]: its pages are fixed (comics, PDF), so their numbers mean something. [marks]: in its order. */
class ExportedBook(val title: String, val author: String?, val fileName: String, val pages: Boolean, val marks: List<BookMark>)

/** The words of the app in the file. */
class NotesWords(val highlights: String, val bookmarks: String, val page: (Int) -> String)

/**
 * The notes of a book as a Markdown file for Obsidian: its text, its name, and which files may be written again. A file is
 * ours only with [SOURCE], the same book_file and [END]; what the reader wrote under [END] is kept. Pure, unit-tested
 * (NotesMarkdownTest).
 */
object NotesMarkdown {
    const val SOURCE = "Thor Reader+"
    const val END = "%% Thor Reader+: everything below this line is kept when you export again. %%"

    /** Enough of a file to know if it is one of ours ([isExport]): title, author and source. */
    const val HEAD = 16 * 1024

    // ---- the text --------------------------------------------------------------------------------

    /** [kept]: what followed [END] in the file this replaces. */
    fun write(b: ExportedBook, words: NotesWords, today: LocalDate, zone: ZoneId, kept: String = "\n"): String = buildString {
        val title = oneLine(b.title)
        append("---\n")
        append("title: ").append(quoted(title)).append('\n')
        b.author?.let(::oneLine)?.takeIf { it.isNotEmpty() }?.let { append("author: ").append(quoted(it)).append('\n') }
        append("source: ").append(SOURCE).append('\n')
        append("book_file: ").append(quoted(b.fileName)).append('\n')
        append("exported: ").append(today).append('\n')
        append("tags: [thor-reader]\n---\n\n# ").append(escape(title)).append("\n\n")

        fun place(m: BookMark) = listOfNotNull(
            if (b.pages) words.page(m.chapter + 1) else null,
            Instant.ofEpochMilli(m.createdAt).atZone(zone).toLocalDate().toString(),
        ).joinToString(" · ")
        fun note(m: BookMark) = m.note?.takeIf { it.isNotBlank() }?.let { shield(it.trim()) }

        val (bookmarks, highlights) = b.marks.partition { it.ribbon }
        if (highlights.isNotEmpty()) append("## ").append(escape(words.highlights)).append("\n\n")
        for (m in highlights) {
            m.quote?.takeIf { it.isNotBlank() }?.let { q ->
                q.trim().split(LINES).forEach { append("> ").append(escape(it.trim())).append('\n') }
                append('\n')
            }
            note(m)?.let { append(it).append("\n\n") }
            append('*').append(place(m)).append("*\n\n")
        }
        if (bookmarks.isNotEmpty()) {
            append("## ").append(escape(words.bookmarks)).append("\n\n")
            for (m in bookmarks) {
                append("- ")
                m.quote?.let(::oneLine)?.takeIf { it.isNotEmpty() }?.let { append(escape(it)).append(" · ") }
                append(place(m)).append('\n')
                note(m)?.split(LINES)?.forEach { append("  ").append(it).append('\n') }
            }
            append('\n')
        }
        append(END).append(kept)
    }

    private val LINES = Regex("\\R")
    private val SPACES = Regex("\\s+")
    private fun oneLine(s: String) = s.replace(SPACES, " ").trim()

    /** One line of someone else's text, so that Obsidian shows it as it is. */
    fun escape(line: String): String {
        val out = StringBuilder(line.length + 16)
        for (c in line) {
            if (c in MARKUP) out.append('\\')
            out.append(c)
        }
        // At the start of a line only: a list, or a line across the page.
        val first = out.indexOfFirst { !it.isWhitespace() }
        if (first >= 0) {
            if (out[first] == '-' || out[first] == '+') out.insert(first, '\\')
            else {
                val dot = (first until out.length).firstOrNull { out[it] !in '0'..'9' } ?: out.length
                if (dot > first && dot < out.length && (out[dot] == '.' || out[dot] == ')')) out.insert(dot, '\\')
            }
        }
        return shield(out.toString())
    }

    private const val MARKUP = "\\`*_[]<>#|~=$^&"

    /** "%%" hides what follows it in Obsidian, and could pass for [END]. */
    private fun shield(s: String) = s.replace(Regex("(?<=%)%"), "\\\\%")

    /** A text of the properties. */
    private fun quoted(s: String) = buildString {
        append('"')
        s.forEachIndexed { i, c ->
            val alone = c.isHighSurrogate() && s.getOrNull(i + 1)?.isLowSurrogate() != true || c.isLowSurrogate() && s.getOrNull(i - 1)?.isHighSurrogate() != true
            when {
                c == '"' || c == '\\' -> append('\\').append(c)
                c.isISOControl() || c == '\u2028' || c == '\u2029' || c == '\uFEFF' || alone -> append(String.format(Locale.ROOT, "\\u%04X", c.code))
                else -> append(c)
            }
        }
        append('"')
    }

    // ---- reading one back ------------------------------------------------------------------------

    /** The properties at the top of a file. [end]: where the text after them starts; -1: they don't end. */
    private class Properties(val source: String?, val bookFile: String?, val end: Int)

    private fun properties(text: String): Properties? {
        var at = if (text.startsWith('\uFEFF')) 1 else 0
        fun line(): String? {
            if (at >= text.length) return null
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            return text.substring(at, end).trimEnd().also { at = end + 1 }
        }
        if (line() != "---") return null
        var source: String? = null
        var file: String? = null
        while (true) {
            val l = line() ?: return Properties(source, file, -1)
            if (l == "---") return Properties(source, file, at.coerceAtMost(text.length))
            if (l.startsWith("source:")) source = value(l.substringAfter(':'))
            if (l.startsWith("book_file:")) file = value(l.substringAfter(':'))
        }
    }

    /** As we write it, or as Obsidian does once the properties were edited there: "in quotes", 'in these', or bare. */
    private fun value(raw: String): String {
        val s = raw.trim()
        if (s.length >= 2 && s.first() == '\'' && s.last() == '\'') return s.substring(1, s.length - 1).replace("''", "'")
        if (s.length < 2 || s.first() != '"' || s.last() != '"') return s
        val out = StringBuilder(s.length)
        var i = 1
        while (i < s.length - 1) {
            val c = s[i++]
            if (c != '\\' || i >= s.length - 1) { out.append(c); continue }
            when (val e = s[i++]) {
                'u' -> {
                    val code = s.substring(i, (i + 4).coerceAtMost(s.length - 1)).toIntOrNull(16)
                    if (code != null) { out.append(code.toChar()); i += 4 }
                }
                'n' -> out.append('\n')
                't' -> out.append('\t')
                else -> out.append(e)
            }
        }
        return out.toString()
    }

    /** The file that starts with [head] was made by an export: it is no book. */
    fun isExport(head: String): Boolean = properties(head)?.source == SOURCE

    /** What the reader wrote after [END] in the file [text], if it is the one of [bookFile]; null: not ours, never to be written over. */
    fun kept(text: String, bookFile: String): String? {
        val p = properties(text) ?: return null
        if (p.end < 0 || p.source != SOURCE || p.bookFile != bookFile) return null
        var at = text.indexOf(END, p.end)
        while (at > 0 && text[at - 1] != '\n') at = text.indexOf(END, at + 1)
        return if (at < 0) null else text.substring(at + END.length)
    }

    // ---- its name --------------------------------------------------------------------------------

    private val FORBIDDEN = Regex("[\\\\/:*?\"<>|#^\\[\\]\\p{Cntrl}]")

    /** "Title - Author", without what a file name or a link of Obsidian can't have; ".md" and a number still fit after it. */
    fun baseName(title: String, author: String?): String {
        fun clean(s: String) = oneLine(oneLine(s).replace(FORBIDDEN, ""))
        val t = clean(title).ifEmpty { "Book" }
        val whole = author?.let(::clean)?.takeIf { it.isNotEmpty() }?.let { "$t - $it" } ?: t
        // (A dot first hides the file.)
        val name = whole.trimStart('.', ' ').ifEmpty { "Book" }
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            val n = Character.charCount(cp)
            bytes += if (cp < 0x80) 1 else if (cp < 0x800) 2 else if (cp < 0x10000) 3 else 4
            if (out.length + n > MAX_NAME || bytes > MAX_BYTES) break
            out.appendCodePoint(cp)
            i += n
        }
        return out.toString().trimEnd('.', ' ')
    }

    private const val MAX_NAME = 110

    /** Storage takes 255 bytes: 85 letters in Japanese. */
    private const val MAX_BYTES = 230

    fun fileName(base: String, n: Int) = if (n == 1) "$base.md" else "$base ($n).md"

    /** Names are compared as a memory card does. */
    fun key(name: String): String = name.lowercase(Locale.ROOT)

    /** Where a book goes: over its own file ([kept]: what stays of it), or in a new one (null). */
    class Spot(val name: String, val kept: String?)

    /**
     * [there]: the names in the folder ([key]); [taken]: those of the books written before this one, never given twice.
     * [read]: the text of one of them, null if it isn't one; what it throws ends the export of this book.
     */
    fun spot(base: String, bookFile: String, there: Set<String>, taken: Set<String>, read: (key: String) -> String?): Spot {
        val start = key("$base (")
        val numbers = there.mapNotNull { k ->
            if (k == key(fileName(base, 1))) 1
            else if (!k.startsWith(start) || !k.endsWith(").md")) null
            else k.substring(start.length, k.length - 4).toIntOrNull()?.takeIf { it > 1 && key(fileName(base, it)) == k }
        }.sorted()
        for (n in numbers) {
            val k = key(fileName(base, n))
            if (k in taken) continue
            val kept = read(k)?.let { kept(it, bookFile) } ?: continue
            return Spot(fileName(base, n), kept)
        }
        val free = generateSequence(1) { it + 1 }.first { n -> key(fileName(base, n)).let { it !in there && it !in taken } }
        return Spot(fileName(base, free), null)
    }
}
