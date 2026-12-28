package dev.thorreader.app.opds

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.StreamLogic

/** The list a chapter was found in, when it is the one of a series. [whole]: all of it is here. */
internal data class StreamList(val url: String, val title: String, val whole: Boolean)

/** What is followed when something of a catalog is read or added: a series, or a single book. */
internal data class FollowTarget(
    val kind: String,
    val listKey: String,
    val listRef: String?,
    /** Its title in the catalog, clean. */
    val title: String,
    val author: String? = null,
    val coverUrl: String? = null,
)

/** The rules of the series read from their catalog: which one it is, its list, two copies of it as one. Pure, unit-tested (FollowTest). */
internal object FollowRules {
    /** The series called [title] whose list is at [url], in the catalog at [catalog]. */
    fun series(url: String, title: String, catalog: String, author: String? = null, coverUrl: String? = null): FollowTarget {
        val name = Opds.cleanTitle(title)
        return FollowTarget(
            OnlineSeries.SERIES, OnlineAddress.seriesKey(url) ?: OnlineAddress.titleKey(name), OnlineAddress.relative(url, catalog) ?: url, name, author, coverUrl,
        )
    }

    /** What the chapter or book [e] is of: the series of [list], else the one it says itself, else it is a single book. */
    fun target(e: Opds.Entry, list: StreamList?, known: String?, catalog: String): FollowTarget {
        val author = e.authors.firstOrNull()
        if (list != null) return series(list.url, list.title, catalog, author)
        val name = StreamLogic.seriesOf(e, known)
        val suwayomi = e.stream?.let { OnlineAddress.suwayomiList(it.href, catalog) }
        return when {
            name != null && suwayomi != null -> series(suwayomi, name, catalog, author)
            name != null -> FollowTarget(OnlineSeries.SERIES, OnlineAddress.titleKey(name), null, name, author)
            else -> FollowTarget(OnlineSeries.BOOK, "b:" + OnlineAddress.safeId(e.baseId), null, StreamLogic.title(e, null), author, e.thumbnail.takeIf { !e.isSuwayomiChapter })
        }
    }

    /**
     * The library's name for a series called [name] in its catalog: the one most of its books already here ([books]) have, so
     * that there is one series and not two.
     */
    fun librarySeries(name: String, books: List<Book>): String =
        books.mapNotNull { b -> b.series?.trim()?.takeIf { it.isNotEmpty() } }.groupBy { seriesKey(it) }.values
            .maxWithOrNull(compareBy<List<String>> { it.size }.thenBy { n -> n.any { seriesKey(it) == seriesKey(name) } })?.first() ?: name

    /** A row of a list that can be read or downloaded (not a folder). */
    fun isChapter(e: Opds.Entry): Boolean = e.isBook || (e.isSuwayomiChapter && e.navigation != null)

    fun chapterOf(e: Opds.Entry, position: Int): OnlineChapter {
        val place = OnlineLogic.numberOf(e.title) ?: e.seriesNumber?.let { MangaUnits.Kind.VOLUME to it }
        return OnlineChapter(
            baseId = e.baseId, position = position, unit = place?.first?.name, number = place?.second, title = e.title,
            links = OnlineChapters.linksOf(e), pages = pagesOf(e),
        )
    }

    fun pagesOf(e: Opds.Entry): Int = (e.stream?.pseCount ?: 0).coerceIn(0, Catalogs.MAX_PAGES)

