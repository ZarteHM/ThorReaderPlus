package dev.thorreader.app.engine

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.listen.Mark
import dev.thorreader.app.listen.TextMatch
import dev.thorreader.app.ui
import java.net.URLDecoder

/** A link of a chapter as MuPDF gives it: where it leads, and its place, one [Mark] for each line. [nth]: among those of the chapter that lead there. */
class PageLink(val uri: String, val nth: Int, val rects: List<Mark>)

/** Where a link leads on the current pages: the line at the top of its target. */
class LinkPlace(val layoutId: String, val chapter: Int, val line: Mark)

/**
 * Where a link led, until a page is turned: B goes back, and the place read stays [from], the one before the first link.
 * [note]: opened to read a note, so it isn't even kept as the place to open the book at. [visit] false: a place the
 * reader chose in the panel of marks: B goes back too, but the reading goes on from there.
 */
data class Landing(val from: Anchor, val note: Boolean, val visit: Boolean = true) {
    companion object {
        /** A link followed from [here], maybe on the page another one ([before]) led to. */
        fun after(before: Landing?, here: Anchor, note: Boolean) = Landing(before?.takeIf { it.visit }?.from ?: here, note)
    }
}

/** What a link of a book is. */
sealed interface LinkTarget {
    /** Never opened: its address is only shown and copied. */
    data class Web(val address: String) : LinkTarget
    data class Note(val title: UiText, val text: String) : LinkTarget

    /** Any other place in the book. */
    data object Place : LinkTarget
}

/**
 * The elements of a chapter's HTML, as needed for its links. Lenient, as a book's HTML is not always well formed, and in
 * one pass however bad it is. Pure, unit-tested (BookLinksTest).
 */
class HtmlDoc(val html: String) {
    /** The element whose tag starts at [at]; its content is [from] until [to]. */
    class El(val name: String, val id: String?, val href: String?, val type: String?, val role: String?, val parent: El?, val at: Int, val from: Int) {
        var to = from
            internal set

        fun typed(vararg types: String): Boolean = listOfNotNull(type, role).any { t -> t.split(' ', '\n', '\t').any { it in types } }
        fun parents(): Sequence<El> = generateSequence(parent) { it.parent }
        fun holds(other: El): Boolean = other.at >= at && other.to <= to
    }

    private val all = ArrayList<El>()
    private val byId = HashMap<String, El>()

    /** The `<a href>`, in order. */
    val links: List<El>
    private val linkAt = HashMap<Int, El>()

    init {
        val open = ArrayList<El>()
        // How many of each name are open: a closing tag without any isn't searched for.
        val names = HashMap<String, Int>()
        fun close(at: Int) {
            val e = open.removeAt(open.size - 1)
            e.to = at
            names.merge(e.name, -1, Int::plus)
        }
        walk(0, html.length) { tag ->
            if (tag.closing) {
                if ((names[tag.name] ?: 0) > 0) {
                    while (open.last().name != tag.name) close(tag.at)
                    close(tag.at)
                }
                return@walk tag.end
            }
            // A paragraph or an item left open ends where the next one starts.
            open.lastOrNull()?.let { if ((it.name == "p" && tag.name in BLOCKS) || (it.name == "li" && tag.name == "li")) close(tag.at) }
            val a = attributes(tag)
            val e = El(tag.name, a["id"] ?: a["name"]?.takeIf { tag.name == "a" }, a["href"], a["type"], a["role"], open.lastOrNull(), tag.at, tag.end)
            all += e
            e.id?.let { byId.putIfAbsent(it, e) }
            if (!tag.alone) {
                open += e
                names.merge(e.name, 1, Int::plus)
            }
            tag.end
        }
        while (open.isNotEmpty()) close(html.length)
        links = all.filter { it.name == "a" && it.href != null }
        links.forEach { linkAt[it.at] = it }
    }

    fun byId(id: String): El? = byId[id]

    fun has(e: El, name: String): Boolean = all.any { it.name == name && it !== e && e.holds(it) }

