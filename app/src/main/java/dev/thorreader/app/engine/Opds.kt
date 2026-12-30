package dev.thorreader.app.engine

import dev.thorreader.app.importer.BookFormat
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * OPDS 1.x catalogs (Atom feeds): Calibre's content server, Calibre-Web, Kavita, Komga, Project
 * Gutenberg, Standard Ebooks… Pure parsing (javax.xml, also on the JVM), so it is unit-tested.
 * A feed is either navigation (rows leading to other feeds) or acquisition (books with download
 * links), often mixed; pages continue via rel="next"; search via OpenSearch.
 */
object Opds {
    /** [pseCount]: the page count of an OPDS-PSE page-streaming link (Suwayomi, Komga, Kavita). */
    data class Link(val href: String, val rel: String?, val type: String?, val title: String?, val pseCount: Int? = null)

    const val PSE_STREAM = "http://vaemendis.net/opds-pse/stream"
    private val SUWAYOMI_DETAILS = Regex("""^(.*?)/api/opds/v1\.2/series/(\d+)/chapter/(\d+)/metadata""")
    private const val PSE_NS = "http://vaemendis.net/opds-pse/ns"

    data class Entry(
        val id: String,
        val title: String,
        val authors: List<String>,
        val summary: String?,
        val links: List<Link>,
        /** The series and number of a book, when the catalog says them (Calibre). */
        val series: String? = null,
        val seriesNumber: Float? = null,
        /** The rest it says of a book. Null: a folder, a chapter of Suwayomi, or a list saved before 6.1. */
        val details: Details? = null,
    ) {
        /** Where this row leads, if it is a folder (another feed). */
        val navigation: Link?
            get() = links.firstOrNull { l -> isFeed(l.type) && (l.rel == null || l.rel == "subsection" || l.rel.startsWith("http://opds-spec.org/sort")) }
                ?: links.firstOrNull { l ->
                    isFeed(l.type) && l.rel !in setOf("self", "search", "up", "start") &&
                        l.rel?.startsWith("http://opds-spec.org/acquisition") != true
                }

        /** Downloadable files (no buying / borrowing, no DRM). */
        val downloads: List<Link>
            get() = links.filter { l ->
                val rel = l.rel ?: return@filter false
                rel.startsWith("http://opds-spec.org/acquisition") &&
                    !rel.endsWith("/buy") && !rel.endsWith("/borrow") && !rel.endsWith("/subscribe") && !rel.endsWith("/sample") &&
                    !isDrm(l.type) && formatRank(l) < 9 // a book file the reader opens (not audio, not a web page)
            }

        val thumbnail: String?
            get() = (links.firstOrNull { it.rel == "http://opds-spec.org/image/thumbnail" || it.rel == "http://opds-spec.org/thumbnail" }
                ?: links.firstOrNull { it.rel == "http://opds-spec.org/image" || it.rel == "http://opds-spec.org/cover" })?.href
                ?: suwayomiCover

        /** Its cover in full, else its thumbnail. */
        val cover: String?
            get() = links.firstOrNull { it.rel == "http://opds-spec.org/image" || it.rel == "http://opds-spec.org/cover" }?.href ?: thumbnail

        /**
         * Suwayomi's chapter list has no pictures: a volume / chapter's cover is its first page,
         * "…/api/v1/manga/{series}/chapter/{n}/page/0", from its details link.
         */
        private val suwayomiCover: String?
            get() {
                if (!isSuwayomiChapter) return null
                val h = navigation?.href ?: return null
                val m = SUWAYOMI_DETAILS.find(h) ?: return null
                return "${m.groupValues[1]}/api/v1/manga/${m.groupValues[2]}/chapter/${m.groupValues[3]}/page/0"
            }

        /** The file to download: the format the reader handles best (EPUB first). */
        val best: Link? get() = downloads.minByOrNull { formatRank(it) }

        /**
         * Its pages one by one (OPDS-PSE), when there is no file: saved as a CBZ, page after page.
         * Suwayomi offers this for chapters it hasn't downloaded itself.
         */
        val stream: Link? get() = links.firstOrNull { it.rel == PSE_STREAM && (it.pseCount ?: 0) > 0 }

        val isBook: Boolean get() = downloads.isNotEmpty() || stream != null

        /** The same id for a chapter in Suwayomi's list and in its details page (":metadata"). */
        val baseId: String get() = id.removeSuffix(":metadata")

        /** A Suwayomi chapter (its title then names the chapter only, not the series). */
        val isSuwayomiChapter: Boolean get() = id.startsWith("urn:suwayomi:chapter:")
    }

