package dev.thorreader.app

import dev.thorreader.app.assertEquals
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.opds.Catalog
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.opds.FollowStore
import dev.thorreader.app.opds.OnlineIndex
import dev.thorreader.app.opds.StreamNext
import dev.thorreader.app.ui.FollowedAction
import dev.thorreader.app.ui.FollowedEntry
import dev.thorreader.app.ui.FollowedRow
import dev.thorreader.app.ui.FollowedShelf
import dev.thorreader.app.ui.FollowedTexts
import dev.thorreader.app.ui.GetState
import dev.thorreader.app.ui.LibraryFilter
import dev.thorreader.app.ui.LibraryQuery
import dev.thorreader.app.ui.NextLine
import dev.thorreader.app.ui.NextPanel
import dev.thorreader.app.ui.NextUp
import dev.thorreader.app.ui.NextVolume
import dev.thorreader.app.ui.OnlineRead
import dev.thorreader.app.ui.SeriesPage
import dev.thorreader.app.ui.ShelfContent
import dev.thorreader.app.ui.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T37: "Read" beside "Download", and what comes next in a series of the library. */
class ReadFromCatalogTest {
    private val name = "Paper Harbour"
    private val series = OnlineSeries(
        id = 1, catalogId = "k", server = "http://nas:1", catalogName = "NAS", kind = OnlineSeries.SERIES, listKey = "series/7", title = name,
        series = name, seriesKey = seriesKey(name)!!, type = "Manga", addedAt = 5,
    )

    private fun ch(id: Long, title: String) = OnlineChapter(
        id = id, seriesId = 1, baseId = "c$id", position = id.toInt(), title = title, pages = 20, links = OnlineChapters.linksOf(row("c$id", title, pages)),
        unit = OnlineLogic.numberOf(title)?.first?.name, number = OnlineLogic.numberOf(title)?.second,
    )

    private fun file(id: Long, title: String, of: String? = name) = Book(
        id = id, uri = "u$id", fileName = "$title.cbz", format = "CBZ", sizeBytes = 1, title = title, series = of, pageCount = 20, isManga = true,
    )

    private fun entry(rows: List<OnlineChapter>, files: List<Book>): FollowedEntry =
        FollowedShelf.entries(listOf(series), rows, files) { _, c, f, m -> SeriesLines.view(SeriesLines.of(f, c) { null }, m) }.single()

    private val catalog = Catalog("k", "NAS", "http://nas:1/opds/v1.2/catalog", null, null)
    private fun link(rel: String, type: String, pages: Int? = null) = Opds.Link("http://nas:1/$rel", rel, type, null, pages)
    private val pages = link("http://vaemendis.net/opds-pse/stream", "image/jpeg", 20)
    private val cbz = link("http://opds-spec.org/acquisition", "application/vnd.comicbook+zip")
    private val epub = link("http://opds-spec.org/acquisition", "application/epub+zip")
    private fun row(id: String, title: String, vararg links: Opds.Link) = Opds.Entry(id, title, emptyList(), null, links.toList())
    private fun get(n: Int, vararg links: Opds.Link) =
        SeriesPage.Get("k|v$n", row("v$n", "Vol. $n", *links), "v$n", before = false, spot = SeriesPage.Spot(SeriesPage.Sort.VOLUME, n.toFloat()))

    // ---- a file of a followed series ----

    @Test
    fun whatCanBeReadOnlineIsNotMissingOnTheCardOfAFile() {
        val e = entry((1..5L).map { ch(it, "Chapter $it") }, listOf(file(102, "$name - Chapter 2")))
        val (own, line) = FollowedShelf.ofFile(listOf(e), 102)!!
        assertEquals(e, own)
        val row = FollowedRow.of(e.view, line)
        assertEquals("all five, none by a hole", listOf("1", "2", "3", "4", "5"), row.items.map { it.label.en })
        assertEquals(listOf(false, true, false, false, false), row.items.map { it.shown })
        assertEquals("5 · 1 on this console", row.count)
        assertNull("another book: its own row", FollowedShelf.ofFile(listOf(e), 999))
        assertNull(FollowedShelf.ofFile(null, 102))
    }

