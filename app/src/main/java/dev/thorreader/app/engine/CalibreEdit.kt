package dev.thorreader.app.engine

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.CalibreServer.Place
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.metadata.ServerRules.with
import java.net.URLEncoder
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** The unabridged fields of one answer to /ajax/books. Keep HTML, dates and lists for the second look. */
internal data class CalibreEdit(
    val place: Place, val id: Long, val uuid: String, val modified: String?,
    val title: String, val authors: List<String>, val series: String?, val number: Double?,
    val tags: List<String>, val comments: String?, val date: String?,
) {
    val url: String get() = "${place.base}/cdb/set-fields/$id/" + URLEncoder.encode(place.library, "UTF-8").replace("+", "%20")
    // Decode entities only once, even for the literal text "&lt;".
    val description = comments?.let { Opds.plain(it.replace("&amp;", "&#38;")) }?.ifBlank { null }
    val formatted = SendRules.formatted(comments)

    fun raw(field: String): Any? = when (field) {
        "title" -> title
        "authors" -> authors
        "series" -> series
        "number" -> series to number
        "genres" -> tags
        "description" -> comments
        "year" -> date
        else -> null
    }

    companion object {
        /** A request for just one uuid. A partial or unexpected answer must never be treated as empty fields. */
        fun read(place: Place, uuid: String, text: String): CalibreEdit? {
            val all = JSONObject(text)
            if (all.length() == 0) return null
            val key = all.keys().asSequence().single()
            val id = key.toLong().also { require(it > 0 && it.toString() == key) }
            if (all.isNull(key)) return null
            val b = all.getJSONObject(key)
            require(b.get("uuid") == uuid)
            fun value(k: String) = b.get(k).takeUnless { it === JSONObject.NULL }
            fun list(k: String) = b.getJSONArray(k).let { a -> List(a.length()) { a.get(it) as String } }
            return CalibreEdit(
                place, id, uuid, b.opt("last_modified") as? String, b.get("title") as String, list("authors"),
                value("series") as String?, (value("series_index") as Number?)?.toDouble()?.also { require(it.isFinite()) },
                list("tags"), value("comments") as String?, value("pubdate") as String?,
            )
        }
    }
}

/** The names in editedFields. Only the seven literal JSON keys in [body] can leave the app. */
internal object SendRules {
    private val fields = listOf("title", "authors", "series", "number", "genres", "description", "year")
    private val suffix = Regex("""\[[^\[\]]*]$""")
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val simple = Regex("""</?(?:p|br|div)\s*/?>""", RegexOption.IGNORE_CASE)

    fun formatted(s: String?) = '<' in s.orEmpty().replace(simple, "")
    private fun clean(s: String?) = s.orEmpty().trim().replace(spaces, " ")
    private fun authors(b: Book) = b.author.orEmpty().split(',', '&').map { it.trim() }.filter { it.isNotEmpty() }
    private fun tags(b: Book) = b.genres.orEmpty().split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { clean(it).lowercase() }

    fun possible(b: Book) = fields.filter { f ->
        b.edited(f) && when (f) {
            "title" -> b.title.isNotBlank()
            "series" -> !suffix.containsMatchIn(b.series.orEmpty().trim())
            "number" -> !b.series.isNullOrBlank() && b.seriesNumber?.let { it.isFinite() && it >= 0 } == true
            "year" -> b.year == null || b.year in 1000..2999
            else -> true
        }
    }

    private fun html(text: String?) = text.orEmpty().trim().lines().filter { it.isNotBlank() }.joinToString("") {
        "<p>" + it.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;") + "</p>"
    }