    /** The first block that starts after [e], inside [within]. */
    fun blockAfter(e: El, within: El): El? = all.firstOrNull { it.at >= e.to && it.name in BLOCKS && within.holds(it) }

    /** The text of [e], its paragraphs parted by a line; without the links that [skip] says. [max]: the letters after that are cut. */
    fun text(e: El, max: Int = MAX_TEXT, skip: (El) -> Boolean = { false }): String {
        val out = StringBuilder()
        var gap = 0 // before the next letter: 1 a space, 2 a new line, 3 a new paragraph
        fun add(cp: Int) {
            if (Character.isWhitespace(cp) || cp == 0xA0) {
                gap = maxOf(gap, 1)
                return
            }
            if (Character.isISOControl(cp)) return
            if (out.isNotEmpty()) out.append(GAPS[gap])
            gap = 0
            out.appendCodePoint(cp)
        }
        walk(e.from, e.to, { cp -> add(cp); out.length < max }) { tag ->
            if (tag.name == "br") gap = maxOf(gap, 2) else if (tag.name in BLOCKS) gap = 3 else if (tag.name in CELLS) gap = maxOf(gap, 1)
            linkAt[tag.at]?.takeIf(skip)?.let { return@walk maxOf(it.to, tag.end) }
            tag.end
        }
        return if (out.length >= max) out.append('…').toString() else out.toString()
    }

    private class Tag(val at: Int, val end: Int, val name: String, val closing: Boolean, val alone: Boolean)

    /** Goes through [from] until [to]: each tag to [onTag], which says where to go on; each character to [onChar] (false: stop). */
    private inline fun walk(from: Int, to: Int, onChar: (Int) -> Boolean = { true }, onTag: (Tag) -> Int) {
        var i = from
        while (i < to) {
            val c = html[i]
            if (c == '<') {
                if (html.startsWith("<!--", i)) {
                    i = html.indexOf("-->", i + 4).let { if (it < 0) html.length else it + 3 }
                    continue
                }
                if (html.startsWith("<![CDATA[", i)) { i += 9; continue }
                val next = html.getOrNull(i + 1)
                if (next == null || !(next.isLetter() || next == '/' || next == '!' || next == '?')) {
                    // Not a tag: "a < b".
                    if (!onChar('<'.code)) return
                    i++
                    continue
                }
                val end = tagEnd(i)
                if (next == '!' || next == '?') { i = end; continue }
                val closing = next == '/'
                var n = if (closing) i + 2 else i + 1
                val start = n
                while (n < end && !html[n].isWhitespace() && html[n] != '/' && html[n] != '>') n++
                val name = html.substring(start, minOf(n, start + MAX_NAME)).substringAfter(':').lowercase()
                val alone = name in VOID || (end >= 2 && html[end - 1] == '>' && html[end - 2] == '/')
                if (name in HIDDEN && !closing && !alone) {
                    i = html.indexOf("</$name", end, ignoreCase = true).let { if (it < 0) html.length else tagEnd(it) }
                    continue
                }
                i = onTag(Tag(i, end, name, closing, alone))
            } else if (c == '&') {
                val semi = (i + 2..minOf(i + 12, html.length - 1)).firstOrNull { html[it] == ';' }
                val cp = semi?.let { entity(html.substring(i + 1, it)) }
                if (!onChar(cp ?: '&'.code)) return
                i = if (cp != null) semi + 1 else i + 1
            } else {
                val cp = html.codePointAt(i)
                if (!onChar(cp)) return
                i += Character.charCount(cp)
            }
        }
    }

    /** After the ">" of the tag at [from]. One inside quotes doesn't count, unless the quote is never closed. */
    private fun tagEnd(from: Int): Int {
        var quote = '\u0000'
        var first = -1
        for (k in from until minOf(html.length, from + MAX_TAG)) {
            val c = html[k]
            if (c == '>' && first < 0) first = k
            when {
                quote != '\u0000' -> if (c == quote) quote = '\u0000'
                c == '"' || c == '\'' -> quote = c
                c == '>' -> return k + 1
            }
        }
        if (first < 0) first = html.indexOf('>', minOf(html.length, from + MAX_TAG))
        return if (first < 0) html.length else first + 1
    }