    /** Who sent an entry, by the addresses in it. */
    enum class Server { CALIBRE, CALIBRE_WEB, OTHER }

    /**
     * What a catalog says of a book beside its title, authors and series. [own]: the title, authors and summary are the book's own
     * (elsewhere they can be "Chapter 5" and "CBZ - 45 MB"). [rating] is out of 5.
     */
    data class Details(
        val server: Server = Server.OTHER,
        val own: Boolean = false,
        val tags: List<String> = emptyList(),
        val publisher: String? = null,
        val year: Int? = null,
        val rating: Float? = null,
        val language: String? = null,
    ) {
        fun toJson(): org.json.JSONObject = org.json.JSONObject().put("server", server.name).put("own", own).put("tags", org.json.JSONArray(tags))
            .putOpt("publisher", publisher).putOpt("year", year).putOpt("rating", rating?.toDouble()).putOpt("language", language)

        companion object {
            fun fromJson(o: org.json.JSONObject): Details = Details(
                Server.entries.firstOrNull { it.name == o.optString("server") } ?: Server.OTHER, o.optBoolean("own"), names(o.opt("tags")),
                o.opt("publisher") as? String, (o.opt("year") as? Number)?.toInt(), (o.opt("rating") as? Number)?.toFloat(), o.opt("language") as? String,
            )
        }
    }

    data class Feed(
        val title: String,
        val entries: List<Entry>,
        val next: String?,
        /** OpenSearch description document (fetch it for the template), if any. */
        val searchDescription: String?,
        /** Ready search template ("…{searchTerms}…"), if the feed gives one directly. */
        val searchTemplate: String?,
    )

    // ---- parsing ---------------------------------------------------------------------------------

    /** The names shown for what a catalog leaves unnamed. */
    class Fallback(val untitled: String = "Untitled", val more: String = "More", val catalog: String = "Catalog")

    /** An OPDS 1 (Atom XML) or OPDS 2 (JSON) feed. */
    fun parse(body: ByteArray, base: String, names: Fallback = Fallback()): Feed {
        val first = body.firstOrNull { !it.toInt().toChar().isWhitespace() && it.toInt() != 0xEF && it.toInt() != 0xBB && it.toInt() != 0xBF }
        return if (first?.toInt()?.toChar() == '{') parseJson(String(body, Charsets.UTF_8), base, names) else parseAtom(body, base, names)
    }

    private fun parseAtom(xml: ByteArray, base: String, names: Fallback): Feed {
        val root = document(xml).documentElement
        if (root.localName() != "feed") throw IllegalArgumentException("Not an OPDS catalog (no Atom feed)")
        var next: String? = null
        var searchDesc: String? = null
        var searchTemplate: String? = null
        for (l in children(root, "link").map { link(it, base) }) {
            when {
                l.rel == "next" -> next = l.href
                l.rel == "search" && l.type?.contains("opensearchdescription") == true -> searchDesc = l.href
                l.rel == "search" && "{searchTerms}" in l.href -> searchTemplate = l.href
            }
        }
        val entries = children(root, "entry").map { e ->
            val title = text(e, "title")?.trim()?.ifEmpty { null }
            val content = children(e, "content").firstOrNull()
            val entry = Entry(
                id = text(e, "id")?.trim() ?: "",
                title = title ?: names.untitled,
                authors = children(e, "author").mapNotNull { a -> text(a, "name")?.trim()?.ifEmpty { null } },
                summary = (text(e, "summary") ?: text(e, "content"))?.let(::plain)?.ifEmpty { null },
                links = children(e, "link").map { link(it, base) },
            )
            withDetails(entry, e, content, titled = title != null)
        }
        return Feed(text(root, "title")?.trim() ?: names.catalog, withIds(entries), next, searchDesc, searchTemplate)
    }

