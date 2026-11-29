package dev.thorreader.app.engine

import dev.thorreader.app.data.Book

/**
 * The library's Online shelf, pure part (unit-tested): which feed of a catalog lists everything
 * (Suwayomi's "All Series", Calibre's "By newest", Calibre-Web's "Recently added Books",
 * Komga's "All series"…), what an entry is (a series to open, a book to download), and whether
 * it is already in the library.
 */
object OnlineLogic {
    enum class Kind { SERIES, BOOK }

    /** Root rows that list a whole catalog, best first. */
    private val ALL_FEEDS = listOf(
        Regex("""^all series$"""),
        Regex("""^all books$"""),
        Regex("""^(by )?newest$|^recently added( books)?$|^latest books$|^new books$"""),
        Regex("""^(by )?title$|^alphabetical( books)?$"""),
        Regex("""^series$"""),
        Regex("""^books$"""),
    )

    /**
     * The address of the feed that lists the whole catalog: the root itself when it already
     * lists books, else its "all" row; null when there is none (a catalog of shelves only, like
     * Project Gutenberg: nothing to show, rather than thousands of books).
     */
    fun allFeed(rootUrl: String, root: Opds.Feed): String? {
        if (root.entries.any { it.isBook }) return rootUrl
        for (rule in ALL_FEEDS) {
            root.entries.firstOrNull { e -> e.navigation != null && rule.matches(Opds.cleanTitle(e.title).lowercase().trim()) }
                ?.let { return it.navigation!!.href }
        }
        return null
    }

    fun kindOf(e: Opds.Entry): Kind? = when {
        e.isBook -> Kind.BOOK
        e.navigation != null -> Kind.SERIES
        else -> null
    }

    /** Letters and digits only, lower case: "Witch Hat Atelier, Vol. 1" ≈ "witch hat atelier vol 1". */
    fun key(s: String?): String = s.orEmpty().lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /**
     * A series name to compare: [key] without spaces, so "Cardcaptor Sakura - Clear Card Arc"
     * (AniList) and "Card Captor Sakura – Clear Card Arc" (the catalog) are the same series.
     */
    fun compact(s: String?): String = key(s).replace(" ", "")

    /**
     * How many library books belong to the series [e], for "3 in library": same series name as
     * the catalog's, or as the one the user linked it to ([alias], Series info).
     */
    fun seriesInLibrary(e: Opds.Entry, books: List<Book>, alias: String? = null): Int {
        val keys = setOf(compact(Opds.cleanTitle(e.title)), compact(alias)) - ""
        if (keys.isEmpty()) return 0
        return books.count { compact(it.series) in keys }
    }

    /** The volume / chapter an online chapter's title names ("⭕ Volume 6", "Chapter 12: The Exam"). */
    fun unitOfTitle(title: String): MangaUnits.Unit? =
        MangaUnits.fromFileName(Opds.cleanTitle(title).replace(Regex("""[\/:*?"<>|]"""), " ") + ".cbz")

    /** Its number: the volume's for a volume, the chapter's for a chapter. */
    private fun MangaUnits.Unit.number(): Float? = if (kind == MangaUnits.Kind.VOLUME) volume else chapter

    /**
     * Is that volume / chapter of [series] already in the library? Same series, same kind
     * (volume or chapter) and number - so it isn't downloaded twice.
     */
    fun chapterInLibrary(series: String?, title: String, books: List<Book>): Boolean {
        val k = compact(series).ifEmpty { return false }
        val u = unitOfTitle(title) ?: return false
        val n = u.number() ?: return false
        return books.any { b ->
            if (compact(b.series) != k) return@any false
            val bu = MangaUnits.fromFileName(b.fileName) ?: MangaUnits.fromFileName(b.title + ".x")
            val bn = bu?.number()
            if (bu != null && bn != null) bu.kind == u.kind && bn == n else b.seriesNumber == n
        }
    }

    /** Is the book [e] in the library (same title, and same author when both have one)? */
    fun bookInLibrary(e: Opds.Entry, books: List<Book>): Boolean {
        val t = key(Opds.cleanTitle(e.title)).ifEmpty { return false }
        val a = key(e.authors.firstOrNull())
        return books.any { b ->
            key(b.title) == t && (a.isEmpty() || b.author.isNullOrBlank() || key(b.author).let { ba -> ba.contains(a) || a.contains(ba) })
        }
    }
}
