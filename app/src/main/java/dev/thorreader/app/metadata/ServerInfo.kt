package dev.thorreader.app.metadata

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.importer.BookFormat

/** What the server a book was downloaded from says of it. Null: it says nothing of that. */
data class ServerInfo(
    val title: String? = null,
    val authors: String? = null,
    val series: String? = null,
    val number: Float? = null,
    /** As [Book.genres]. */
    val genres: String? = null,
    val publisher: String? = null,
    val year: Int? = null,
    val description: String? = null,
    /** Out of 5. */
    val rating: Float? = null,
    /** The address of its cover. */
    val cover: String? = null,
) {
    companion object {
        /** Calibre's name for a book without an author or a title, in the languages of the app. */
        private val UNKNOWN = setOf("unknown", "inconnu", "inconnu(e)", "inconnu·e", "desconocido", "unbekannt", "sconosciuto", "desconhecido", "不明")

        private fun known(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() && it.lowercase() !in UNKNOWN }

        fun clean(
            title: String? = null, authors: List<String> = emptyList(), series: String? = null, number: Float? = null, tags: List<String> = emptyList(),
            publisher: String? = null, year: Int? = null, description: String? = null, rating: Float? = null, cover: String? = null,
        ): ServerInfo = ServerInfo(
            title = known(title),
            // (Calibre keeps the comma of "Smith, John" as "|"; its content server writes several names as "A & B".)
            authors = authors.flatMap { it.split(" & ") }.mapNotNull { known(it.replace('|', ',')) }.distinct().joinToString(", ").ifEmpty { null },
            series = series?.trim()?.ifEmpty { null },
            number = number,
            genres = genres(tags),
            publisher = publisher?.trim()?.ifEmpty { null },
            year = year,
            description = description?.trim()?.ifEmpty { null },
            rating = rating?.takeIf { it > 0f && it <= 5f },
            cover = cover,
        )

        /** The user's own tags, as they are; only one too long for a genre is looked into ("Fiction / Fantasy / General"). */
        private fun genres(tags: List<String>): String? = Genres.join(
            tags.flatMap { it.split(',', ';') }.map { it.trim() }.filter { it.isNotEmpty() }.flatMap { if (Genres.isTag(it)) listOf(Genres.canonical(it)) else Genres.map(it) },
        )

        /** What the row [e] of a catalog says of its book. [comic]: the book is one. Null: nothing (a chapter of Suwayomi has only its own title). */
        fun of(e: Opds.Entry, comic: Boolean): ServerInfo? {
            if (e.isSuwayomiChapter) return null
            val d = e.details ?: return e.series?.let { clean(series = it, number = e.seriesNumber) }
            return clean(
                // ("Volume 3": Komga's title of a comic says less than the one made here.)
                title = e.title.takeIf { d.own && (!comic || d.server != Opds.Server.OTHER) },
                authors = if (d.own) e.authors else emptyList(),
                series = e.series,
                number = e.seriesNumber,
                tags = d.tags,
                publisher = d.publisher,
                year = d.year,
                description = e.summary.takeIf { d.own },
                rating = d.rating,
                cover = e.cover,
            )
        }
    }
}

/**
 * Who says what of a book: typed by hand, then the server it comes from, then its file, then the online lookup. What a server
 * doesn't say never empties anything. Pure, unit-tested.
 */
object ServerRules {
    private const val COVER = "cover"

    /** The fields a server can say, by the names of [Book.editedFields]. */
    val FIELDS = listOf("title", "authors", "series", "number", "genres", "description", "publisher", "year", "rating")

    fun split(fields: String?): List<String> = fields?.split(',')?.filter { it.isNotBlank() }.orEmpty()
    fun join(fields: Collection<String>): String? = fields.distinct().joinToString(",").ifEmpty { null }

    /** [this] with the [field] of [from]. */
    fun Book.with(field: String, from: Book): Book = when (field) {
        "title" -> copy(title = from.title)
        "authors" -> copy(author = from.author)
        "series" -> copy(series = from.series)
        "number" -> copy(seriesNumber = from.seriesNumber)
        "genres" -> copy(genres = from.genres)
        "description" -> copy(description = from.description)
        "publisher" -> copy(publisher = from.publisher)
        "year" -> copy(year = from.year)
        "rating" -> copy(rating = from.rating)
        "type" -> copy(typeOverride = from.typeOverride)
        else -> this
    }

    /** [b] with what its server says. */
    fun apply(b: Book, s: ServerInfo): Book {
        val said = LinkedHashSet(split(b.serverFields))
        fun <T : Any> take(field: String, old: T?, new: T?): T? {
            if (new == null || b.edited(field)) return old
            said += field
            return new
        }
        val series = take("series", b.series, s.series)
        // (The number is one of the server's series: it says nothing in a series named by hand.)
        val sameSeries = s.series != null && seriesKey(series) == seriesKey(s.series)
        return b.copy(
            title = take("title", b.title, s.title) ?: b.title,
            author = take("authors", b.author, s.authors),
            series = series,
            seriesNumber = take("number", b.seriesNumber, s.number.takeIf { sameSeries }),
            genres = take("genres", b.genres, s.genres),
            description = take("description", b.description, s.description),
            publisher = take("publisher", b.publisher, s.publisher),
            year = take("year", b.year, s.year),
            rating = take("rating", b.rating, s.rating),
            serverFields = join(said),
        )
    }

    /** Do [a] and [b] say the same? (Whoever said it.) */
    fun same(a: Book, b: Book): Boolean = FIELDS.fold(a) { x, f -> x.with(f, b) } == a

    /**
     * [wanted] was worked out from an older copy of [now], the row as it is: what was typed or came from the server meanwhile stays.
     */
    fun keep(now: Book, wanted: Book): Book =
        (FIELDS + "type").filter { now.held(it) }.fold(wanted) { b, f -> b.with(f, now) }.copy(editedFields = now.editedFields, serverFields = now.serverFields)

    /** [final], saved by hand from an older copy of [now]: only the fields [changed] in it, the others are as they are now. */
    fun byHand(now: Book, final: Book, changed: Collection<String>): Book =
        FIELDS.filter { it !in changed }.fold(final) { b, f -> b.with(f, now) }
            .copy(editedFields = join(split(now.editedFields) + split(final.editedFields)), serverFields = now.serverFields, coverPath = now.coverPath)

    // ---- cover ----

    /** Lower than this, a cover is only a thumbnail. (Those of files are kept 480 px high.) */
    private const val SMALL = 300

    /** Is the server's cover worth asking for? [height]: of the one here, null if there is none. [made]: that one is only the first page of a text. */
    fun wantsCover(b: Book, height: Int?, made: Boolean): Boolean = !hasServerCover(b) && (height == null || made || height < SMALL)

    /** And better than it? [server]: its height. */
    fun takesCover(height: Int?, made: Boolean, server: Int): Boolean = height == null || (made && server >= SMALL) || server > height

    fun hasServerCover(b: Book): Boolean = b.fromServer(COVER)
    fun withCover(b: Book, path: String): Book = b.copy(coverPath = path, serverFields = join(split(b.serverFields) + COVER))
}