    /** [entry] with the series and the other details in its element [e]. */
    private fun withDetails(entry: Entry, e: Element, content: Element?, titled: Boolean): Entry {
        val server = when {
            CalibreServer.placeOf(entry) != null -> Server.CALIBRE
            CalibreServer.uuidOf(entry.id) != null && entry.links.any(CalibreServer::isWeb) -> Server.CALIBRE_WEB
            else -> Server.OTHER
        }
        if (server == Server.OTHER) {
            val series = calibreSeries(content)
            val told = entry.copy(series = series?.first, seriesNumber = series?.second)
            return if (!entry.isBook || entry.id.startsWith("urn:suwayomi:")) told else told.copy(details = details(e, server, false, null))
        }
        val said = content?.let { CalibreServer.read(it, web = server == Server.CALIBRE_WEB) }
        return entry.copy(
            summary = if (said != null) said.about else entry.summary,
            series = said?.series,
            seriesNumber = said?.number,
            details = details(e, server, titled, said),
        )
    }

    private fun details(e: Element, server: Server, own: Boolean, said: CalibreServer.Content?): Details {
        // (Calibre-Web Automated sends its custom columns as categories too.)
        val tags = children(e, "category").filter { !it.getAttribute("scheme").startsWith("custom_column:") }
            .mapNotNull { c -> c.getAttribute("label").ifBlank { c.getAttribute("term") }.trim().ifEmpty { null } }.distinct()
        return Details(
            server = server,
            own = own,
            tags = tags.ifEmpty { said?.tags.orEmpty() },
            publisher = children(e, "publisher").firstOrNull()?.let { text(it, "name") ?: it.textContent }?.trim()?.ifEmpty { null },
            // (In Calibre's own catalog "published" is the day the book was added; elsewhere, often the day it was put online.)
            year = CalibreServer.yearOf(text(e, "date") ?: text(e, "issued") ?: if (server == Server.CALIBRE_WEB) text(e, "published") else null),
            rating = said?.rating,
            language = text(e, "language")?.trim()?.ifEmpty { null },
        )
    }

    /** The names in [v], as OPDS 2 writes them: a text, {"name": …} (a text, or one per language), or a list of those. */
    private fun names(v: Any?): List<String> = when (v) {
        is String -> listOfNotNull(v.trim().ifEmpty { null })
        is org.json.JSONObject -> when (val n = v.opt("name")) {
            is org.json.JSONObject -> n.keys().asSequence().firstNotNullOfOrNull { n.opt(it) as? String }?.let(::names).orEmpty()
            is String -> names(n)
            else -> emptyList()
        }
        is org.json.JSONArray -> (0 until v.length()).flatMap { names(v.opt(it)) }
        else -> emptyList()
    }

    // ---- OPDS 2 (JSON: Internet Archive, Komga, Thorium…) ------------------------------------------

