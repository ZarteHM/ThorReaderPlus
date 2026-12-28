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
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.StreamLogic

/** The list a chapter was found in, when it is the one of a series. [whole]: all of it is here. [said]: what the list calls itself. */
internal data class StreamList(val url: String, val title: String, val whole: Boolean, val said: String? = null)

/** A chapter as the catalog has it now. [names]: what it calls its series, as far as that is known. */
internal class SeenChapter(val entry: Opds.Entry, val names: List<String>) {
    /** [place]: where it was found. */
    constructor(e: Opds.Entry, place: StreamPlace) :
        this(e, listOfNotNull(place.list?.title, place.list?.said, place.series, StreamLogic.seriesOf(e, null)))
}

/** What following something changes. [before]: the row that becomes [after], or null: a new one. */
internal class Followed(
    val before: HeldSeries?,
    val after: HeldSeries,
    /** Another series that had its number, as it was and as it is now. To write first. */
    val apart: Pair<HeldSeries, HeldSeries>? = null,
    /** Single books that are chapters of [after] now: their places are in it. */
    val absorbed: List<HeldSeries> = emptyList(),
)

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

    /** What "Add to library" follows for [item] of a catalog. */
    fun targetOf(item: OnlineIndex.Item): FollowTarget {
        val e = item.entry
        val url = e.navigation?.href
        return if (item.kind == OnlineLogic.Kind.SERIES && url != null) series(url, e.title, item.catalog.url, e.authors.firstOrNull(), e.thumbnail)
        else target(e, null, null, item.catalog.url)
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

    // ---- the same one, or another with its number ----

    /** What every series has: "[Group] Vol. 2 Chapter 5", "Prologue". It says nothing of which series it is. */
    private val COMMON = Regex(
        """\[[^\]]*\]|(?<!\p{L})(chapters?|chapitres?|cap[ií]tulos?|cap|kapitel|folge|band|глава|том|chap|ch|c|episodes?|épisodes?|ep|volumes?|vol|v|tomes?|t|books?|livres?|seasons?|saisons?|parts?|parties?|pt|""" +
            """prologue|epilogue|épilogue|one[- ]?shot|extras?|specials?|spécial|bonus|omake|afterword|foreword|interlude|side story|the|end|fin|final)(?!\p{L})|[第話话巻卷章回화권편]""",
    )

    fun isCommon(title: String): Boolean = OnlineLogic.titleKey(title).replace(COMMON, " ").count { it.isLetter() } < 3

    private fun sameTitle(a: String, b: String) = OnlineLogic.titleKey(a) == OnlineLogic.titleKey(b)

    /** One chapter under two titles: the same but for the case, or the same number. */
    fun sameChapter(a: String, b: String): Boolean = sameTitle(a, b) || OnlineLogic.numberOf(a).let { it != null && it == OnlineLogic.numberOf(b) }

    /** (Suwayomi: "Naruto | Chapter 3 | Details".) */
    private fun nameKey(name: String?): String = OnlineLogic.compact(Opds.cleanTitle(name.orEmpty().substringBefore(" | ")))

    /** Is one of [names] the name of [s] in its catalog? */
    fun isNamed(s: OnlineSeries, names: List<String>): Boolean {
        val mine = setOf(nameKey(s.title), nameKey(s.feedTitle)) - ""
        return names.any { nameKey(it) in mine }
    }

    /** [GONE], as often as needed: the id of a chapter whose own has been given to another. */
    private fun goneId(id: String, used: Set<String>): String {
        var out = GONE + id
        while (out in used) out = GONE + out
        return out
    }

    private fun wasId(id: String): String {
        var out = id
        while (out.startsWith(GONE)) out = out.removePrefix(GONE)
        return out
    }

    /**
     * Is what the catalog has at the place of [here] still the same series? A server set up again numbers from 1 again, and a place
     * must never go to another series. [names]: what the catalog calls it (never a name of ours); [list]: ids and titles of its chapters.
     * Another name needs chapters known by more than "Chapter 5".
     */
    fun isSame(here: HeldSeries, names: List<String>, list: List<Pair<String, String>>): Boolean {
        val titles = HashMap<String, String>()
        list.forEach { (id, title) -> titles[OnlineAddress.safeId(id)] = title }
        val both = here.chapters.mapNotNull { c -> titles[OnlineAddress.safeId(c.baseId)]?.let { c.title to it } }
        if (here.series.kind == OnlineSeries.BOOK) return both.any { (a, b) -> sameTitle(a, b) }
        if (isNamed(here.series, names)) return true
        val same = both.filter { (a, b) -> sameTitle(a, b) }
        val most = same.size * 2 >= both.size
        return if (names.any { nameKey(it).isNotEmpty() }) most && same.any { !isCommon(it.first) }
        else (most && same.isNotEmpty()) || here.chapters.none { it.hasPlace }
    }

    private fun titles(list: List<Opds.Entry>) = list.map { it.baseId to it.title }

    /** Is [c] of [s] the chapter [seen]? */
    private fun isIt(s: OnlineSeries, c: OnlineChapter, seen: SeenChapter): Boolean {
        val id = seen.entry.baseId
        if (c.baseId != id && c.baseId != OnlineAddress.safeId(id)) return false
        val same = sameTitle(c.title, seen.entry.title)
        if (s.kind == OnlineSeries.BOOK) return same
        if (isNamed(s, seen.names)) return sameChapter(c.title, seen.entry.title)
        return same && !isCommon(c.title)
    }

    /** Which of [rows] (chapters with its id, each with its series) is [seen]; null: none for sure. A series' rather than a single book. */
    fun find(rows: List<Pair<OnlineSeries, OnlineChapter>>, seen: SeenChapter): Pair<OnlineSeries, OnlineChapter>? =
        rows.filter { (s, c) -> isIt(s, c, seen) }.maxWithOrNull(compareBy({ it.first.kind == OnlineSeries.SERIES }, { it.first.followed }))

    /** Another series has the number of [held] now: it keeps its places under its title, until it is found again. */
    fun apart(held: HeldSeries): HeldSeries {
        val used = held.chapters.mapTo(HashSet()) { it.baseId }
        return HeldSeries(
            held.series.copy(listKey = apartKey(held.series), listRef = null, changed = true),
            held.chapters.map { if (it.baseId.startsWith(GONE)) it.copy(links = null) else it.copy(baseId = goneId(it.baseId, used), links = null) },
        )
    }

    fun apartKey(s: OnlineSeries): String =
        if (s.kind == OnlineSeries.BOOK) "b:" + OnlineAddress.safeId(GONE + OnlineLogic.titleKey(s.title)) else OnlineAddress.titleKey(s.title)

    // ---- followed ----

    /**
     * [target] is read ([opened]: that chapter, its first page is on screen) or added. [rows]: what is known of its list, all of it if
     * [whole]; [listed]: they are one ([opened] alone isn't). [asked]: by "Read" or "Add", see [FollowStore.opened]. [here]: the rows of
     * this catalog it may be; [keys]: all the [OnlineSeries.listKey] in use there. [books]: its single books. [new]: a row for it,
     * [fill]: what the catalog says of it, put in a row. Null: nothing changes.
     */
    fun follow(
        target: FollowTarget, rows: List<Opds.Entry>, whole: Boolean, names: List<String>, opened: Opds.Entry?, listed: Boolean, asked: Boolean, now: Long,
        here: List<HeldSeries>, keys: Set<String>, books: List<HeldSeries>, kept: (Opds.Entry) -> Int?, new: () -> OnlineSeries, fill: (OnlineSeries) -> OnlineSeries,
    ): Followed? {
        // A chapter read from the library, or found elsewhere in the catalog (its newest, a search): of the series that has it.
        val seen = opened?.takeIf { !listed }?.let { SeenChapter(it, names) }
        val holding = seen?.let { find(here.filter { h -> h.series.kind == OnlineSeries.SERIES }.flatMap { h -> h.chapters.map { h.series to it } }, it) }
            ?.let { (s, _) -> here.first { it.series.id == s.id } }
        val known = here.firstOrNull { it.series.listKey == target.listKey && it.series.kind == target.kind }
        val titled = if (target.kind != OnlineSeries.SERIES) null else here.firstOrNull { it.series.listKey == OnlineAddress.titleKey(target.title) }
        val all = titles(rows)
        var apart: Pair<HeldSeries, HeldSeries>? = null
        val row = when {
            holding != null -> holding
            known != null && isSame(known, names, all) -> known
            else -> {
                if (known != null) {
                    // Its number is another series' now.
                    if (!asked || apartKey(known.series) in keys) return null
                    apart = known to apart(known)
                }
                titled?.takeIf { it !== known && isSame(it, names, all) }
            }
        }
        if (row != null && !row.series.followed && !asked) return null
        // A series that knew no list takes the one it is given; the rows of another list are never put in it.
        val own = row == null || row.series.listKey == target.listKey || row.series.listKey == OnlineAddress.titleKey(target.title)
        val list = if (own) rows else listOfNotNull(opened)
        val base = row?.series ?: new()
        val learnt = own && target.listRef != null && target.kind == base.kind && here.none { it.series.id != base.id && it !== known && it.series.listKey == target.listKey } &&
            (known == null || known === row || apart != null)
        val taken = apart?.first?.chapters.orEmpty().mapTo(HashSet()) { it.baseId }
        var chapters = listed(row?.chapters.orEmpty(), list, whole && own, first = base.listedAt <= 0) { e -> if (e.baseId in taken) null else kept(e) }
        val singles = if (base.kind != OnlineSeries.SERIES) emptyList() else books.filter { b ->
            // Read one by one before their series was known: they are its chapters now.
            b.chapters.isNotEmpty() && b.chapters.all { one -> chapters.any { it.baseId == one.baseId && sameChapter(it.title, one.title) } }
        }
        singles.forEach { chapters = absorbed(chapters, it.chapters) }
        // Just added: nothing of it is new.
        if (row?.series?.followed != true) chapters = chapters.map { it.copy(fresh = false) }
        if (opened != null) chapters = chapters.map { if (it.baseId == opened.baseId) it.copy(openedAt = now, fresh = false, pages = maxOf(it.pages, pagesOf(opened))) else it }
        val after = fill(base).copy(
            listKey = if (learnt) target.listKey else base.listKey, listRef = if (learnt) target.listRef else base.listRef,
            title = if (learnt && listed) target.title else base.title, // (it may have been renamed there)
            coverUrl = target.coverUrl ?: base.coverUrl,
            addedAt = if (row?.series?.followed == false) now else base.addedAt,
            listedAt = if (whole && own) now else base.listedAt,
            lastReadAt = if (opened != null) now else base.lastReadAt,
            followed = true,
            // (Read by a chapter that has its own id still: its list isn't back for that.)
            changed = if (row === known || learnt) false else base.changed,
        )
        return Followed(row, HeldSeries(after, chapters), apart, singles)
    }

    /**
     * The list [rows] of the series [target] came. [said]: what it calls itself (not [FollowTarget.title], which may be ours). The row of
     * [here] that takes it, as it was and as it is; null: none, or it isn't the same series any more, and nothing is written.
     */
    fun listCame(target: FollowTarget, rows: List<Opds.Entry>, whole: Boolean, said: String?, now: Long, here: List<HeldSeries>, kept: (Opds.Entry) -> Int?): Pair<HeldSeries, HeldSeries>? {
        val names = listOfNotNull(said)
        val row = (here.firstOrNull { it.series.listKey == target.listKey } ?: here.firstOrNull { it.series.listKey == OnlineAddress.titleKey(target.title) })
            ?.takeIf { it.series.kind == OnlineSeries.SERIES && (isFirst(it, target, rows) || isSame(it, names, titles(rows))) } ?: return null
        val chapters = listed(row.chapters, rows, whole, first = row.series.listedAt <= 0, kept)
        if (chapters === row.chapters) return null
        return row to HeldSeries(
            row.series.copy(
                listKey = target.listKey, listRef = target.listRef, title = target.title, feedTitle = said ?: row.series.feedTitle,
                coverUrl = target.coverUrl ?: row.series.coverUrl, listedAt = if (whole) now else row.series.listedAt,
                changed = false,
            ),
            chapters,
        )
    }

    /**
     * [rows] is the first list ever seen of [held], known by its number: there is no other name to compare with, and many lists don't
     * call themselves what the catalog does. Only chapters known under the same ids and by other numbers say it is another series.
     */
    private fun isFirst(held: HeldSeries, target: FollowTarget, rows: List<Opds.Entry>): Boolean {
        val s = held.series
        if (s.listKey != target.listKey || s.feedTitle != null || s.listedAt > 0) return false
        val titles = rows.associate { OnlineAddress.safeId(it.baseId) to it.title }
        val both = held.chapters.mapNotNull { c -> titles[OnlineAddress.safeId(c.baseId)]?.let { c.title to it } }
        return both.count { (a, b) -> sameChapter(a, b) } * 2 >= both.size
    }

    /** [listCame] took nothing: the one of [here] whose number is another series' now, marked so; null: none, or it was already. */
    fun changed(target: FollowTarget, rows: List<Opds.Entry>, said: String?, here: List<HeldSeries>): OnlineSeries? {
        if (rows.none(::isChapter)) return null
        val row = here.firstOrNull { it.series.listKey == target.listKey && it.series.kind == OnlineSeries.SERIES } ?: return null
        if (row.series.changed || isFirst(row, target, rows) || isSame(row, listOfNotNull(said), titles(rows))) return null
        return row.series.copy(changed = true)
    }

    /** [c] left at [page]; [atEnd]: it is read, and starts again from its first page. */
    fun left(c: OnlineChapter, page: Int, atEnd: Boolean, now: Long): OnlineChapter = c.copy(
        page = if (atEnd) 0 else page.coerceIn(0, Catalogs.MAX_PAGES), openedAt = now, fresh = false, readAt = if (atEnd) c.readAt ?: now else c.readAt,
    )

    /**
     * Is [book], saved under the id of [c] of [s], really its file? The id may have been another's. [source]: the series it was
     * downloaded from ([Catalogs.sourceOf]).
     */
    fun isFile(s: OnlineSeries, c: OnlineChapter, book: Book, source: String?): Boolean {
        val n = OnlineLogic.unitOfBook(book)
        val place = c.place
        if (n != null && place != null && n.first == place.first && n.second != place.second) return false
        if (s.kind == OnlineSeries.BOOK) {
            val title = OnlineLogic.compact(Opds.cleanTitle(c.title))
            return title.isNotEmpty() && (title in OnlineLogic.compact(book.fileName.substringBeforeLast('.')) || title == OnlineLogic.compact(book.title))
        }
        return seriesKey(book.series) == s.seriesKey || isNamed(s, listOfNotNull(book.series)) || source?.substringAfter('|')?.let { isNamed(s, listOf(it)) } == true
    }

    /** Can [c] of [s] be read when its file isn't there? In the library, and its catalog ([catalogs]: those set up) can send its pages, as far as is known. */
    fun isInstead(s: OnlineSeries, c: OnlineChapter, catalogs: Set<String>): Boolean =
        s.followed && !s.changed && c.listed && s.catalogId in catalogs && (c.links == null || StreamLogic.readable(OnlineChapters.entryOf(c, null)))

    /** What the file [book] gives back to its chapters [rows] as it goes: those that change. */
    fun fileGone(book: Book, rows: List<OnlineChapter>): List<OnlineChapter> =
        rows.mapNotNull { c -> SeriesLines.fromFile(book, c).takeIf { it != c } }

    /** The series of the catalog [id] called [title] there get the name [series]: their ids, and the shelves' keys left without anything. */
    fun renamed(all: List<OnlineSeries>, id: String, title: String, series: String, library: Set<String>): Pair<List<Long>, Set<String>> {
        val key = seriesKey(series) ?: return emptyList<Long>() to emptySet()
        val name = nameKey(title)
        val rows = all.filter { it.catalogId == id && it.kind == OnlineSeries.SERIES && nameKey(it.title) == name }
        val ids = rows.mapTo(HashSet()) { it.id }
        val left = all.filter { it.id !in ids }.mapTo(HashSet()) { it.seriesKey } + library
        return rows.map { it.id } to (rows.mapTo(HashSet()) { it.seriesKey } - left - key)
    }

    /**
     * How many entries leave the library with the catalog [id], of [all] the series known: not those with files ([files]: the series of
     * the library's books; [here]: a single book has its file) nor those another catalog has too.
     */
    fun leaving(all: List<OnlineSeries>, id: String, files: Set<String>, here: (OnlineSeries) -> Boolean): Int {
        val (gone, others) = all.filter { it.followed }.partition { it.catalogId == id }
        val left = files + others.map { it.seriesKey }
        return gone.filter { it.seriesKey !in left && !(it.kind == OnlineSeries.BOOK && here(it)) }.distinctBy { it.seriesKey }.size
    }

    // ---- its list ----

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
        val found = paired(here, rows.map { it.baseId to it.title }, whole)
        val ids = here.mapTo(HashSet()) { it.baseId }
        var last = here.maxOfOrNull { it.position } ?: -1
        val now = rows.mapIndexed { i, e ->
            val old = found[i]?.let { here[it] }
            val new = chapterOf(e, if (whole) i else old?.position ?: ++last)
            // (An id that was another chapter's: the page kept with it isn't this one's.)
            if (old == null) new.copy(page = if (e.baseId in ids) 0 else StreamLogic.toKeep(kept(e) ?: 0, atEnd = false) ?: 0, fresh = !first)
            else old.copy(
                baseId = new.baseId, position = new.position, unit = new.unit, number = new.number, title = new.title, links = new.links,
                pages = if (new.pages > 0) new.pages else old.pages, listed = true,
            )
        }
        val used = now.mapTo(HashSet()) { it.baseId }
        val prints = now.mapTo(HashSet()) { OnlineAddress.safeId(it.baseId) }
        val at = found.filterNotNullTo(HashSet())
        val rest = here.filterIndexed { i, c -> i !in at && (!whole || c.hasPlace) }.map { c ->
            val own = if (OnlineAddress.safeId(c.baseId) !in prints && used.add(c.baseId)) c else c.copy(baseId = goneId(c.baseId, used + ids).also(used::add), links = null)
            if (whole) own.copy(listed = false, fresh = false) else own
        }
        return now + rest
    }

    /**
     * Which chapter of [here] (its index) each of [rows] (id and title) is. The server may have numbered everything again, or some of
     * it: a title goes before an id. The same id and another number: another chapter. [whole]: [rows] are all there are, so one
     * whose id has gone is the one with its title, if there is only one.
     */
    private fun paired(here: List<OnlineChapter>, rows: List<Pair<String, String>>, whole: Boolean): List<Int?> {
        val out = arrayOfNulls<Int>(rows.size)
        val byId = HashMap<String, Int>()
        here.forEachIndexed { i, c -> if (c.baseId.startsWith(GONE)) byId.putIfAbsent(OnlineAddress.safeId(wasId(c.baseId)), i) }
        here.forEachIndexed { i, c -> if (!c.baseId.startsWith(GONE)) byId[OnlineAddress.safeId(c.baseId)] = i }
        val keys = here.map { OnlineLogic.titleKey(it.title) }
        val titles = rows.map { OnlineLogic.titleKey(it.second) }
        val owner = rows.map { byId[OnlineAddress.safeId(it.first)] }
        val used = HashSet<Int>()
        rows.indices.forEach { r -> owner[r]?.takeIf { keys[it] == titles[r] && used.add(it) }?.let { out[r] = it } }
        // By title. (Of a part of the list, only one whose id another row has: it may just be further on.)
        val moved = if (whole) null else rows.indices.filter { out[it] == null }.mapNotNullTo(HashSet()) { owner[it] }
        val lost = here.indices.filter { it !in used && (moved == null || it in moved) }.groupBy { keys[it] }
        if (lost.isNotEmpty()) rows.indices.filter { out[it] == null }.groupBy { titles[it] }.forEach { (t, new) ->
            val old = lost[t]?.singleOrNull() ?: return@forEach
            new.singleOrNull()?.let { r -> if (used.add(old)) out[r] = old }
        }
        // Another title for the same one, unless its old title is elsewhere.
        val there = titles.toHashSet()
        rows.indices.forEach { r ->
            val old = owner[r]?.takeIf { out[r] == null && it !in used && keys[it] !in there && !here[it].baseId.startsWith(GONE) } ?: return@forEach
            val a = OnlineLogic.numberOf(here[old].title)
            val b = OnlineLogic.numberOf(rows[r].second)
            if ((a == null || b == null || a == b) && used.add(old)) out[r] = old
        }
        return out.toList()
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
        val theirs = from.chapters.distinctBy { OnlineAddress.safeId(it.baseId) }
        val pairs = paired(here.chapters, theirs.map { it.baseId to it.title }, whole = true)
        var last = (if (leads) here.chapters else theirs).maxOfOrNull { it.position } ?: -1
        val both = arrayOfNulls<OnlineChapter>(here.chapters.size)
        val used = here.chapters.mapTo(HashSet()) { it.baseId }
        val prints = here.chapters.mapTo(HashSet()) { OnlineAddress.safeId(it.baseId) }
        val more = ArrayList<OnlineChapter>()
        theirs.forEachIndexed { i, c ->
            val mine = pairs[i]
            if (mine != null) {
                both[mine] = place(here.chapters[mine], c, use).let { if (leads) it else it.copy(position = c.position, listed = c.listed) }
                return@forEachIndexed
            }
            if (leads && a.listedAt > 0 && !c.hasPlace) return@forEachIndexed
            val clash = c.baseId in used || OnlineAddress.safeId(c.baseId) in prints
            val new = c.copy(id = 0, seriesId = a.id, baseId = if (clash) goneId(c.baseId, used) else c.baseId, links = if (clash) null else c.links)
            used += new.baseId
            more += when {
                !leads -> new
                a.listedAt <= 0 -> new.copy(position = ++last)
                // (The whole list here says it has gone from the catalog.)
                else -> new.copy(position = ++last, listed = false, fresh = false)
            }
        }
        val chapters = here.chapters.mapIndexed { i, c -> both[i] ?: if (leads) c else c.copy(position = ++last) } + more
        return HeldSeries(
            a.copy(
                listRef = a.listRef ?: b.listRef,
                author = a.author ?: b.author,
                genres = a.genres ?: b.genres,
                lookupState = a.lookupState ?: b.lookupState,
                feedTitle = a.feedTitle ?: b.feedTitle,
                rtl = if (use) b.rtl ?: a.rtl else a.rtl ?: b.rtl,
                addedAt = listOf(a.addedAt, b.addedAt).filter { it > 0 }.minOrNull() ?: a.addedAt,
                lastReadAt = maxOf(a.lastReadAt, b.lastReadAt),
                listedAt = if (leads) a.listedAt else b.listedAt,
                // Taken out here since: it stays out, unless the backup wins.
                followed = a.followed || (use && b.followed),
            ),
            chapters.sortedBy { it.position },
        )
    }

    /**
     * [from] (a backup's, or one that waited for its catalog) among the series [here] of its catalog: the row it becomes one with (null:
     * none), and what is written. A series there with its number but not its name is another one: [from] then goes by its title.
     */
    fun arrived(here: List<HeldSeries>, from: HeldSeries, use: Boolean): Pair<HeldSeries?, HeldSeries> {
        match(here, from)?.let { return it to joined(it, from, use) }
        if (here.none { it.series.listKey == from.series.listKey }) return null to from
        val other = apart(from)
        val row = here.firstOrNull { it.series.listKey == other.series.listKey } ?: return null to other
        return row to joined(row, other, use)
    }

    private fun match(here: List<HeldSeries>, from: HeldSeries): HeldSeries? {
        val s = from.series
        val rows = here.filter { it.series.kind == s.kind }
        val titles = from.chapters.map { it.baseId to it.title }
        val names = listOfNotNull(s.title, s.feedTitle)
        rows.firstOrNull { it.series.listKey == s.listKey }?.let { return it.takeIf { isSame(it, names, titles) || (it.chapters.isEmpty() && isNamed(it.series, names)) } }
        if (s.kind != OnlineSeries.SERIES) return null
        val title = OnlineAddress.titleKey(s.title)
        return rows.firstOrNull { it.series.listKey == title }
            ?: if (s.listKey == title) rows.singleOrNull { OnlineAddress.titleKey(it.series.title) == title } else null
    }

    /** [from] of a backup, for the catalog it belongs to here ([catalogFor]); none is set up: it waits, with its own. */
    fun restored(from: HeldSeries, catalogs: Map<String, String?>): HeldSeries {
        val id = catalogFor(from.series.catalogId, from.series.server, catalogs) ?: from.series.catalogId
        return from.copy(series = from.series.copy(catalogId = id))
    }

    /** Can [s] be the same as, or in the way of, [from] ([arrived])? So that only those have to be read. */
    fun near(s: OnlineSeries, from: OnlineSeries): Boolean =
        s.listKey == from.listKey || s.listKey == apartKey(from) || (s.kind == from.kind && OnlineAddress.titleKey(s.title) == OnlineAddress.titleKey(from.title))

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

    /** Before an id that is another chapter's now. */
    private const val GONE = "gone:"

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