    /** The attributes of [tag] that matter, without their prefix ("epub:type" is "type"). */
    private fun attributes(tag: Tag): Map<String, String> {
        var i = tag.at + 1
        while (i < tag.end && !html[i].isWhitespace()) i++
        if (i == tag.end) return emptyMap()
        val out = HashMap<String, String>(4)
        while (i < tag.end) {
            while (i < tag.end && (html[i].isWhitespace() || html[i] == '/' || html[i] == '>')) i++
            val start = i
            while (i < tag.end && !html[i].isWhitespace() && html[i] != '=' && html[i] != '>') i++
            val name = html.substring(start, minOf(i, start + MAX_NAME)).lowercase()
            while (i < tag.end && html[i].isWhitespace()) i++
            if (i >= tag.end || html[i] != '=') {
                if (i == start) i++
                continue
            }
            i++
            while (i < tag.end && html[i].isWhitespace()) i++
            if (i >= tag.end) break
            val q = html[i]
            val from: Int
            if (q == '"' || q == '\'') {
                from = i + 1
                i = html.indexOf(q, from).let { if (it < 0 || it >= tag.end) tag.end - 1 else it }
            } else {
                from = i
                while (i < tag.end && !html[i].isWhitespace() && html[i] != '>') i++
            }
            // (Not the plain "type" of a link, which is that of a file.)
            val key = if (name.endsWith(":type")) "type" else name
            if (key in ATTRIBUTES && name != "type") out.putIfAbsent(key, unescape(html.substring(minOf(from, i), i)))
            i++
        }
        return out
    }

    companion object {
        /** A chapter bigger than this isn't looked into: its links are ordinary ones. */
        const val MAX_HTML = 8_000_000

        /** The longest note shown; the rest is in the book. */
        const val MAX_TEXT = 20_000
        private const val MAX_TAG = 2048
        private const val MAX_NAME = 32
        private val GAPS = arrayOf("", " ", "\n", "\n\n")
        private val ATTRIBUTES = setOf("id", "name", "href", "type", "role")
        private val VOID = setOf("br", "hr", "img", "input", "link", "meta", "col", "area", "base", "embed", "source", "track", "wbr", "param")
        private val HIDDEN = setOf("head", "script", "style", "template")
        private val CELLS = setOf("td", "th")
        internal val BLOCKS = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "tr", "table", "section", "article", "aside", "blockquote", "dd", "dt",
            "dl", "figure", "figcaption", "header", "footer", "nav", "body", "hr", "pre",
        )
        private val PUNCTUATION = mapOf(
            "mdash" to '—', "ndash" to '–', "hellip" to '…', "lsquo" to '‘', "rsquo" to '’', "ldquo" to '“', "rdquo" to '”', "laquo" to '«', "raquo" to '»',
            "bdquo" to '„', "sbquo" to '‚', "middot" to '·', "bull" to '•', "deg" to '°', "sect" to '§', "para" to '¶', "dagger" to '†', "Dagger" to '‡',
            "times" to '×', "copy" to '©', "larr" to '←', "uarr" to '↑', "crarr" to '↵', "shy" to '\u00AD',
        )

        private fun entity(name: String): Int? =
            if (name.none { it.isLetterOrDigit() } || !name.all { it.isLetterOrDigit() || it == '#' }) null
            else PUNCTUATION[name]?.code ?: TextMatch.entity(name)

        private fun unescape(s: String): String {
            if ('&' !in s) return s
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val semi = if (s[i] == '&') (i + 2..minOf(i + 12, s.length - 1)).firstOrNull { s[it] == ';' } else null
                val cp = semi?.let { entity(s.substring(i + 1, it)) }
                if (cp != null) { out.appendCodePoint(cp); i = semi + 1 } else out.append(s[i++])
            }
            return out.toString()
        }
    }
}

/**
 * Tells a note from any other link, and reads its text. The addresses come from the book: nothing here opens anything, and
 * only the book's own chapters are read. Pure, unit-tested (BookLinksTest).
 */
