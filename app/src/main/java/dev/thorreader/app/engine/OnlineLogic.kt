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
        // French (Calibre in French: "Par Le plus récent", "Par Titre"; Calibre-Web)
        Regex("""^tous les livres$|^toutes les séries$|^(par )?le plus récent$|^(livres )?récemment ajoutés$"""),
        Regex("""^(by )?title$|^alphabetical( books)?$|^(par )?titre$"""),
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
        // Calibre's content server, whatever its language: its "newest" list has a fixed address.
        root.entries.firstOrNull { it.navigation?.href?.contains("/navcatalog/4f6e6577657374") == true }?.let { return it.navigation!!.href }
        for (rule in ALL_FEEDS) {
            root.entries.firstOrNull { e -> e.navigation != null && rule.matches(Opds.cleanTitle(e.title).lowercase().trim()) }
                ?.let { return it.navigation!!.href }
        }
        return null
    }

    /**
     * A catalog's list of categories (Suwayomi's "Categories": the user's own shelves of
     * series, like "CLAMP" or "Comics"), or null when it has none.
     */
    fun categoriesFeed(root: Opds.Feed): String? =
        root.entries.firstOrNull { e -> e.navigation != null && Opds.cleanTitle(e.title).lowercase().trim() == "categories" }?.navigation?.href

    fun kindOf(e: Opds.Entry): Kind? = when {
        e.isBook -> Kind.BOOK
        e.navigation != null -> Kind.SERIES
        else -> null
    }

    /** Letters and digits only, lower case: "Witch Hat Atelier, Vol. 1" ≈ "witch hat atelier vol 1". */
    fun key(s: String?): String = s.orEmpty().lowercase().replace(NOT_WORD, " ").trim()

    // Compiled once: these run for every chapter of a long series (One Piece: 1,100+).
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val BAD_FILE_CHARS = Regex("""[\/:*?"<>|]""")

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
        MangaUnits.fromFileName(Opds.cleanTitle(title).replace(BAD_FILE_CHARS, " ") + ".cbz")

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

    // ---- automatic downloads / clean-up (Settings → Catalogs) ---------------------------------------

    /** What to do for one series: books to remove, and how many to download after [after]. */
    data class Plan(val remove: List<Book>, val kind: MangaUnits.Kind?, val after: Float?, val download: Int)

    /** A library book's volume / chapter (from its file name, else its title, else its number). */
    fun unitOfBook(b: Book): Pair<MangaUnits.Kind, Float>? {
        val u = MangaUnits.fromFileName(b.fileName) ?: MangaUnits.fromFileName(b.title + ".x")
        val n = u?.number()
        return when {
            u != null && n != null -> u.kind to n
            b.seriesNumber != null -> MangaUnits.Kind.VOLUME to b.seriesNumber
            else -> null
        }
    }

    /**
     * One series (its books downloaded from a catalog): keep [ahead] unread volumes / chapters
     * after where the reader is, and remove the finished ones except the [keep] last
     * ([keep] < 0: never remove). A series not started (nothing finished or begun) is left alone.
     * [open]: the book being read, never removed.
     */
    fun plan(books: List<Book>, ahead: Int, keep: Int, open: Long? = null): Plan {
        val units = books.mapNotNull { b -> unitOfBook(b)?.let { b to it } }
        // The series' kind: what most of its books are (volumes, or chapters).
        val kind = units.groupingBy { it.second.first }.eachCount().maxByOrNull { it.value }?.key
            ?: return Plan(emptyList(), null, null, 0)
        val same = units.filter { it.second.first == kind }
        val done = same.filter { it.first.completed }
        val begun = same.filter { !it.first.completed && (it.first.progress > 0f || it.first.lastPage > 0) }
        if (done.isEmpty() && begun.isEmpty()) return Plan(emptyList(), kind, null, 0)
        // Where the reader is: the furthest one finished or begun.
        val pos = (done + begun).maxOf { it.second.second }
        val unreadAfter = same.count { !it.first.completed && it.second.second > pos }
        val download = if (ahead > 0) (ahead - unreadAfter).coerceAtLeast(0) else 0
        val remove = if (keep < 0) emptyList() else done.sortedByDescending { it.second.second }.drop(keep)
            .map { it.first }.filter { it.id != open }
        return Plan(remove, kind, pos, download)
    }

    /**
     * The next [count] online chapters to download: same kind, numbered after [after], not
     * in the library ([owned]), in order.
     */
    fun nextToDownload(chapters: List<Opds.Entry>, kind: MangaUnits.Kind, after: Float, count: Int, owned: (Opds.Entry) -> Boolean): List<Opds.Entry> {
        if (count <= 0) return emptyList()
        return chapters.mapNotNull { e -> unitOfTitle(e.title)?.takeIf { it.kind == kind }?.number()?.let { e to it } }
            .filter { it.second > after }
            .sortedBy { it.second }
            .distinctBy { it.second }
            .filterNot { owned(it.first) }
            .take(count).map { it.first }
    }

    /**
     * Chapters / volumes in reading order: volumes first, then chapters, each by number
     * (1, 1.5, 2… 10); ones without a number keep their place at the end.
     */
    fun inReadingOrder(list: List<Opds.Entry>): List<Opds.Entry> = list.withIndex().sortedWith(
        compareBy<IndexedValue<Opds.Entry>>(
            { unitOfTitle(it.value.title)?.let { u -> if (u.kind == MangaUnits.Kind.VOLUME) 0 else 1 } ?: 2 },
            { unitOfTitle(it.value.title)?.number() ?: Float.MAX_VALUE },
            { it.index },
        ),
    ).map { it.value }

    /**
     * The online chapters numbered before the first one of the same kind in the library
     * ([owned]: that series' books) - read already, or not wanted: hidden by default.
     */
    fun beforeOwned(chapters: List<Opds.Entry>, owned: List<Book>): Set<Opds.Entry> {
        val first = owned.mapNotNull { unitOfBook(it) }.groupBy({ it.first }, { it.second }).mapValues { (_, n) -> n.min() }
        if (first.isEmpty()) return emptySet()
        return chapters.filter { e ->
            val u = unitOfTitle(e.title) ?: return@filter false
            val n = u.number() ?: return@filter false
            first[u.kind]?.let { n < it } == true
        }.toSet()
    }

    /**
     * The volumes / chapters the library has of a series named any of [names]: (kind, number)
     * pairs, worked out once, so checking each of a long series' chapters is instant.
     */
    fun ownedUnits(names: Collection<String?>, books: List<Book>): Set<Pair<MangaUnits.Kind, Float>> {
        val keys = names.map { compact(it) }.filter { it.isNotEmpty() }.toSet()
        if (keys.isEmpty()) return emptySet()
        val out = HashSet<Pair<MangaUnits.Kind, Float>>()
        for (b in books) {
            if (compact(b.series) !in keys) continue
            val bu = MangaUnits.fromFileName(b.fileName) ?: MangaUnits.fromFileName(b.title + ".x")
            val bn = bu?.number()
            when {
                bu != null && bn != null -> out += bu.kind to bn
                // No unit in its names: its number counts as either kind.
                b.seriesNumber != null -> { out += MangaUnits.Kind.VOLUME to b.seriesNumber; out += MangaUnits.Kind.CHAPTER to b.seriesNumber }
            }
        }
        return out
    }

    /** Is the online chapter [title] among [owned] (from [ownedUnits])? */
    fun inOwned(title: String, owned: Set<Pair<MangaUnits.Kind, Float>>): Boolean {
        if (owned.isEmpty()) return false
        val u = unitOfTitle(title) ?: return false
        val n = u.number() ?: return false
        return (u.kind to n) in owned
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
