package dev.thorreader.app.engine

import dev.thorreader.app.metadata.ServerInfo
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * What Calibre's content server and Calibre-Web say of a book (pure, unit-tested; read in their code: Calibre 9.20,
 * Calibre-Web 0.6.21 to 0.6.27 and Calibre-Web Automated).
 */
object CalibreServer {
    /** A library of a content server: the address before "/get", "/ajax" and "/opds", and the library's id. */
    data class Place(val base: String, val library: String)

    /** "/get/epub/12?library_id=Books" in its catalog, "/get/epub/12/Books" in its JSON. */
    private val GET = Regex("""^(.*)/get/[^/]+/\d+(?:_\d+_\d+)?(?:/([^/]+))?$""")
    private val LIST = Regex("""^(.*)/opds/(?:navcatalog|category|categorygroup)/[0-9a-fA-F].*$""")
    private val ROOT = Regex("""^(.*)/opds$""")
    private val WEB = Regex("""/opds/(?:download/\d+/[^/]+|cover/\d+)/?$""")
    private val UUID = Regex("""[0-9a-fA-F][0-9a-fA-F-]{7,63}""")

    /** The uuid in an entry's id "urn:uuid:…", or null. */
    fun uuidOf(id: String): String? = id.takeIf { it.startsWith("urn:uuid:") }?.substring(9)?.takeIf(UUID::matches)