object BookLinks {
    /** The longest web address shown and copied. */
    const val MAX_ADDRESS = 2000

    /** A number or a sign that leads to more text than this isn't a note. */
    const val MAX_PLAIN_NOTE = 1500

    /** How many blocks around a mark are looked at for its text. */
    private const val MAX_CLIMB = 6

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]{0,30}:")
    private const val SIGNS = "*†‡§¶"
    private const val RAISED = "⁰¹²³⁴⁵⁶⁷⁸⁹"
    private val NOTES = arrayOf("footnote", "endnote", "rearnote", "doc-footnote", "doc-endnote")
    private val NOTE_BLOCKS = setOf("aside", "li", "p", "div", "dd")
    private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    /** [href], written in the file [path], as MuPDF gives it: from the root of the book, decoded. */
    fun uriOf(path: String, href: String): String {
        val h = href.trim()
        if (h.contains("://") && SCHEME.containsMatchIn(h)) return h
        val id = if ('#' in h) "#" + decoded(h.substringAfter('#')) else ""
        val file = h.substringBefore('#')
        return (if (file.isEmpty()) path else resolveEpubPath(path.substringBeforeLast('/', ""), file)) + id
    }

    private fun decoded(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    /** The address if [href] leaves the book, made safe to show; else null. */
    fun webAddress(href: String): String? {
        val h = href.trim()
        if (!SCHEME.containsMatchIn(h) && !h.startsWith("//")) return null
        return h.filterNot { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }.take(MAX_ADDRESS)
    }

    /** What the link [uri] is ([nth] of those like it) in the file [path] of the book; [doc] reads one of its files, null: it can't be read. */
    fun targetOf(uri: String, nth: Int, path: String?, doc: (String) -> HtmlDoc?): LinkTarget {
        val from = path?.let(doc)
        val same = from?.links?.filter { uriOf(path, it.href!!) == uri }.orEmpty()
        val link = same.getOrNull(nth) ?: same.lastOrNull()
        // (MuPDF takes "mailto:..." for the name of a file.)
        webAddress(link?.href ?: uri)?.let { return LinkTarget.Web(it) }
        if (from == null || link == null) return webAddress(uri.substringAfterLast('/'))?.let { LinkTarget.Web(it) } ?: LinkTarget.Place
        if ('#' !in uri || link.parents().any { it.name == "nav" }) return LinkTarget.Place
        val file = uri.substringBefore('#')
        val to = doc(file) ?: return LinkTarget.Place
        val target = to.byId(uri.substringAfter('#')) ?: return LinkTarget.Place

        val words = from.text(link, 200)
        val mark = words.filterNot { it.isWhitespace() || it in "[]()" }
        val declared = link.typed("noteref", "doc-noteref") || (sequenceOf(target) + target.parents()).any { it.typed(*NOTES) }
        if (!declared && (target.name in HEADINGS || !looksLikeCall(from, link, words, mark))) return LinkTarget.Place
        val text = noteText(to, target) { isWayBack(to, it, file, from, link, path) }
        if (text.isEmpty() || (!declared && text.length > MAX_PLAIN_NOTE)) return LinkTarget.Place
        return LinkTarget.Note(titleOf(mark), text)
    }

    private fun titleOf(mark: String): UiText {
        val plain = mark.map { c -> RAISED.indexOf(c).let { if (it < 0) c else '0' + it } }.joinToString("")
        return if (plain.length == 1 || (plain.length in 2..4 && plain.any { it.isDigit() || it in SIGNS })) ui(R.string.note_n, plain) else ui(R.string.note)
    }

    /** A number or a sign, raised or in brackets. */
    private fun looksLikeCall(doc: HtmlDoc, link: HtmlDoc.El, words: String, mark: String): Boolean {
        if (mark.length in 1..3 && mark.all { it in SIGNS }) return true
        if (mark.length !in 1..4) return false
        if (mark.all { it in RAISED }) return true
        if (!mark.all { it.isDigit() }) return false
        val before = doc.html.getOrNull(link.at - 1)
        return words.any { it in "[(" } || before == '[' || before == '(' || link.parents().any { it.name == "sup" } || doc.has(link, "sup")
    }

    /** The note that [target] marks: the element the book calls a note, else the block it is or begins. */
    private fun noteText(doc: HtmlDoc, target: HtmlDoc.El, skip: (HtmlDoc.El) -> Boolean): String {
        val note = (sequenceOf(target) + target.parents()).firstOrNull { it.typed(*NOTES) }
        if (note != null) return doc.text(note, skip = skip)
        if (target.name in HtmlDoc.BLOCKS) doc.text(target, skip = skip).let { if (it.isNotEmpty()) return it }
        for (block in target.parents().filter { it.name in NOTE_BLOCKS || it.name == "tr" }.take(MAX_CLIMB)) {
            val text = doc.text(block, skip = skip)
            if (text.isEmpty()) continue
            // An empty anchor between the paragraphs of a long text: the note is the paragraph after it.
            if (text.length > MAX_PLAIN_NOTE && doc.text(target).isEmpty()) doc.blockAfter(target, block)?.let { return doc.text(it, skip = skip) }
            return text
        }
        return ""
    }

    /** Is [a], in the note, only there to go back to the text ([call], in the file [callPath])? */
    private fun isWayBack(note: HtmlDoc, a: HtmlDoc.El, path: String, from: HtmlDoc, call: HtmlDoc.El, callPath: String): Boolean {
        if (a.typed("backlink", "doc-backlink")) return true
        val href = a.href ?: return false
        if (webAddress(href) != null) return false
        val words = note.text(a, 200)
        if (words.none { it.isLetterOrDigit() }) return true
        val uri = uriOf(path, href)
        if (uri.substringBefore('#') != callPath) return false
        if (words.filterNot { it.isWhitespace() || it in "[]().^" }.let { w -> w.length <= 4 && w.all { it.isDigit() } }) return true
        val to = from.byId(uri.substringAfter('#', "")) ?: return false
        return to.holds(call) || call.holds(to) || (to.name !in HtmlDoc.BLOCKS && to.parent === call.parent)
    }

    // ---- on the pages ----

    /** One piece of a link on a tall page, in the order of the text. */
    class Piece(val uri: String, val page: Int, val x0: Float, val y0: Float, val x1: Float, val y1: Float)

    /** MuPDF gives a link in pieces, one or more for each line: put together again. */
    fun join(pieces: List<Piece>): List<PageLink> {
        class Made(val uri: String, val rects: ArrayList<Mark>)
        val out = ArrayList<Made>()
        for (p in pieces) {
            if (!(p.x1 - p.x0 > 0.05f && p.y1 - p.y0 > 0.05f)) continue
            val now = Mark(p.page, p.x0, p.y0, p.x1, p.y1, 0)
            val last = out.lastOrNull()?.takeIf { it.uri == p.uri }
            val before = last?.rects?.last()
            if (last == null || before == null || before.page != now.page) {
                out += Made(p.uri, arrayListOf(now))
                continue
            }
            val high = minOf(before.y1 - before.y0, now.y1 - now.y0)
            val together = minOf(before.y1, now.y1) - maxOf(before.y0, now.y0)
            if (together > high / 2) {
                // On the same line: the same link if they touch.
                if (maxOf(now.x0 - before.x1, before.x0 - now.x1) < high / 4) {
                    last.rects[last.rects.size - 1] =
                        Mark(p.page, minOf(before.x0, now.x0), minOf(before.y0, now.y0), maxOf(before.x1, now.x1), maxOf(before.y1, now.y1), 0)
                } else {
                    out += Made(p.uri, arrayListOf(now))
                }
            } else if (now.y0 > before.y0 && now.y0 - before.y1 < high && (now.x0 <= before.x0 || now.x1 >= before.x1)) {
                last.rects += now // it goes on on the next line
            } else {
                out += Made(p.uri, arrayListOf(now))
            }
        }
        val count = HashMap<String, Int>()
        return out.map { m -> PageLink(m.uri, count.merge(m.uri, 1, Int::plus)!! - 1, m.rects) }
    }
}