    @Test
    fun theNextOneIsTheLibrarysWhateverItIs() {
        val rows = (1..6L).map { ch(it, "Chapter $it") }
        val lines = entry(rows, listOf(file(103, "$name - Chapter 3"))).view.lines
        val after = SeriesLines.from(lines, lines[1])
        assertEquals(listOf("online:2", "book:103", "online:4", "online:5", "online:6"), after.map { it.key })
        val opds = SeriesLines.rows(after, null)
        assertEquals("a file", 103L, SeriesLines.fileOf(StreamLogic.nextOf(opds, 0)!!))
        assertEquals("then online again", "c4", StreamLogic.nextOf(opds, 1)!!.baseId)
        assertNull("the last one", StreamLogic.nextOf(opds, 4))
    }

    @Test
    fun aChapterOfAVolumeJustReadDoesntComeNext() {
        val map = MangaSeriesMap(mapOf(1 to listOf(1f, 2f), 2 to listOf(3f, 4f)), listOf(5f, 6f), null, 6, "test")
        val lines = entry((1..6L).map { ch(it, "Chapter $it") }, listOf(file(101, "$name v01"), file(102, "$name v02"))).view.lines
        val second = lines.first { (it as? SeriesLine.File)?.book?.id == 102L }
        assertEquals(listOf("book:102", "online:5", "online:6"), SeriesLines.from(lines, second, map).map { it.key })
    }

    // ---- the Online shelf ----

    @Test
    fun aCatalogsSeriesFindsItsEntry() {
        val e = entry((1..3L).map { ch(it, "Chapter $it") }, emptyList())
        fun item(url: String, c: Catalog = catalog) =
            OnlineIndex.Item(c, row("s", name, Opds.Link(url, "subsection", "application/atom+xml", null)), OnlineLogic.Kind.SERIES)
        val mine = item("http://nas:1/opds/v1.2/series/7")
        assertEquals(e, FollowedShelf.find(listOf(e), mine)?.first)
        assertNull("another number", FollowedShelf.find(listOf(e), item("http://nas:1/opds/v1.2/series/8")))
        assertNull("another catalog", FollowedShelf.find(listOf(e), item("http://nas:1/opds/v1.2/series/7", catalog.copy(id = "z"))))
        val book = OnlineIndex.Item(catalog, row("c2", "Chapter 2", pages), OnlineLogic.Kind.BOOK)
        assertEquals("online:2", FollowedShelf.find(listOf(e), book)?.second?.key)
        assertEquals(setOf("k|s", "k|c2"), FollowedShelf.keysOf(listOf(e), listOf(mine, book, book.copy(entry = row("c9", "Chapter 9", pages)))))
        val moved = entry((1..3L).map { ch(it, "Chapter $it") }, emptyList()).let { FollowedEntry(it.key, listOf(series.copy(changed = true)), it.view, it.book) }
        assertNull("another series has its number now", FollowedShelf.find(listOf(moved), mine))
    }

    @Test
    fun theCardsReadButton() {
        val lines = entry((1..3L).map { ch(it, "Chapter $it") }, listOf(file(102, "$name - Chapter 2"))).view.lines
        val new = OnlineRead.new(lines[0], opening = false, offline = false)
        assertEquals("Read Ch. 1", new.label)
        assertTrue("not in the library: it can be added", new.add && new.enabled)
        assertFalse(OnlineRead.new(lines[0], opening = false, offline = true).enabled)
        assertTrue("a file needs no network", OnlineRead.new(lines[1], opening = false, offline = true).enabled)
        assertEquals("Opening…", OnlineRead.new(lines[0], opening = true, offline = false).label)
        val there = OnlineRead.followed(FollowedAction(lines[0], ui(R.string.continue_reading), true), opening = false)!!
        assertFalse(there.add)
        assertNull("its list isn't here yet", OnlineRead.followed(null, opening = false))
        assertEquals("Read", OnlineRead.book(opening = false, offline = false).label)
    }