    /**
     * The day of [old] in [year]. Calibre keeps the midnight typed there in UTC: the last hours of a day stand for the next one.
     * Written at noon, so that it is the same day nearly everywhere; earlier on 31 December, which [CalibreServer.yearOf] would give to the next year.
     */
    fun date(year: Int, old: String?): String {
        val day = old?.let { o ->
            runCatching { LocalDate.parse(o.take(10)) }.getOrNull()?.plusDays(if ((o.drop(11).take(2).toIntOrNull() ?: 0) >= 13) 1 else 0)
        }?.takeIf { it.year == CalibreServer.yearOf(old) }
        val d = day?.withYear(year) ?: LocalDate.of(year, 1, 1)
        val hour = if (d.monthValue == 12 && d.dayOfMonth == 31) "09" else "12"
        return "${d}T$hour:00:00+00:00".also { require(CalibreServer.yearOf(it) == year) }
    }

    /** As read here, without dropping tags or turning a missing series into volume one. */
    fun local(b: Book, r: CalibreEdit): Book = b.copy(
        title = r.title, author = r.authors.joinToString(", ") { it.replace('|', ',') }.ifBlank { null },
        series = r.series?.trim()?.ifEmpty { null }, seriesNumber = r.number?.toFloat()?.takeUnless { r.series.isNullOrBlank() },
        genres = r.tags.joinToString("; ").ifBlank { null }, year = CalibreServer.yearOf(r.date),
        description = r.description,
    )

    fun display(b: Book, f: String): String = when (f) {
        "title" -> b.title.trim()
        "authors" -> authors(b).joinToString(", ")
        "series" -> b.series.orEmpty().trim()
        "number" -> b.seriesNumber?.toString()?.removeSuffix(".0").orEmpty()
        "genres" -> tags(b).joinToString("; ")
        "description" -> b.description.orEmpty().trim()
        "year" -> b.year?.toString().orEmpty()
        else -> ""
    }

    fun same(b: Book, remote: Book, f: String): Boolean = when (f) {
        "genres" -> tags(b).map { clean(it).lowercase() }.toSet() == tags(remote).map { clean(it).lowercase() }.toSet()
        "number" -> seriesKey(b.series) == seriesKey(remote.series) && b.seriesNumber == remote.seriesNumber
        else -> clean(display(b, f)) == clean(display(remote, f))
    }

    fun differences(b: Book, r: CalibreEdit): List<String> {
        val remote = local(b, r)
        val possible = possible(b)
        return possible.filter { f ->
            !same(b, remote, f) && (f != "number" || seriesKey(b.series) == seriesKey(remote.series) || "series" in possible)
        }
    }

    fun body(b: Book, r: CalibreEdit, selected: Set<String>): String {
        val changes = JSONObject()
        for (f in differences(b, r)) if (f in selected) when (f) {
            "title" -> changes.put("title", b.title.trim())
            "authors" -> changes.put("authors", JSONArray(authors(b)))
            "series" -> changes.put("series", b.series.orEmpty().trim().ifEmpty { JSONObject.NULL })
            "number" -> if ("series" in selected || seriesKey(b.series) == seriesKey(r.series)) changes.put("series_index", b.seriesNumber!!)
            "genres" -> changes.put("tags", JSONArray(tags(b)))
            "description" -> changes.put("comments", html(b.description))
            "year" -> changes.put("pubdate", b.year?.let { date(it, r.date) } ?: JSONObject.NULL)
        }
        require(changes.length() > 0)
        return JSONObject().put("changes", changes).put("loaded_book_ids", JSONArray()).toString()
    }

    /** Called with the current row inside the write transaction. Nothing else in the row comes from the preview. */
    fun saved(now: Book, sent: Book, after: CalibreEdit, verified: Set<String>): Book {
        if (now.id != sent.id || now.uri != sent.uri) return now
        val keep = verified.filter { f ->
            now.edited(f) && now.with(f, sent) == now && (f != "number" || seriesKey(now.series) == seriesKey(sent.series))
        }
        if (keep.isEmpty()) return now
        val remote = local(now, after)
        return keep.fold(now) { b, f -> b.with(f, remote) }.copy(
            editedFields = ServerRules.join(ServerRules.split(now.editedFields) - keep.toSet()),
            serverFields = ServerRules.join(ServerRules.split(now.serverFields) + keep),
        )
    }
}