    /**
     * The chapters [here] once the catalog has sent [list], in reading order. [whole]: all of the list, so what isn't in it has
     * gone: it is kept, not shown, if it was read. Nothing usable in it: nothing changes. [first]: no whole list was here
     * before, so nothing of it is new. [kept]: the page remembered for a chapter that wasn't followed yet.
     */
    fun listed(here: List<OnlineChapter>, list: List<Opds.Entry>, whole: Boolean, first: Boolean, kept: (Opds.Entry) -> Int? = { null }): List<OnlineChapter> {
        val rows = list.filter(::isChapter).distinctBy { it.baseId }.take(MAX_CHAPTERS)
        if (rows.isEmpty()) return here
        val byId = here.associateByTo(HashMap()) { it.baseId }
        val prints = here.filter { OnlineAddress.isPrint(it.baseId) }.associateBy { it.baseId }
        fun mine(e: Opds.Entry) = byId[e.baseId] ?: if (prints.isEmpty()) null else prints[OnlineAddress.safeId(e.baseId)]
        val found = rows.map(::mine)
        // The server may have numbered everything again: a chapter read here is then the one with its title, if there is only one.
        val moved = if (!whole) emptyMap() else {
            val used = found.mapNotNullTo(HashSet()) { it?.baseId }
            val lost = here.filter { it.hasPlace && it.baseId !in used }.groupBy { OnlineLogic.titleKey(it.title) }
            if (lost.isEmpty()) emptyMap() else rows.filterIndexed { i, _ -> found[i] == null }.groupBy { OnlineLogic.titleKey(it.title) }
                .mapNotNull { (title, new) -> lost[title]?.singleOrNull()?.let { old -> new.singleOrNull()?.let { it.baseId to old } } }.toMap()
        }
        var last = here.maxOfOrNull { it.position } ?: -1
        val now = rows.mapIndexed { i, e ->
            val old = found[i] ?: moved[e.baseId]
            val new = chapterOf(e, if (whole) i else old?.position ?: ++last)
            if (old == null) new.copy(page = StreamLogic.toKeep(kept(e) ?: 0, atEnd = false) ?: 0, fresh = !first)
            else old.copy(
                baseId = new.baseId, position = new.position, unit = new.unit, number = new.number, title = new.title, links = new.links,
                pages = if (new.pages > 0) new.pages else old.pages, listed = true,
            )
        }
        val ids = now.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id != 0L } }
        val names = now.mapTo(HashSet()) { it.baseId }
        val rest = here.filter { if (it.id != 0L) it.id !in ids else it.baseId !in names }
        return now + if (whole) rest.filter { it.hasPlace }.map { it.copy(listed = false, fresh = false) } else rest
    }

    /**
     * [here] with what [from] knows of the same series: another copy of it, from a backup ([use]: it wins) or from before the
     * catalog was added again. What only one side read stays read. The list is the one that was whole; else both together.
     */
    fun joined(here: HeldSeries, from: HeldSeries, use: Boolean): HeldSeries {
        val a = here.series
        val b = from.series
        // Whose list says the order, and what is still there.
        val leads = a.listedAt > 0 || b.listedAt <= 0
        val byId = HashMap<String, OnlineChapter>()
        here.chapters.forEach { byId[OnlineAddress.safeId(it.baseId)] = it }
        val taken = HashSet<String>()
        var last = (if (leads) here else from).chapters.maxOfOrNull { it.position } ?: -1
        val more = ArrayList<OnlineChapter>()
        val both = HashMap<String, OnlineChapter>()
        for (c in from.chapters) {
            val id = OnlineAddress.safeId(c.baseId)
            if (!taken.add(id)) continue
            val mine = byId[id]
            val new = c.copy(id = 0, seriesId = a.id)
            if (mine != null) both[id] = place(mine, c, use).let { if (leads) it else it.copy(position = c.position, listed = c.listed) }
            else if (!leads) more += new
            else if (a.listedAt <= 0) more += new.copy(position = ++last)
            // (The whole list here says it has gone from the catalog.)
            else if (c.hasPlace) more += new.copy(position = ++last, listed = false, fresh = false)
        }
        val chapters = here.chapters.map { both[OnlineAddress.safeId(it.baseId)] ?: if (leads) it else it.copy(position = ++last) } + more
        val rtl = if (use) b.rtl ?: a.rtl else a.rtl ?: b.rtl
        return HeldSeries(
            a.copy(
                listRef = a.listRef ?: b.listRef,
                author = a.author ?: b.author,
                genres = a.genres ?: b.genres,
                lookupState = a.lookupState ?: b.lookupState,
                rtl = rtl,
                addedAt = listOf(a.addedAt, b.addedAt).filter { it > 0 }.minOrNull() ?: a.addedAt,
                lastReadAt = maxOf(a.lastReadAt, b.lastReadAt),
                listedAt = if (leads) a.listedAt else b.listedAt,
                // Taken out here since: it stays out, unless the backup wins.
                followed = a.followed || (use && b.followed),
            ),
            chapters.sortedBy { it.position },
        )
    }

    /** The one of [rows] that is [s], of the same catalog: known by its address, or by its title if one of the two knows no more. */
    fun same(rows: List<OnlineSeries>, s: OnlineSeries): OnlineSeries? {
        val here = rows.filter { it.catalogId == s.catalogId && it.kind == s.kind }
        here.firstOrNull { it.listKey == s.listKey }?.let { return it }
        if (s.kind != OnlineSeries.SERIES) return null
        val title = OnlineAddress.titleKey(s.title)
        return here.firstOrNull { it.listKey == title } ?: if (s.listKey == title) here.singleOrNull { OnlineAddress.titleKey(it.title) == title } else null
    }

    /** [from] of a backup, for the catalog it belongs to here ([catalogFor]); none is set up: it waits, with its own. */
    fun restored(from: HeldSeries, catalogs: Map<String, String?>): HeldSeries {
        val id = catalogFor(from.series.catalogId, from.series.server, catalogs) ?: from.series.catalogId
        return from.copy(series = from.series.copy(catalogId = id))
    }

    /** The place of one chapter known twice. */
    private fun place(a: OnlineChapter, b: OnlineChapter, use: Boolean): OnlineChapter {
        val takes = b.hasPlace && (use || !a.hasPlace)
        return a.copy(
            page = if (takes) b.page else a.page,
            openedAt = if (takes) b.openedAt else a.openedAt,
            readAt = if (takes) b.readAt ?: a.readAt else a.readAt,
            pages = if (a.pages > 0) a.pages else b.pages,
            links = a.links ?: b.links,
            fresh = a.fresh && !b.hasPlace,
        )
    }

    /** The single book [book] turns out to be a chapter of [series], which now has its place. */
    fun absorbed(series: List<OnlineChapter>, book: List<OnlineChapter>): List<OnlineChapter> {
        val by = book.associateBy { it.baseId }
        return series.map { c -> by[c.baseId]?.let { place(c, it, use = false) } ?: c }
    }

    /**
     * The catalog, of [catalogs] (id -> [server]), that a series kept for the catalog [id] at [server] belongs to: the same one,
     * else the only one at its address. Null: none is set up.
     */
    fun catalogFor(id: String, server: String, catalogs: Map<String, String?>): String? =
        id.takeIf { it in catalogs } ?: if (server.isEmpty()) null else catalogs.filterValues { it == server }.keys.singleOrNull()

    /**
     * A backup has no address but the known forms, no picture's address, and only a print of an id that is one. Without the
     * chapters' addresses the list has to come again: of its date, only whether it was whole is kept.
     */
    fun forBackup(held: HeldSeries): HeldSeries = HeldSeries(
        held.series.copy(
            id = 0, listRef = held.series.listRef?.takeIf(OnlineAddress::isRelative), coverUrl = null, coverPath = null,
            listedAt = held.series.listedAt.coerceIn(0, 1),
        ),
        held.chapters.map { it.copy(id = 0, seriesId = 0, baseId = OnlineAddress.safeId(it.baseId), links = null) },
    )

    /** More than any series has; a list longer than this is cut. */
    const val MAX_CHAPTERS = 5000

    /** The lists of the followed series are asked for again after this long, when the library shows. */
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * The series of [all] whose list is to be asked for now: not since a day, the oldest first. [catalogs]: those set up.
     * (A clock set back counts as due.)
     */
    fun due(all: List<OnlineSeries>, catalogs: Set<String>, triedAt: Map<Long, Long>, now: Long): List<OnlineSeries> = all.filter { s ->
        val at = maxOf(s.listedAt, triedAt[s.id] ?: 0L)
        s.followed && s.kind == OnlineSeries.SERIES && s.catalogId in catalogs && (at > now || now - at >= DAY_MS)
    }.sortedBy { it.listedAt }
}