    @Test
    fun onlyWhatComesPageByPageCanBeRead() {
        assertTrue(StreamLogic.readable(row("a", "A", cbz, pages)))
        assertFalse(StreamLogic.readable(row("a", "A", cbz)))
        assertFalse(StreamLogic.readable(row("a", "A", epub)))
        val suwayomi = row("urn:suwayomi:chapter:4", "Chapter 4", Opds.Link("http://nas:1/api/opds/v1/chapter/4", "subsection", "application/atom+xml;profile=opds-catalog", null))
        assertTrue("taken for granted", StreamLogic.readable(suwayomi))
    }

    // ---- beside "Download" ----

    @Test
    fun readBesideDownload() {
        fun line(gets: List<SeriesPage.Get>, offline: Boolean = false) =
            NextLine.of("NAS", NextUp(gets, false, emptySet()), GetState.of(gets, { null }, { false }, { null }), failed = false, offline = offline, seen = false)!!
        assertEquals("Read", line(listOf(get(3, cbz, pages))).read)
        val many = line(listOf(get(3, cbz, pages), get(4, cbz, pages)))
        assertEquals("Read Vol. 3", many.read)
        assertEquals("Download 2", many.button)
        assertTrue(many.reads)
        assertFalse(line(listOf(get(3, cbz, pages)), offline = true).reads)
        assertNull(line(listOf(get(3, epub))).read)
    }

    // ---- the panel after the last page ----

    private fun panel(g: SeriesPage.Get, progress: Float? = null, failed: UiText? = null, offline: Boolean = false, open: StreamNext = StreamNext.Offered, owned: Book? = null) =
        NextPanel.of(
            NextVolume(owned?.let { NextVolume.Owned(it, ui(R.string.number_volume, "5")) }, NextVolume.Got(g, NextVolume.labelOf(g)), null), "NAS",
            GetState.of(listOf(g), { progress }, { false }, { failed }), offline, seen = progress != null, open = open,
        )!!

    @Test
    fun theLastPageOffersToReadAndToDownload() {
        val p = panel(get(3, cbz, pages), owned = file(9, "$name v05"))
        assertEquals("Read", p.main)
        assertEquals(NextPanel.Act.STREAM, p.act)
        assertEquals("Download", p.download)
        assertTrue(p.downloads)
        assertEquals("the one past it stays", "Read Vol. 5", p.other!!.en)
        assertEquals("On NAS", p.status)
        val gap = NextPanel.of(
            NextVolume(null, NextVolume.Got(get(3, cbz, pages), ui(R.string.number_volume, "3")), NextVolume.Missing(SeriesPage.Sort.VOLUME, listOf(3f))), "NAS",
            GetState.of(listOf(get(3, cbz, pages)), { null }, { false }, { null }), offline = false, seen = false,
        )!!
        assertEquals("it can be read: nothing is missing", "Next in series", gap.title.en)
        assertEquals("On NAS", gap.status)
        val only = panel(get(3, epub))
        assertEquals("no pages: as before", "Download", only.main!!.en)
        assertEquals(NextPanel.Act.DOWNLOAD, only.act)
        assertNull(only.download)
    }

    @Test
    fun readingAndDownloadingDontWaitForEachOther() {
        val g = get(3, cbz, pages)
        val coming = panel(g, progress = 0.42f)
        assertEquals("42%", coming.status)
        assertEquals("Read", coming.main)
        assertEquals("Downloading…", coming.download)
        assertFalse(coming.downloads)
        val broken = panel(g, failed = ui(R.string.download_failed))
        assertEquals("Try again", broken.download)
        assertEquals("Read", broken.main)
        assertTrue(broken.warning)
        val opening = panel(g, open = StreamNext.Opening)
        assertEquals("Opening…", opening.main)
        assertEquals("one press opens one", NextPanel.Act.NONE, opening.act)
        val failed = panel(g, open = StreamNext.Failed(ui(R.string.cant_be_reached)))
        assertEquals("Try again", failed.main)
        assertEquals(NextPanel.Act.STREAM, failed.act)
        val off = panel(g, offline = true)
        assertTrue(off.offline)
        assertFalse(off.downloads)
        assertEquals(NextPanel.Act.NONE, off.act)
    }

