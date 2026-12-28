package dev.thorreader.app.engine

import dev.thorreader.app.data.Book
import dev.thorreader.app.io.NaturalOrder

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

    /** The id of a series made of a catalog's books (Calibre lists books one by one and says the series of each). */
    const val BOOK_SERIES = "book-series:"

    /** A row of the Online shelf; [also]: the titles of the books a series stands for, so that a search finds it by them. */
    class Row(val entry: Opds.Entry, val also: List<String> = emptyList())

    /**
     * [entries], a catalog's list, with the books of one series as a single row, where the first of them was: its name, their
     * authors and the cover of its lowest number. A book alone in its series stays a book.
     */
    fun stacked(entries: List<Opds.Entry>): List<Row> {
        fun keyOf(e: Opds.Entry) = if (e.isBook && !e.isSuwayomiChapter) compact(e.series) else ""
        val groups = entries.groupBy(::keyOf).filter { (k, v) -> k.isNotEmpty() && v.size > 1 }
        val done = HashSet<String>()
        return entries.mapNotNull { e ->
            val k = keyOf(e)
            val books = groups[k] ?: return@mapNotNull Row(e)
            if (!done.add(k)) return@mapNotNull null
            val first = books.minBy { it.seriesNumber ?: Float.MAX_VALUE }
            val series = Opds.Entry(
                BOOK_SERIES + k, first.series.orEmpty().trim(), books.flatMap { it.authors }.distinct().take(2), null,
                first.links.filter { it.rel?.startsWith("http://opds-spec.org/image") == true || it.rel?.endsWith("/thumbnail") == true || it.rel?.endsWith("/cover") == true },
            )
            Row(series, books.map { it.title })
        }
    }

    /**
     * The books of one series of a catalog, first to last: by their numbers in the series. When these don't tell them apart
     * (Calibre gives 1 to each book whose series was typed without a number), by their titles, "#2" before "#10".
     */
    fun inSeriesOrder(books: List<Opds.Entry>): List<Opds.Entry> {
        val byTitle = Comparator<Opds.Entry> { a, b -> NaturalOrder.compare(a.title, b.title) }
        val numbered = books.mapNotNull { it.seriesNumber }.let { it.size == books.size && it.toSet().size == it.size }
        return books.sortedWith(if (numbered) compareBy<Opds.Entry> { it.seriesNumber }.then(byTitle) else byTitle)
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
     * One series (linked to a catalog's, see [autoSource]): keep [ahead] unread volumes / chapters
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
        // (Not a file nobody got to the end of: read from its catalog only. Nor does it count among those kept.)
        val remove = if (keep < 0) emptyList() else done.filterNot { it.first.fromOnline }.sortedByDescending { it.second.second }.drop(keep)
            .map { it.first }.filter { it.id != open }
        return Plan(remove, kind, pos, download)
    }

    /**
     * The next [count] online chapters to download: same kind, numbered after [after], not
     * in the library ([owned]), in order. Not one that was read from the catalog, or its copy ([read]: [Opds.Entry.baseId]).
     */
    fun nextToDownload(
        chapters: List<Opds.Entry>, kind: MangaUnits.Kind, after: Float, count: Int, read: Set<String> = emptySet(), owned: (Opds.Entry) -> Boolean,
    ): List<Opds.Entry> {
        if (count <= 0) return emptyList()
        val done = if (read.isEmpty()) emptySet() else chapters.filter { it.baseId in read }.mapTo(HashSet()) { titleKey(it.title) }
        return chapters.mapNotNull { e -> unitOfTitle(e.title)?.takeIf { it.kind == kind }?.number()?.let { e to it } }
            .filter { it.second > after }
            .sortedBy { it.second }
            .distinctBy { it.second }
            .filterNot { it.first.baseId in read || titleKey(it.first.title) in done || owned(it.first) }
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
    fun ownedUnits(names: Collection<String?>, books: List<Book>): Set<Pair<MangaUnits.Kind, Float>> = ownedBooks(names, books).keys

    /** The library's book that is the chapter [title] of the series [names]. */
    fun ownedBook(title: String, names: Collection<String?>, books: List<Book>): Book? = numberOf(title)?.let { ownedBooks(names, books)[it]?.firstOrNull() }

    /** [ownedUnits], with the books. */
    private fun ownedBooks(names: Collection<String?>, books: List<Book>): Map<Pair<MangaUnits.Kind, Float>, List<Book>> {
        val keys = names.map { compact(it) }.filter { it.isNotEmpty() }.toSet()
        if (keys.isEmpty()) return emptyMap()
        val out = HashMap<Pair<MangaUnits.Kind, Float>, MutableList<Book>>()
        fun add(kind: MangaUnits.Kind, n: Float, b: Book) { out.getOrPut(kind to n) { ArrayList() } += b }
        for (b in books) {
            if (compact(b.series) !in keys) continue
            val bu = MangaUnits.fromFileName(b.fileName) ?: MangaUnits.fromFileName(b.title + ".x")
            val bn = bu?.number()
            when {
                bu != null && bn != null -> add(bu.kind, bn, b)
                // No unit in its names: its number counts as either kind.
                b.seriesNumber != null -> { add(MangaUnits.Kind.VOLUME, b.seriesNumber, b); add(MangaUnits.Kind.CHAPTER, b.seriesNumber, b) }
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

    // ---- files with the same number (a series' collection) ------------------------------------------

    /** A title to tell two files of the same number apart: only the case and the spaces don't count. */
    fun titleKey(title: String): String = Opds.cleanTitle(title).lowercase().replace(SPACES, " ").trim()

    private val SPACES = Regex("""\s+""")
    private val ASIDE = Regex("""(?<!\p{L})(extras?|specials?|spécial|spéciale|bonus|omake|gaiden|side story|hors[- ]série|part|partie|pt)(?!\p{L})""", RegexOption.IGNORE_CASE)

    /** The title says it is not all of its volume or chapter, or something beside it: "Volume 2 Extra", "Chapter 90 Part 2". */
    fun isAside(title: String): Boolean = ASIDE.containsMatchIn(Opds.cleanTitle(title))

    /** A catalog's title as (kind, number), or null if it has none. */
    fun numberOf(title: String): Pair<MangaUnits.Kind, Float>? = unitOfTitle(title)?.let { u -> u.number()?.let { u.kind to it } }

    /** After "Chapter 5": ": The Exam", " - The Exam". */
    private val CHAPTER_NAME = Regex("""\s*(?::|\s[-–—])\s*([^\d]*\p{L}[^\d]*)""")
    private val OTHER_PLACE = Regex("""(?<!\p{L})(seasons?|saisons?|volumes?|vol|tomes?|arcs?|acts?|actes?|books?|livres?)(?!\p{L})""")

    /**
     * Two titles ([titleKey]) of one chapter, one with its name and the other without: "Chapter 5" and "Chapter 5: The
     * Exam". All that comes before the name (season, volume) is the same, and the name says nothing of another place.
     */
    private fun onlyNamed(a: String, b: String): Boolean {
        val (bare, named) = if (a.length < b.length) a to b else b to a
        if (!named.startsWith(bare) || !bare.last().isDigit() || isAside(named)) return false
        val name = CHAPTER_NAME.matchEntire(named.substring(bare.length)) ?: return false
        return !OTHER_PLACE.containsMatchIn(name.groupValues[1])
    }

    /**
     * The numbers that files with different titles share in the list [all] of a catalog, in its order
     * ("[Season 1] Ep. 1" and "[Season 2] Ep. 1"): the number alone doesn't say which of them the library has.
     * Not a chapter that two groups title with and without its name, when the list has the two side by side: a
     * numbering that starts again puts them far apart.
     */
    fun shared(all: List<Opds.Entry>): Set<Pair<MangaUnits.Kind, Float>> {
        class Seen(val title: String, var last: Int, var other: String? = null, var apart: Boolean = false)
        val seen = HashMap<Pair<MangaUnits.Kind, Float>, Seen>()
        val out = HashSet<Pair<MangaUnits.Kind, Float>>()
        all.forEachIndexed { i, e ->
            val n = numberOf(e.title) ?: return@forEachIndexed
            val t = titleKey(e.title)
            val s = seen[n]
            if (s == null) {
                seen[n] = Seen(t, i)
                return@forEachIndexed
            }
            if (t != s.title && t != s.other) {
                if (s.other == null && n.first == MangaUnits.Kind.CHAPTER && onlyNamed(s.title, t)) s.other = t else out += n
            }
            if (s.last != i - 1) s.apart = true
            if (s.other != null && s.apart) out += n
            s.last = i
        }
        return out
    }

    /**
     * What the library ([books]) doesn't have of a catalog's list [all]: neither its file ([fileOf]: where
     * it was downloaded to), nor a book of the series ([names]) with its number. A book known to be the
     * file of another title of the list ("[Season 1] Ep. 1") doesn't hide this one ("[Season 2] Ep. 1").
     */
    fun missing(all: List<Opds.Entry>, names: Collection<String?>, books: List<Book>, fileOf: (Opds.Entry) -> String?): List<Opds.Entry> {
        val owners = owners(all, names, books, fileOf)
        return all.filterIndexed { i, _ -> owners[i] == null }
    }

    /** The book of the library that is each row of [all], or null: see [missing]. */
    fun owners(all: List<Opds.Entry>, names: Collection<String?>, books: List<Book>, fileOf: (Opds.Entry) -> String?): List<Book?> {
        val byUri = books.associateBy { it.uri }
        val files = all.map { e -> fileOf(e)?.takeIf { it in byUri } }
        val titleOf = HashMap<String, String>()
        all.forEachIndexed { i, e -> files[i]?.let { titleOf[it] = titleKey(e.title) } }
        val owned = ownedBooks(names, books)
        return all.mapIndexed { i, e ->
            files[i]?.let { return@mapIndexed byUri[it] }
            val same = numberOf(e.title)?.let { owned[it] } ?: return@mapIndexed null
            val title = titleKey(e.title)
            same.firstOrNull { b -> titleOf[b.uri].let { it == null || it == title } }
        }
    }

    // ---- which library series automatic downloads / removal may touch -----------------------------

    /** An online series' identity, as Catalogs records it for its downloads ("catalog id|series"). */
    fun sourceKey(catalogId: String, onlineTitle: String): String = catalogId + "|" + compact(Opds.cleanTitle(onlineTitle))

    /** Of the [sources] kept for files (by key, each a [sourceKey]), those of the catalogs [before], now of the one with the id [id]. */
    fun movedSources(sources: Map<String, *>, before: Set<String>, id: String): Map<String, String> = sources.mapNotNull { (k, v) ->
        (v as? String)?.takeIf { it.substringBefore('|') in before }?.let { k to id + "|" + it.substringAfter('|') }
    }.toMap()

    /** Of all the lines [saved], those to write for the downloads of the catalog [id], which is removed: kept apart, nothing else sees them ([backRows]). */
    fun leftRows(saved: Map<String, *>, id: String): Map<String, String> = saved.mapNotNull { (k, v) ->
        (v as? String)?.takeIf { k.startsWith("file_${id}_") }?.let { "old_" + k.removePrefix("file_") to it }
    }.toMap()

    /** The catalogs [before] are the one with the id [id] now: what [leftRows] kept of them -> the line to write; null: there is one already. */
    fun backRows(saved: Map<String, *>, before: Set<String>, id: String): Map<String, Pair<String, String>?> = buildMap {
        val claimed = HashMap<String, String>()
        for ((k, v) in saved) {
            if (v !is String) continue
            val was = before.firstOrNull { k.startsWith("old_${it}_") } ?: continue
            val line = "file_${id}_" + k.removePrefix("old_${was}_")
            val base = line.removeSuffix(":metadata")
            val other = claimed.put(base, k)
            if (other != null) put(other, null)
            put(k, (line to v).takeIf { other == null && base !in saved && "$base:metadata" !in saved })
        }
    }

    /**
     * Series info links (key "catalog id|key(online title)" -> the library series name chosen)
     * turned into: compact library series name -> the online series' [sourceKey].
     */
    fun linkedNames(links: Map<String, String>): Map<String, String> {
        val out = HashMap<String, String>()
        for ((k, series) in links) {
            val c = compact(series)
            if (c.isNotEmpty()) out[c] = k.substringBefore('|') + "|" + k.substringAfter('|').replace(" ", "")
        }
        return out
    }

    /**
     * The online series a library series ([books], one series) is linked to: the one most of
     * its books were downloaded from ([sourceOf]), else the one the user linked to its name in
     * Series info ([linked], from [linkedNames]). Null: a series that only shares a name with an
     * online one (local light novels called "Overlord" next to the "Overlord" manga) - automatic
     * downloads and removal leave it alone.
     */
    fun autoSource(books: List<Book>, sourceOf: (String) -> String?, linked: Map<String, String>): String? =
        books.mapNotNull { sourceOf(it.uri) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: books.firstNotNullOfOrNull { linked[compact(it.series)] }

    /**
     * Is [b] a chapter downloaded for the online series [series] ([autoSource]), as far as "Remove finished" goes? [source]: the series it was
     * downloaded from; null: by itself, or not at all. In a series its server gave it, that must be the one it was downloaded from.
     */
    fun isChapterOf(b: Book, source: String?, series: String): Boolean = 
        source != null && (!b.fromServer("series") || source == series || compact(b.series) == source.substringAfter('|'))

    /**
     * May "Remove finished" delete this book's file (its series being linked, [autoSource])?
     * A catalog download ([isChapterOf]) always; a watched folder's file only when the user chose "and watched
     * folders"; anything else (a file picked by hand) never.
     */
    fun mayRemove(isCatalogFile: Boolean, inWatchedFolder: Boolean, foldersAllowed: Boolean): Boolean =
        isCatalogFile || (inWatchedFolder && foldersAllowed)

    /**
     * What automatic downloads did per online series, kept on disk: a chapter downloaded once
     * (even if the user deleted it since, or its import failed) is never downloaded again, and
     * one that failed ("Not available yet") is tried again a day later at the earliest.
     */
    class AutoMarks {
        private val done = HashSet<String>()
        private val failedAt = HashMap<String, Long>()

        fun skip(id: String, now: Long): Boolean = id in done || failedAt[id]?.let { now - it in 0 until RETRY_MS } == true
        fun done(id: String) { done += id; failedAt.remove(id) }
        fun failed(id: String, now: Long) { if (id !in done) failedAt[id] = now }

        fun toJson(): String = org.json.JSONObject()
            .put("done", org.json.JSONArray(done.toList()))
            .put("failed", org.json.JSONObject().apply { failedAt.forEach { (k, v) -> put(k, v) } })
            .toString()

        companion object {
            const val RETRY_MS = 24L * 60 * 60 * 1000

            fun fromJson(s: String?): AutoMarks = AutoMarks().apply {
                val o = runCatching { org.json.JSONObject(s ?: return@apply) }.getOrNull() ?: return@apply
                o.optJSONArray("done")?.let { a -> for (i in 0 until a.length()) done += a.optString(i) }
                o.optJSONObject("failed")?.let { f -> f.keys().forEach { k -> failedAt[k] = f.optLong(k) } }
            }
        }
    }

    /**
     * The library worked out once (off the screen's thread) for the Online shelf: each row's
     * "3 in library" and "In library" are then lookups, not a pass over every book with regexes.
     */
    class LibraryIndex(books: List<Book>, sourceOf: (String) -> String?) {
        private val bySeries = HashMap<String, MutableList<Int>>()
        private val bySource = HashMap<String, MutableList<Int>>()
        private val byTitle = HashMap<String, MutableList<String>>()

        init {
            books.forEachIndexed { i, b ->
                compact(b.series).takeIf { it.isNotEmpty() }?.let { bySeries.getOrPut(it) { ArrayList() } += i }
                sourceOf(b.uri)?.let { bySource.getOrPut(it) { ArrayList() } += i }
                key(b.title).takeIf { it.isNotEmpty() }?.let { byTitle.getOrPut(it) { ArrayList() } += key(b.author) }
            }
        }

        /** How many books are of the series named any of [names], or downloaded from [source]. */
        fun seriesCount(names: Collection<String?>, source: String?): Int {
            val hit = HashSet<Int>()
            names.map { compact(it) }.filter { it.isNotEmpty() }.distinct().forEach { n -> bySeries[n]?.let { hit += it } }
            source?.let { s -> bySource[s]?.let { hit += it } }
            return hit.size
        }

        /** Same as [bookInLibrary]. */
        fun hasBook(e: Opds.Entry): Boolean {
            val t = key(Opds.cleanTitle(e.title)).ifEmpty { return false }
            val a = key(e.authors.firstOrNull())
            return byTitle[t]?.any { ba -> a.isEmpty() || ba.isEmpty() || ba.contains(a) || a.contains(ba) } == true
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