    private fun parseJson(text: String, base: String, names: Fallback): Feed {
        val root = org.json.JSONObject(text)
        fun links(arr: org.json.JSONArray?): List<Link> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            val href = o.optString("href").ifEmpty { return@mapNotNull null }
            Link(resolve(base, href), o.optString("rel").ifEmpty { null }, o.optString("type").ifEmpty { null }, o.optString("title").ifEmpty { null })
        }
        fun navRow(o: org.json.JSONObject, i: Int): Entry? {
            val l = links(org.json.JSONArray().put(o)).firstOrNull() ?: return null
            // Mark it as a feed so it reads as a folder.
            return Entry("nav$i:${l.href}", l.title ?: names.untitled, emptyList(), null, listOf(l.copy(rel = "subsection", type = l.type ?: "application/opds+json")))
        }
        fun publication(o: org.json.JSONObject, i: Int): Entry? {
            val meta = o.optJSONObject("metadata") ?: return null
            val authors = when (val a = meta.opt("author")) {
                is String -> listOf(a)
                is org.json.JSONObject -> listOfNotNull(a.optString("name").ifEmpty { null })
                is org.json.JSONArray -> (0 until a.length()).mapNotNull { k ->
                    when (val x = a.opt(k)) {
                        is String -> x
                        is org.json.JSONObject -> x.optString("name").ifEmpty { null }
                        else -> null
                    }
                }
                else -> emptyList()
            }
            val images = links(o.optJSONArray("images")).mapIndexed { k, l -> l.copy(rel = if (k == 0) "http://opds-spec.org/image" else "http://opds-spec.org/image/thumbnail") }
            val series = meta.optJSONObject("belongsTo")?.opt("series")
            val first = (series as? org.json.JSONArray)?.opt(0) ?: series
            val name = names(first).firstOrNull()
            return Entry(
                meta.optString("identifier").trim(), // none: see withIds
                meta.optString("title").ifEmpty { names.untitled },
                authors,
                meta.optString("description").ifEmpty { null }?.let(::plain),
                links(o.optJSONArray("links")) + images.reversed(), // thumbnail (smaller) first
                series = name,
                seriesNumber = (first as? org.json.JSONObject)?.opt("position")?.toString()?.toFloatOrNull()?.takeIf { name != null && it.isFinite() && it >= 0f },
                details = Details(
                    own = meta.optString("title").isNotBlank(),
                    tags = names(meta.opt("subject")).distinct(),
                    publisher = names(meta.opt("publisher")).firstOrNull(),
                    year = CalibreServer.yearOf(meta.opt("published") as? String),
                    language = names(meta.opt("language")).firstOrNull(),
                ),
            )
        }
        val entries = ArrayList<Entry>()
        root.optJSONArray("navigation")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { navRow(it, i) }?.let(entries::add) }
        root.optJSONArray("publications")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { publication(it, i) }?.let(entries::add) }
        // Groups (a shelf with a few books and "more"): one folder row each, to its own feed.
        root.optJSONArray("groups")?.let { a ->
            for (i in 0 until a.length()) {
                val g = a.optJSONObject(i) ?: continue
                val title = g.optJSONObject("metadata")?.optString("title")?.ifEmpty { null } ?: names.more
                val self = links(g.optJSONArray("links")).firstOrNull { it.rel == "self" }
                if (self != null) {
                    entries += Entry("group$i:${self.href}", title, emptyList(), null, listOf(self.copy(rel = "subsection", type = self.type ?: "application/opds+json")))
                } else {
                    g.optJSONArray("navigation")?.let { n -> for (k in 0 until n.length()) n.optJSONObject(k)?.let { navRow(it, 1000 * i + k) }?.let(entries::add) }
                    g.optJSONArray("publications")?.let { p -> for (k in 0 until p.length()) p.optJSONObject(k)?.let { publication(it, 1000 * i + k) }?.let(entries::add) }
                }
            }
        }
        val top = links(root.optJSONArray("links"))
        return Feed(
            root.optJSONObject("metadata")?.optString("title")?.ifEmpty { null } ?: names.catalog,
            withIds(entries),
            top.firstOrNull { it.rel == "next" }?.href,
            null,
            top.firstOrNull { it.rel == "search" }?.href,
        )
    }

    // ---- ids and keys ------------------------------------------------------------------------------

    /**
     * Entries without an id of their own (an empty Atom <id>, an OPDS 2 publication with no
     * identifier) get their file's address, else their folder's, else their place on the page.
     * The address stays the same across pages, so "In library" finds the book again.
     */
    fun withIds(entries: List<Entry>): List<Entry> = entries.mapIndexed { i, e ->
        if (e.id.isNotBlank()) e else e.copy(id = e.best?.href ?: e.navigation?.href ?: "entry$i:${e.title}")
    }

    /** A row's key in the list: one per distinct row (see [appendUnique]). */
    fun key(e: Entry): String = e.id + "\u0000" + e.title + "\u0000" + (e.navigation?.href ?: "")

    /**
     * [more] (the next page, or the first) added to [shown] without rows already there: servers
     * repeat entries across pages, and a list's keys must be unique.
     */
    fun appendUnique(shown: List<Entry>, more: List<Entry>): List<Entry> {
        val seen = shown.mapTo(HashSet(), ::key)
        return shown + more.filter { seen.add(key(it)) }
    }

    /**
     * A catalog address with a sign-in in it ("https://name:password@server/opds"): the address
     * without it, and the (decoded) name and password. Unchanged with nulls if there is none.
     */
    fun splitSignIn(url: String): Triple<String, String?, String?> {
        val uri = runCatching { URI(url) }.getOrNull() ?: return Triple(url, null, null)
        val raw = uri.rawUserInfo ?: return Triple(url, null, null)
        val info = uri.userInfo ?: raw
        val stripped = url.replaceFirst("$raw@", "")
        val name = info.substringBefore(':').ifEmpty { null }
        val password = if (':' in info) info.substringAfter(':').ifEmpty { null } else null
        return Triple(stripped, name, password)
    }

    /** The Atom search template from an OpenSearch description, or null. */
    fun searchTemplate(xml: ByteArray, base: String): String? {
        val root = document(xml).documentElement
        val urls = children(root, "Url")
        val u = urls.firstOrNull { it.getAttribute("type").contains("atom") } ?: urls.firstOrNull() ?: return null
        val t = u.getAttribute("template").ifEmpty { return null }
        return resolve(base, t)
    }

    /**
     * The search URL for [terms]: OpenSearch's {searchTerms}, or OPDS 2's URI template {?query} /
     * {&query} / {query}; other (optional) parameters are dropped.
     */
    fun searchUrl(template: String, terms: String): String {
        val q = URLEncoder.encode(terms.trim(), "UTF-8").replace("+", "%20")
        return template.replace("{searchTerms}", q)
            .replace("{?query}", "?query=$q").replace("{&query}", "&query=$q").replace("{query}", q)
            .replace(TEMPLATE_PARAM, "")
    }

    /**
     * Page [index] (0-based, as OPDS-PSE counts) of a page-streaming link; other parameters
     * dropped. Saving a chapter isn't reading it: Suwayomi's reading progress is left alone.
     */
    fun pageUrl(template: String, index: Int): String =
        template.replace("{pageNumber}", index.toString()).replace(TEMPLATE_PARAM, "")
            .replace("updateProgress=true", "updateProgress=false")

    /**
     * Suwayomi starts its titles with the reading state: "[○↧] Chapter 12" (older versions) or
     * "⭕  Volume 6" (emoji) → "Chapter 12", "Volume 6".
     */
    fun cleanTitle(title: String): String {
        val t = title.replace(Regex("""^\[[●◐○↧↮\s]*\]\s*"""), "")
        // Leading symbols (emoji, glyphs) that aren't letters, digits or brackets.
        val i = t.indexOfFirst { it.isLetterOrDigit() || it in "[(\"'#" }
        return (if (i > 0) t.substring(i) else t).trim().ifEmpty { title }
    }

    /**
     * A leftover "{param}" of a URI template. Both braces escaped: Android's regex engine (ICU)
     * rejects a bare "}" that Java's accepts, and crashed the app.
     */
    private val TEMPLATE_PARAM = Regex("""\{[^}]*\}""")

    /** Suwayomi's chapter summary "Series: Name | Volume 6| Progress: …" → "Name". */
    fun seriesFromSummary(summary: String?): String? =
        summary?.let { Regex("""^Series:\s*(.+?)\s*\|""").find(it)?.groupValues?.get(1)?.trim()?.ifEmpty { null } }

    // ---- formats ---------------------------------------------------------------------------------

    private fun isFeed(type: String?) = type != null && ("atom+xml" in type || "opds+json" in type)

    private fun isDrm(type: String?) = type != null && ("adobe.adept" in type || "acsm" in type || "readium.lcp" in type)

    /** Lower = better. EPUB, then PDF, comics, Kindle formats, others. */
    fun formatRank(l: Link): Int {
        val t = (l.type ?: "").lowercase()
        val ext = extensionFor(l)
        return when {
            "epub" in t || ext == "epub" -> if ("kepub" in l.href.lowercase()) 1 else 0
            "pdf" in t || ext == "pdf" -> 2
            "cbz" in t || "comicbook+zip" in t || ext == "cbz" -> 3
            "cbr" in t || "comicbook-rar" in t || ext == "cbr" -> 4
            "fictionbook" in t || ext == "fb2" -> 5
            "mobipocket" in t || "amazon" in t || ext in setOf("mobi", "azw3", "azw") -> 6
            ext in setOf("cb7", "cbt", "txt", "rtf", "docx", "odt", "md", "html", "htm") -> 7
            else -> 9
        }
    }

    /** The file extension for a download (from its type, else its address), or null. */
    fun extensionFor(l: Link): String? {
        val t = (l.type ?: "").lowercase().substringBefore(';').trim()
        TYPE_EXT[t]?.let { return it }
        val path = runCatching { URI(l.href).path }.getOrNull() ?: l.href.substringBefore('?')
        return path.substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
    }

    /** Is the file of [l] a comic, whose name says its series to the import? (An EPUB says it itself.) */
    fun isComic(l: Link): Boolean = l.rel == PSE_STREAM || extensionFor(l)?.let { BookFormat.fromFileName("x.$it") }?.comic == true

    /** The first bytes of a file [canBe] needs. */
    const val HEAD = 1024

    /**
     * Can a file that starts with [head] be a book of the kind [ext]? No: a web page, or anything else sent in
     * its place. A comic archive may be of another kind than its name says (the import sees to it).
     */
    fun canBe(ext: String, head: ByteArray): Boolean {
        val archive = BookFormat.comicArchive(head)
        val text = String(head, Charsets.ISO_8859_1)
        return when (ext.lowercase()) {
            "epub", "docx", "odt" -> archive == BookFormat.CBZ // a ZIP
            "cbz", "cbr", "cb7" -> archive != null
            "pdf" -> "%PDF" in text
            "html", "htm", "md", "txt", "fb2" -> true
            else -> !isPage(text)
        }
    }

    /** The start of a web page (after a byte order mark, if any). */
    private fun isPage(text: String) = text.removePrefix("\u00EF\u00BB\u00BF").trimStart().lowercase().let { it.startsWith("<!doctype html") || it.startsWith("<html") }

    private val TYPE_EXT = mapOf(
        "application/epub+zip" to "epub",
        "application/pdf" to "pdf",
        "application/x-cbz" to "cbz",
        "application/vnd.comicbook+zip" to "cbz",
        "application/x-cbr" to "cbr",
        "application/vnd.comicbook-rar" to "cbr",
        "application/x-cb7" to "cb7",
        "application/x-mobipocket-ebook" to "mobi",
        "application/vnd.amazon.ebook" to "azw3",
        "application/x-mobi8-ebook" to "azw3",
        "application/fb2+zip" to "fb2",
        "application/x-fictionbook+xml" to "fb2",
        "text/plain" to "txt",
        "application/rtf" to "rtf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    )

    /**
     * A safe file name for a downloaded book: "Title - Author.epub". A chapter with its [series]
     * known (Suwayomi) is "Series - Chapter 12.cbz", so the import finds the series and number.
     */
    fun fileName(entry: Entry, l: Link, series: String? = null): String = downloadName(entry, l, series).fileName

    class DownloadName(val fileName: String, val comic: Entry?)

    fun downloadName(entry: Entry, l: Link, series: String? = null): DownloadName {
        val ext = if (l.rel == PSE_STREAM) "cbz" else extensionFor(l) ?: "epub"
        val title = cleanTitle(entry.title)
        val s = (series ?: if (entry.isSuwayomiChapter) seriesFromSummary(entry.summary) else null)?.let(::cleanTitle)?.takeIf { it.isNotBlank() && !title.startsWith(it, ignoreCase = true) }
        val author = if (s == null && !entry.isSuwayomiChapter) entry.authors.firstOrNull() else null
        val parts = listOfNotNull(s, title, author)
        val base = parts.joinToString(" - ")
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ").replace(Regex("\\s+"), " ").trim().take(120).ifEmpty { "book" }
        // Only we know when the last dash separates the author from a comic's title.
        return DownloadName("$base.$ext", entry.takeIf { author != null && (ext == "cbz" || ext == "cbr") })
    }

    // ---- XML helpers -----------------------------------------------------------------------------

    private fun document(xml: ByteArray) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        // No DTDs / external entities (XXE); not every parser knows every flag.
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        isExpandEntityReferences = false
    }.newDocumentBuilder().parse(ByteArrayInputStream(stripDoctype(xml)))

    /**
     * The feed without its DOCTYPE (so without entity declarations): Android's DOM parser may
     * ignore the "no DTD" flags above, and a hostile server could otherwise send an entity
     * expansion bomb. Catalogs never need a DTD. (Same as SafeXml for book files.)
     */
    fun stripDoctype(bytes: ByteArray): ByteArray {
        val s = String(bytes, Charsets.ISO_8859_1)
        val start = s.indexOf("<!DOCTYPE", ignoreCase = true)
        if (start < 0) return bytes
        var i = start + 9
        var depth = 0
        while (i < s.length) {
            when (s[i]) {
                '[' -> depth++
                ']' -> if (depth > 0) depth--
                '>' -> if (depth == 0) break
            }
            i++
        }
        return (s.substring(0, start) + s.substring((i + 1).coerceAtMost(s.length))).toByteArray(Charsets.ISO_8859_1)
    }

    private fun Node.localName(): String = (localName ?: nodeName).substringAfter(':')

    private fun children(parent: Element, name: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && n.localName() == name) out += n
        }
        return out
    }

    private fun text(parent: Element, name: String): String? = children(parent, name).firstOrNull()?.textContent

    /**
     * Calibre's content server writes a book's series as a line of its description, "SERIES: Dune [2]"
     * (the word is in the server's language). Its labels are in capitals, so a description can't pass for one.
     */
    private val CALIBRE_SERIES = Regex("""^\s*[\p{Lu} ]{3,20}\s?:\s*(.+?)\s*\[(\d{1,4}(?:[.,]\d{1,2})?)]\s*$""")

    private fun calibreSeries(content: Element?): Pair<String, Float>? {
        content ?: return null
        val text = StringBuilder()
        fun walk(n: org.w3c.dom.Node) {
            if (n is Element) {
                if (n.localName() in setOf("br", "p", "div")) text.append('\n')
                val kids = n.childNodes
                for (i in 0 until kids.length) walk(kids.item(i))
            } else if (n.nodeType == org.w3c.dom.Node.TEXT_NODE || n.nodeType == org.w3c.dom.Node.CDATA_SECTION_NODE) {
                text.append(n.nodeValue)
            }
        }
        walk(content)
        // (A description sent as escaped HTML keeps its tags as text.)
        for (line in text.toString().replace(Regex("<br\\s*/?>|</?(p|div)[^>]*>", RegexOption.IGNORE_CASE), "\n").lineSequence()) {
            val m = CALIBRE_SERIES.find(line) ?: continue
            val number = m.groupValues[2].replace(',', '.').toFloatOrNull() ?: continue
            return m.groupValues[1] to number
        }
        return null
    }

    private fun link(e: Element, base: String) = Link(
        href = resolve(base, e.getAttribute("href")),
        rel = e.getAttribute("rel").ifEmpty { null },
        type = e.getAttribute("type").ifEmpty { null },
        title = e.getAttribute("title").ifEmpty { null },
        pseCount = (e.getAttributeNS(PSE_NS, "count").ifEmpty { e.getAttribute("pse:count") }).toIntOrNull(),
    )

    /**
     * An address that looks like the user's own network (home server: Suwayomi, Kavita, Komga…),
     * where plain http is allowed for BROWSING a catalog: localhost, private IPv4 ranges,
     * Tailscale's range, .local / .lan / .home.arpa names, IPv6 local addresses. Names like
     * nas.lan are resolved by whichever Wi-Fi the device is on (a café's too), so they are only
     * "probably" home: a sign-in is never sent to them over http (see [signInOverHttpAllowed]).
     */
    fun isLocalHost(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']')?.trimEnd('.') ?: return false
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return true
        return isPrivateIp(h) || isTailscaleIp(h)
    }

    private fun ipv4(host: String): List<Int>? = host.split('.').takeIf { it.size == 4 }?.map { p ->
        // Plain decimal only ("010" could be read as octal elsewhere).
        if (p.isEmpty() || p.length > 3 || !p.all(Char::isDigit) || (p.length > 1 && p[0] == '0')) return null
        p.toInt().takeIf { it in 0..255 } ?: return null
    }

    /**
     * An IP address written out (not a name) in a private / loopback / link-local range:
     * 127/8, 10/8, 172.16/12, 192.168/16, 169.254/16, ::1, fc00::/7, fe80::/10.
     */
    fun isPrivateIp(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']') ?: return false
        ipv4(h)?.let { (a, b) ->
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
        }
        if (':' !in h || !h.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '%' || it == '.' }) return false
        val first = h.substringBefore(':').padStart(4, '0')
        return h == "::1" || first.startsWith("fc") || first.startsWith("fd") ||
            (first.startsWith("fe") && first[2] in "89ab")
    }

    /** An IP address written out in 100.64.0.0/10 (Tailscale's addresses; also carrier NAT). */
    fun isTailscaleIp(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']') ?: return false
        val v4 = ipv4(h) ?: return false
        return v4[0] == 100 && v4[1] in 64..127
    }

    /**
     * May a catalog's sign-in go to [host] over plain http? Only to an IP address on the user's
     * own network, never to a name (nas.lan, *.local… are answered by whatever network the
     * device is on), and to a 100.64/10 address only while Tailscale is up ([tailscaleUp]: its
     * traffic is encrypted end to end; without it that range is the mobile carrier's).
     */
    fun signInOverHttpAllowed(host: String?, tailscaleUp: Boolean): Boolean =
        isPrivateIp(host) || (tailscaleUp && isTailscaleIp(host))

    /** [href] relative to [base]. Search templates' {braces} aren't URI characters: kept aside. */
    fun resolve(base: String, href: String): String {
        val safe = href.trim().replace(" ", "%20").replace("{", "%7B").replace("}", "%7D")
        runCatching { return URI(base).resolve(safe).toString().replace("%7B", "{").replace("%7D", "}") }
        // Addresses servers send aren't always strict URIs (unescaped [ ] | ^ or accents): the
        // lenient URL resolver, then plain joining.
        runCatching { return java.net.URL(java.net.URL(base), safe).toString().replace("%7B", "{").replace("%7D", "}") }
        val b = runCatching { URI(base) }.getOrNull() ?: return href
        return when {
            href.startsWith("//") -> "${b.scheme}:$href"
            href.startsWith("/") -> "${b.scheme}://${b.rawAuthority}$href"
            "://" in href -> href
            else -> base.substringBeforeLast('/') + "/" + href
        }
    }

    /** Summaries may be HTML: plain text for the list. */
    internal fun plain(s: String): String =
        // (In HTML a line break of the source is only a space.)
        (if (TAG_SIGN.containsMatchIn(s)) s.replace(Regex("\\s+"), " ") else s)
            .replace(BREAKS, "\n").replace(TAG_SIGN, "")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
            .replace(CHARACTER) { m ->
                val code = m.groupValues[2].ifEmpty { null }?.toIntOrNull(16) ?: m.groupValues[1].toIntOrNull()
                if (code != null && code >= 32 && Character.isValidCodePoint(code)) String(Character.toChars(code)) else " "
            }
            .replace(Regex("[\\s&&[^\n]]+"), " ").replace(Regex(" ?\n[ \n]*"), "\n").trim()

    private val TAG_SIGN = Regex("""</?[A-Za-z!][^>]*>""")
    private val BREAKS = Regex("""</?(?:br|p|div|li|ul|ol|h[1-6]|blockquote|table|tr|hr)\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val CHARACTER = Regex("""&#(?:(\d{1,7})|[xX]([0-9a-fA-F]{1,6}));""")
}