    @Test
    fun afterAChapterThatIsOnline() {
        val r = row("c4", "Chapter 4", cbz, pages)
        fun state(progress: Float? = null) = GetState.of(listOf(SeriesPage.Get("k|c4", r, "c4", false)), { progress }, { false }, { null })
        fun of(get: GetState? = state(), owned: Boolean = false, row: Opds.Entry = r, listed: Boolean = true) =
            NextPanel.ofStream(row, name, "NAS", StreamNext.Offered, offline = false, owned = owned, get = get, listed = listed)
        assertEquals("Download", of().download)
        assertTrue(of().downloads)
        assertEquals("Downloading…", of(state(0.5f)).download)
        assertEquals("50%", of(state(0.5f)).status)
        assertNull("its file is here", of(owned = true).download)
        val bare = r.copy(links = emptyList())
        assertTrue(of(row = bare).said)
        assertNull(of(row = bare).download)
        assertEquals("from a backup: its addresses come at the press", "Read", of(row = bare, listed = false).main!!.en)
    }

    // ---- where ----

    @Test
    fun aMixedSeriesIsInBothPlaces() {
        val rows = (1..3L).map { ch(it, "Chapter $it") }
        val mixed = entry(rows, listOf(file(102, "$name - Chapter 2")))
        val online = entry(rows, emptyList())
        assertEquals(setOf(Where.CONSOLE, Where.ONLINE), LibraryFilter.whereOf(mixed))
        assertEquals(setOf(Where.ONLINE), LibraryFilter.whereOf(online))
        assertEquals(setOf(Where.CONSOLE), LibraryFilter.whereOf(null))
        val books = listOf(file(102, "$name - Chapter 2"), file(200, "Small Gods of Rain v01", "Small Gods of Rain"))
        fun shown(w: Set<Where>, e: FollowedEntry = mixed) =
            ShelfContent.of(LibraryQuery(books, followed = listOf(e), filter = LibraryFilter(where = w))).items.map { it.title }.toSet()
        assertEquals(setOf(name), shown(setOf(Where.ONLINE)))
        assertEquals(setOf(name, "Small Gods of Rain v01"), shown(setOf(Where.CONSOLE)))
        assertEquals(2, shown(Where.entries.toSet()).size)
        assertEquals(1, LibraryFilter(where = setOf(Where.ONLINE)).count)
    }

    // ---- a catalog goes ----

    @Test
    fun whatLeavesWithACatalog() {
        val before = ui(R.string.catalogs_remove_detail).en
        assertEquals(before, FollowedTexts.leaves(null))
        assertEquals(before, FollowedTexts.leaves(FollowStore.Leaving(0, false)))
        assertEquals("$before 4 online series leave your library. Your places in what you read online from it are forgotten.", FollowedTexts.leaves(FollowStore.Leaving(4, true)))
        assertEquals("$before 1 online series leaves your library.", FollowedTexts.leaves(FollowStore.Leaving(1, false)))
    }

    @Test
    fun aSeriesWithFilesDoesntLeave() {
        fun s(id: Long, name: String, catalog: String = "k", followed: Boolean = true, kind: String = OnlineSeries.SERIES) =
            series.copy(id = id, title = name, series = name, seriesKey = seriesKey(name)!!, catalogId = catalog, followed = followed, kind = kind)
        val harbour = seriesKey(name)!!
        val all = listOf(s(1, name), s(2, "Small Gods of Rain"), s(3, "Taken out", followed = false), s(4, "Elsewhere", "z"))
        fun leaving(all: List<OnlineSeries>, files: Set<String> = emptySet(), here: Set<Long> = emptySet()) = FollowRules.leaving(all, "k", files) { it.id in here }
        assertEquals(2, leaving(all))
        assertEquals("it stays with its files", 1, leaving(all, setOf(harbour)))
        assertEquals("another catalog has it too", 1, leaving(all + s(5, name, "z")))
        assertEquals("two lists, one entry", 2, leaving(all + s(6, name)))
        val single = s(7, "The Lamp Diver", kind = OnlineSeries.BOOK)
        assertEquals(1, leaving(listOf(single)))
        assertEquals("a single book with its file", 0, leaving(listOf(single), here = setOf(7)))
    }