    private fun place(url: String, vararg forms: Regex): Place? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        val path = u.rawPath ?: return null
        val m = forms.firstNotNullOfOrNull { it.matchEntire(path) } ?: return null
        val asked = u.rawQuery?.split('&')?.firstOrNull { it.startsWith("library_id=") }?.substringAfter('=')?.let { decode(it) }
        val library = asked ?: m.groupValues.getOrNull(2)?.ifEmpty { null }?.let { decode(it.replace("+", "%2B")) }
        if (library.isNullOrEmpty() || u.rawAuthority == null) return null
        return Place("${u.scheme}://${u.rawAuthority}${m.groupValues[1]}", library)
    }

    private fun decode(s: String): String? = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrNull()

    /** The library [e] is in, by the addresses of its files and cover; null: not a book of a content server. */
    fun placeOf(e: Opds.Entry): Place? = if (uuidOf(e.id) == null) null else e.links.firstNotNullOfOrNull { place(it.href, GET) }

    /** The libraries the feed [root] leads to: its own first, then the others of that server. */
    fun placesIn(root: Opds.Feed): List<Place> {
        val links = root.entries.flatMap { it.links }.map { it.href }
        val own = root.entries.firstNotNullOfOrNull(::placeOf) ?: links.firstNotNullOfOrNull { place(it, LIST) } ?: return emptyList()
        return (listOf(own) + links.mapNotNull { place(it, ROOT) }.filter { it.base == own.base }).distinct()
    }

    /** Is [l] an address of Calibre-Web? */
    fun isWeb(l: Opds.Link): Boolean = WEB.containsMatchIn(l.href.substringBefore('?'))

    /** The details of the books [uuids], in one answer. */
    fun booksUrl(p: Place, uuids: List<String>): String =
        "${p.base}/ajax/books/${URLEncoder.encode(p.library, "UTF-8").replace("+", "%20")}?ids=${uuids.joinToString(",")}&id_is_uuid=true&category_urls=false"

    /**
     * The books in the answer [json] to [booksUrl] ([url]), by uuid. The answer's keys are the numbers of the books: only the uuid in
     * each says which it is. One it doesn't know isn't there; one the user may not see is null.
     */
    fun books(json: String, url: String): Map<String, ServerInfo> {
        val o = JSONObject(json)
        val out = HashMap<String, ServerInfo>()
        for (k in o.keys()) {
            val b = o.optJSONObject(k) ?: continue
            val uuid = (b.opt("uuid") as? String)?.takeIf(UUID::matches) ?: continue
            out[uuid] = info(b, url)
        }
        return out
    }

    private fun info(b: JSONObject, url: String): ServerInfo {
        fun str(k: String) = (b.opt(k) as? String)?.trim()?.ifEmpty { null }
        fun list(k: String) = b.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { (a.opt(it) as? String)?.trim()?.ifEmpty { null } } }.orEmpty()
        fun number(k: String) = (b.opt(k) as? Number)?.toFloat()?.takeIf { it.isFinite() && it >= 0f }
        val series = str("series")
        return ServerInfo.clean(
            title = str("title"),
            authors = list("authors"),
            series = series,
            number = number("series_index").takeIf { series != null },
            tags = list("tags"),
            publisher = str("publisher"),
            // (Undefined: the text "None".)
            year = yearOf(str("pubdate")),
            description = str("comments")?.let(Opds::plain),
            // (0: not rated. The server has already halved it.)
            rating = number("rating"),
            cover = str("cover")?.let { Opds.resolve(url, it) },
        )
    }

    private val DATE = Regex("""^\s*(\d{4})(?:-(\d{2})(?:-(\d{2})(?:[T ](\d{2}):\d{2}\S*)?)?)?""")

    /**
     * The year of [date]. Calibre's "no date" is the year 101. Its dates are sent in UTC: 1 January 1965 typed in Paris is "1964-12-31T23:00",
     * so the last hours of a year belong to the next one.
     */
    fun yearOf(date: String?): Int? {
        val (y, month, day, hour) = (DATE.find(date ?: return null) ?: return null).destructured
        val late = month == "12" && day == "31" && (hour.toIntOrNull() ?: 0) >= 10
        return (y.toInt() + if (late) 1 else 0).takeIf { it in 1000..2999 }
    }

    // ---- the description of an OPDS entry ----------------------------------------------------------

    /** What the description of a book holds beside its text: the lines before it. */
    internal class Content(val series: String?, val number: Float?, val tags: List<String>, val rating: Float?, val about: String?)

    private val SERIES = Regex("""^(.+?)\s*\[(\d{1,6}(?:[.,]\d{1,4})?)?]$""")
    private const val STARS = "★☆⯨½"

    /** The word for tags, in the languages without capitals. */
    private val TAG_WORDS = setOf("标签", "標籤", "タグ", "태그")
    private val BLOCKS = setOf("p", "div", "ul", "ol", "table", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "hr", "pre")

    /**
     * The entry's <content>: "RATING: ★★★", "TAGS: a, b", "SERIES: Name [2]", then the custom columns ("Name: value"), each ended by a
     * line break, then the text of the book. Calibre says the three words in the language of the server, in capitals where
     * it has them; Calibre-Web ([web]) always in English, and puts the text in one last paragraph.
     */
    internal fun read(content: Element, web: Boolean): Content {
        val only = content.kids().filter { it is Element || it.textContent.isNotBlank() }
        val kids = (only.singleOrNull() as? Element)?.takeIf { it.name == "div" }?.kids() ?: content.kids()
        val head = ArrayList<String>()
        val line = StringBuilder()
        val about = StringBuilder()
        val text = if (web) kids.lastOrNull { it is Element || it.textContent.isNotBlank() }?.takeIf { it.name == "p" } else null
        var inText = false
        for (n in kids) when {
            n === text -> say(n, about)
            inText -> say(n, about)
            n.name == "br" -> {
                // (A line without a label: the text has begun.)
                if (web || line.isBlank() || LABEL.containsMatchIn(line)) head += spaced(line) else {
                    inText = true
                    about.append(line).append(' ')
                }
                line.clear()
            }
            !web && line.isBlank() && n.name in BLOCKS -> {
                inText = true
                say(n, about)
            }
            else -> say(n, line)
        }
        if (!web) about.append(' ').append(line)
        var series: MatchResult? = null
        var tags: List<String>? = null
        var rating: Float? = null
        head.filter { it.isNotEmpty() }.forEachIndexed { i, l ->
            val at = l.indexOfFirst { it == ':' || it == '：' }
            val label = l.take(at.coerceAtLeast(0)).trim()
            val value = l.substring(at + 1).trim()
            if (label.isEmpty() || value.isEmpty() || label.any { it.isLowerCase() }) return@forEachIndexed
            when {
                i == 0 && value.all { it in STARS } && (!web || label == "RATING") ->
                    rating = value.sumOf { if (it == '★') 1.0 else if (it == '☆') 0.0 else 0.5 }.toFloat()
                series == null && (!web || label == "SERIES") && SERIES.matches(value) -> series = SERIES.matchEntire(value)
                // (Right after the stars: further on it is a custom column.)
                tags == null && series == null && i == (if (rating == null) 0 else 1) &&
                    (if (web) label == "TAGS" else label in TAG_WORDS || label.any { it.isUpperCase() }) -> tags = value.split(',').map { it.trim() }
            }
        }
        return Content(
            series?.groupValues?.get(1), series?.groupValues?.get(2)?.replace(',', '.')?.toFloatOrNull(),
            tags.orEmpty().filter { it.isNotEmpty() }, rating?.takeIf { it > 0f }, Opds.plain(about.toString()).ifEmpty { null },
        )
    }

    private val SOURCE_BREAKS = Regex("""[\t\r\n]+""")
    private val LABEL = Regex("""^\s*[^:：]{1,80}[:：]""")

    private fun spaced(s: CharSequence) = s.toString().replace(Regex("[\\s\\u00A0\\u202F]+"), " ").trim()

    private val Node.name: String? get() = (this as? Element)?.let { (it.localName ?: it.nodeName).substringAfter(':').lowercase() }

    private fun Node.kids(): List<Node> = childNodes.let { l -> (0 until l.length).map { l.item(it) } }

    /** The text of [n]; its blocks and line breaks are spaces. */
    private fun say(n: Node, out: StringBuilder, depth: Int = 0) {
        if (depth > 200) return
        if (n is Element) {
            val apart = n.name == "br" || n.name in BLOCKS || n.name == "li"
            if (apart) out.append('\n')
            n.kids().forEach { say(it, out, depth + 1) }
            if (apart) out.append('\n')
        } else if (n.nodeType == Node.TEXT_NODE || n.nodeType == Node.CDATA_SECTION_NODE) {
            // (A line break of the source is only a space.)
            out.append(n.nodeValue.replace(SOURCE_BREAKS, " "))
        }
    }
}