    // ---- beside the 3D book ----

    @Test
    fun whatCanBeReadOnlineIsNotMissingBesideThe3DBook() {
        val files = listOf(file(102, "$name - Chapter 2"), file(107, "$name - Chapter 7"))
        val e = entry(listOf(1, 3, 4, 6).map { ch(it.toLong(), "Chapter $it") }, files)
        val online = FollowedShelf.onlineOf(listOf(e), name)
        fun gaps(p: SeriesPage) = p.parts.filterIsInstance<SeriesPage.Gap>().map { it.range.en + ": " + it.why.en }
        val page = SeriesPage.of(name, files)!!
        assertEquals(listOf("Ch. 1: Not in your library", "Ch. 3–6: Not in your library"), gaps(page))
        val with = page.withOnline(online, null)
        assertEquals(listOf("Ch. 1: Online", "Ch. 3–4: Online", "Ch. 5: Not in your library", "Ch. 6: Online"), gaps(with))
        assertEquals("a key for each", with.parts.size, with.parts.map { it.key }.toSet().size)
        assertEquals("not followed: as before", page, page.withOnline(FollowedShelf.onlineOf(listOf(e), "Small Gods of Rain"), null))
    }

    @Test
    fun aVolumeWhoseChaptersAreOnlineIsNotMissingEither() {
        val map = MangaSeriesMap(mapOf(1 to listOf(1f, 2f), 2 to listOf(3f, 4f), 3 to listOf(5f, 6f)), emptyList(), null, 6, "test")
        val files = listOf(file(101, "$name v01"))
        val online = FollowedShelf.onlineOf(listOf(entry((3..5L).map { ch(it, "Chapter $it") }, files)), name)
        val gaps = SeriesPage.of(name, files, map)!!.withOnline(online, map).parts.filterIsInstance<SeriesPage.Gap>()
        assertEquals(listOf("Vol. 2: Online", "Vol. 3: Not in your library"), gaps.map { it.range.en + ": " + it.why.en })
    }

    @Test
    fun followedComicsHaveNoCollectionBesideThe3DBook() {
        val rows = listOf(ch(1, "Chapter 1"), ch(2, "Chapter 2"))
        val manga = entry(rows, listOf(file(101, "$name - Chapter 1")))
        assertEquals(name, FollowedShelf.beside3D(listOf(manga), name))
        val comics = entry(rows, listOf(file(101, "$name - Chapter 1").copy(isManga = false)))
        assertNull("the book alone, not an empty list", FollowedShelf.beside3D(listOf(comics), name))
        assertEquals("not followed: as before", "Small Gods of Rain", FollowedShelf.beside3D(listOf(comics), "Small Gods of Rain"))
        assertEquals("not loaded yet", name, FollowedShelf.beside3D(null, name))
    }

    // ---- from the catalog's window ----

    @Test
    fun aChapterThatOnlyNamesItselfComesUnderItsSeries() {
        val e = row("3x4", "Chapter 4", cbz, pages)
        assertTrue(Opds.isComic(cbz) && Opds.isComic(e.best!!))
        assertFalse("an EPUB says its series itself", Opds.isComic(epub))
        val b = withFileMeta(Book(uri = "u", fileName = Opds.fileName(e, e.best!!, name), format = "CBZ", sizeBytes = 1, title = "x"), ExtractedMeta())
        assertEquals("$name - Chapter 4.cbz", b.fileName)
        assertEquals(name, b.series)
        assertEquals(4f, b.seriesNumber)
        val alone = withFileMeta(b.copy(fileName = Opds.fileName(e, e.best!!), series = null, seriesNumber = null), ExtractedMeta())
        assertNull("what happened before", alone.series)
    }
}
