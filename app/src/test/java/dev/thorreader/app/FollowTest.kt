package dev.thorreader.app

import androidx.sqlite.db.SupportSQLiteDatabase
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineChapters
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.opds.StreamList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/** T37: the series read from their catalog. Their tables, addresses, lists, backups. */
class FollowTest {
    private val kavita = "http://nas.local:5000/api/opds/SECRET-key-123"
    private val komga = "https://komga.lan/opds/v1.2/catalog"
    private val suwayomi = "http://192.168.1.20:4567/api/opds/v1.2"

    // ---- version 8 -> 9 ----

    private val asked: List<String> by lazy {
        val out = ArrayList<String>()
        val db = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SupportSQLiteDatabase::class.java)) { _, m, args ->
            assertEquals("nothing but statements", "execSQL", m.name)
            out += args[0] as String
            null
        } as SupportSQLiteDatabase
        AppDatabase.MIGRATION_8_9.migrate(db)
        out
    }

    @Test
    fun theMigrationOnlyAdds() {
        assertEquals(8 to 9, AppDatabase.MIGRATION_8_9.startVersion to AppDatabase.MIGRATION_8_9.endVersion)
        assertEquals(6, asked.size)
        val tables = asked.filter { Regex("^CREATE (TABLE|INDEX|UNIQUE INDEX) IF NOT EXISTS ").containsMatchIn(it) }
        assertEquals("and one column", listOf("ALTER TABLE `books` ADD COLUMN `fromOnline` INTEGER NOT NULL DEFAULT 0"), asked - tables.toSet())
        assertTrue("no table that was there", tables.none { Regex("`(books|marks|series_direction|shelves|shelf_books|shelf_series)`").containsMatchIn(it) })
    }

    @Test
    fun theTablesAreThoseOfTheEntities() {
        for ((name, entity) in mapOf("online_series" to OnlineSeries::class.java, "online_chapters" to OnlineChapter::class.java)) {
            val table = asked.single { it.startsWith("CREATE TABLE IF NOT EXISTS `$name` ") }
            val columns = entity.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
            for (f in columns) {
                val type = when (f.type.simpleName) { "String" -> "TEXT"; "Float", "float" -> "REAL"; else -> "INTEGER" }
                assertTrue("$name.${f.name}", "`${f.name}` $type" in table)
                if (f.type.isPrimitive) assertTrue("$name.${f.name}", Regex("`${f.name}` $type[A-Z ]* NOT NULL").containsMatchIn(table))
            }
            assertEquals(columns.size, Regex("` (INTEGER|TEXT|REAL)").findAll(table).count())
        }
    }

    // ---- addresses ----

    @Test
    fun aSeriesIsKnownByItsNumber() {
        assertEquals("series/12", OnlineAddress.seriesKey("$kavita/series/12"))
        assertEquals("series/0D8Q4FK1ZP9RN", OnlineAddress.seriesKey("https://komga.lan/opds/v1.2/series/0D8Q4FK1ZP9RN"))
        assertEquals("series/7", OnlineAddress.seriesKey("$suwayomi/series/7/chapters?sort=number_asc"))
        assertEquals("series/7", OnlineAddress.seriesKey("$suwayomi/manga/7"))
        for (u in listOf("https://komga.lan/opds/v1.2/series", "https://komga.lan/opds/v1.2/series/latest", "$kavita/series/12/volume/3", "$kavita/libraries/2", "")) {
            assertNull(u, OnlineAddress.seriesKey(u))
        }
    }

    @Test
    fun whatIsKeptOfAnAddressHasNoKey() {
        assertEquals("./series/12", OnlineAddress.relative("$kavita/series/12", kavita))
        assertEquals("../series/0ABC", OnlineAddress.relative("https://komga.lan/opds/v1.2/series/0ABC", komga))
        assertEquals("./series/7/chapters", OnlineAddress.relative("$suwayomi/series/7/chapters?sort=number_asc&lang=en", "$suwayomi/"))
        assertNull("another server", OnlineAddress.relative("http://evil.lan/api/opds/x/series/12", kavita))
        assertNull("a key after it", OnlineAddress.relative("https://a.b/opds/series/12?apiKey=abc", "https://a.b/opds"))
        assertNull("another place", OnlineAddress.relative("$kavita/../other/series/12", kavita))
        assertNull("not a known form", OnlineAddress.relative("$kavita/collections/12", kavita))
        assertNull("another key", OnlineAddress.relative("http://nas.local:5000/api/opds/OTHER/series/12", kavita))
    }

    @Test
    fun itLeadsBackEvenWithANewKey() {
        assertEquals("http://nas.local:5000/api/opds/NEW/series/12", OnlineAddress.resolve("./series/12", "http://nas.local:5000/api/opds/NEW/"))
        assertEquals("https://komga.lan/opds/v1.2/series/0ABC", OnlineAddress.resolve("../series/0ABC", komga))
        assertEquals("https://x.y/z", OnlineAddress.resolve("https://x.y/z", komga))
        for (bad in listOf("", "/etc", "../../../../series/1", "./series/latest", "./series/1/../2", "ftp://a/b", "file:///a")) assertNull(bad, OnlineAddress.resolve(bad, komga))
        assertEquals("$suwayomi/series/7/chapters", OnlineAddress.suwayomiList("http://192.168.1.20:4567/api/v1/manga/7/chapter/3/page/{pageNumber}", suwayomi))
        assertNull(OnlineAddress.suwayomiList("http://10.0.0.1/api/v1/manga/7/chapter/3/page/0", suwayomi))
    }

    @Test
    fun anIdThatIsAnAddressIsOnlyPrinted() {
        for (id in listOf("urn:suwayomi:chapter:7", "0D8Q4FK1ZP9RN", "123")) assertEquals(id, OnlineAddress.safeId(id))
        val p = OnlineAddress.safeId("$kavita/file/3")
        assertTrue(OnlineAddress.isPrint(p))
        assertFalse("SECRET" in p)
        assertEquals("printed once", p, OnlineAddress.safeId(p))
    }

    // ---- what is followed ----

    private fun entry(n: Int, title: String = "Chapter $n", id: String = "urn:suwayomi:chapter:$n") = Opds.Entry(
        id, title, emptyList(), null, listOf(Opds.Link("$suwayomi/series/7/chapter/$n/metadata", "subsection", "application/atom+xml", null)),
    )

    private fun page(id: String, title: String, pages: Int = 20, base: String = kavita) = Opds.Entry(
        id, title, listOf("Mori"), null,
        listOf(Opds.Link("$base/image?chapterId=$id&pageNumber={pageNumber}", Opds.PSE_STREAM, "image/jpeg", null, pages), Opds.Link("$base/cover/$id", "http://opds-spec.org/image", "image/jpeg", null)),
    )

    @Test
    fun whichSeriesAChapterIsOf() {
        val t = FollowRules.target(page("5", "Emma v05"), StreamList("$kavita/series/12", " Emma ", true), null, kavita)
        assertEquals(listOf("SERIES", "series/12", "./series/12", "Emma", "Mori"), listOf(t.kind, t.listKey, t.listRef, t.title, t.author))
        val found = Opds.Entry(
            "urn:suwayomi:chapter:3:metadata", "Chapter 3", emptyList(), "Series: Naruto | Chapter 3 | x",
            listOf(Opds.Link("http://192.168.1.20:4567/api/v1/manga/7/chapter/3/page/{pageNumber}", Opds.PSE_STREAM, null, null, 9)),
        )
        val s = FollowRules.target(found, null, null, suwayomi)
        assertEquals("series/7" to "Naruto", s.listKey to s.title)
        val alone = FollowRules.target(page("5", "Emma v05"), null, null, kavita)
        assertEquals(OnlineSeries.BOOK to "b:5", alone.kind to alone.listKey)
        assertNotEquals("two books called 'Vol. 1' aren't one", OnlineSeries.bookKey("Vol. 1", "b:1"), OnlineSeries.bookKey("Vol. 1", "b:2"))
        val key = OnlineSeries.bookKey("Emma  V", "b:0ABC")
        assertEquals("the same on a shelf restored", key, seriesKey(key))
    }

    @Test
    fun itsNameIsTheLibrarys() {
        fun b(id: Long, s: String?) = Book(id = id, uri = "u$id", fileName = "x", format = "CBZ", sizeBytes = 1, title = "x", series = s)
        assertEquals("Naruto", FollowRules.librarySeries("Naruto", emptyList()))
        assertEquals("Card Captor Sakura", FollowRules.librarySeries("Cardcaptor Sakura", listOf(b(1, "Card Captor Sakura"), b(2, "card captor  sakura"), b(3, "Other"), b(4, null))))
    }

    // ---- its list ----

    private fun listed(here: List<OnlineChapter>, list: List<Opds.Entry>, whole: Boolean = true, first: Boolean = false) =
        FollowRules.listed(here, list, whole, first).mapIndexed { i, c -> if (c.id == 0L) c.copy(id = 100L + i) else c }

    @Test
    fun aListNeverTakesAPlaceAway() {
        val one = listed(emptyList(), (1..3).map { entry(it) }, first = true)
        assertEquals(listOf(0, 1, 2), one.map { it.position })
        assertTrue("the first list has nothing new", one.none { it.fresh })
        val read = one.map { if (it.number == 2f) it.copy(page = 5, openedAt = 9, readAt = 8) else it }
        val more = listed(read, (0..4).map { entry(it) })
        assertEquals(listOf(0f, 1f, 2f, 3f, 4f), more.map { it.number })
        assertEquals(listOf(true, false, false, false, true), more.map { it.fresh })
        assertEquals(Triple(5, 9L, 8L), more[2].let { Triple(it.page, it.openedAt, it.readAt) })
        assertEquals("the same row", read[1].id, more[2].id)
    }

    @Test
    fun anEmptyListChangesNothing() {
        val here = listed(emptyList(), listOf(entry(1)), first = true)
        assertSame(here, FollowRules.listed(here, emptyList(), whole = true, first = false))
        val folder = Opds.Entry("f", "Volume 1", emptyList(), null, listOf(Opds.Link("$kavita/x", "subsection", "application/atom+xml", null)))
        assertSame("only folders", here, FollowRules.listed(here, listOf(folder), whole = true, first = false))
    }

    @Test
    fun whatHasGoneIsKeptIfItWasRead() {
        val here = listed(emptyList(), (1..3).map { entry(it) }, first = true).map { if (it.number == 1f) it.copy(readAt = 4) else it }
        val now = listed(here, listOf(entry(3)))
        assertEquals(listOf(3f to true, 1f to false), now.map { it.number to it.listed })
        val back = listed(now, listOf(entry(1), entry(3)))
        assertEquals("it comes back read", listOf(true to 4L, true to null), back.map { it.listed to it.readAt })
        assertEquals("a part of the list says nothing of the rest", 3, listed(here, listOf(entry(3)), whole = false).count { it.listed })
    }

    @Test
    fun aServerThatNumbersAgainLosesNoPlace() {
        val here = listed(emptyList(), (1..3).map { entry(it) }, first = true).map { if (it.number == 2f) it.copy(page = 7, openedAt = 4) else it }
        val now = listed(here, (1..3).map { entry(it, id = "urn:suwayomi:chapter:9$it") })
        assertEquals(listOf(0, 7, 0), now.map { it.page })
        assertEquals("urn:suwayomi:chapter:92", now[1].baseId)
        assertEquals(here[1].id, now[1].id)
        assertEquals(3, now.size)
    }

    @Test
    fun thePagesFromBeforeAreTakenOver() {
        val c = FollowRules.listed(emptyList(), listOf(page("1", "Vol. 1"), page("2", "Vol. 2")), whole = true, first = true) { if (it.baseId == "2") 6 else null }
        assertEquals(listOf(0, 6), c.map { it.page })
        assertEquals(20, c[0].pages)
    }

    @Test
    fun aRowGivesBackWhatReadingItNeeds() {
        val e = page("5", "Emma v05")
        val c = FollowRules.chapterOf(e, 0)
        val back = OnlineChapters.entryOf(c, "Mori")
        assertEquals(e.stream, back.stream)
        assertEquals(e, back)
        assertEquals("$kavita/cover/5", OnlineChapters.thumbnail(c))
        assertNull("no request for each chapter", OnlineChapters.thumbnail(FollowRules.chapterOf(entry(3), 0)))
        assertEquals(entry(3).navigation, OnlineChapters.entryOf(FollowRules.chapterOf(entry(3), 0)).navigation)
        assertNull(OnlineChapters.entryOf(c.copy(links = "broken")).stream)
    }

    @Test
    fun aBookReadAloneBecomesAChapter() {
        val series = listed(emptyList(), listOf(page("1", "Vol. 1"), page("2", "Vol. 2")), first = true)
        val now = FollowRules.absorbed(series, listOf(FollowRules.chapterOf(page("2", "Emma 2"), 0).copy(id = 50, page = 4, openedAt = 3)))
        assertEquals(listOf(0, 4), now.map { it.page })
        assertEquals("Vol. 2", now[1].title)
    }

    // ---- two copies of a series, and catalogs ----

    private fun series(key: String = "series/7", catalog: String = "c1", listedAt: Long = 5, followed: Boolean = true, title: String = "Naruto") = OnlineSeries(
        id = 1, catalogId = catalog, server = "http://nas.local:5000", catalogName = "NAS", kind = OnlineSeries.SERIES, listKey = key, listRef = "./series/7", title = title,
        series = title, seriesKey = seriesKey(title)!!, type = "Manga", addedAt = 10, listedAt = listedAt, followed = followed,
    )

    private fun row(n: Int, page: Int = 0, opened: Long = 0, read: Long? = null, id: Long = n.toLong()) =
        FollowRules.chapterOf(entry(n), n).copy(id = id, seriesId = 1, page = page, openedAt = opened, readAt = read)

    @Test
    fun readOnlineWhenTheFileIsMissing() {
        val c = row(1)
        assertTrue(FollowRules.isInstead(series(), c, setOf("c1")))
        assertTrue("from a backup: known when its list comes", FollowRules.isInstead(series(), c.copy(links = null), setOf("c1")))
        assertFalse("its catalog isn't set up", FollowRules.isInstead(series(), c, setOf("c2")))
        assertFalse("taken out of the library", FollowRules.isInstead(series(followed = false), c, setOf("c1")))
        assertFalse("another series has its number", FollowRules.isInstead(series().copy(changed = true), c, setOf("c1")))
        assertFalse("no longer in the list", FollowRules.isInstead(series(), c.copy(listed = false), setOf("c1")))
    }

    @Test
    fun aRestoreLosesNothing() {
        val here = HeldSeries(series(), listOf(row(1, read = 3), row(2, page = 4, opened = 9), row(3)))
        val from = HeldSeries(series(listedAt = 1), listOf(row(1, page = 2, opened = 1), row(2, page = 8, opened = 5), row(3, read = 6), row(4), row(5, read = 7)).map { it.copy(id = 0, links = null) })
        val kept = FollowRules.joined(here, from, use = false).chapters
        assertEquals(listOf(0, 4, 0, 0), kept.map { it.page })
        assertEquals(listOf(3L, null, 6L, 7L), kept.map { it.readAt })
        assertEquals("not in the list here", listOf(true, true, true, false), kept.map { it.listed })
        val used = FollowRules.joined(here, from, use = true).chapters
        assertEquals(listOf(2, 8, 0, 0), used.map { it.page })
        assertEquals("read here stays read", 3L, used[0].readAt)
        assertTrue("addresses stay", used.take(3).all { it.links != null })
        val again = FollowRules.joined(HeldSeries(series(), kept), from, use = false)
        assertEquals("restored twice: the same", kept, again.chapters)
    }

    @Test
    fun theWholeListLeads() {
        val part = HeldSeries(series(listedAt = 0), listOf(row(3, page = 2).copy(position = 0)))
        val whole = HeldSeries(series(listedAt = 1), (1..4).map { row(it, id = 0) })
        val both = FollowRules.joined(part, whole, use = false)
        assertEquals(listOf(1f, 2f, 3f, 4f), both.chapters.map { it.number })
        assertEquals(2, both.chapters[2].page)
        assertEquals(1L, both.series.listedAt)
    }

    @Test
    fun whatWasTakenOutStaysOutUnlessTheBackupWins() {
        val out = HeldSeries(series(followed = false), emptyList())
        val from = HeldSeries(series(), emptyList())
        assertFalse(FollowRules.joined(out, from, use = false).series.followed)
        assertTrue(FollowRules.joined(out, from, use = true).series.followed)
        assertTrue("never taken out by a restore", FollowRules.joined(from, out, use = true).series.followed)
    }

    @Test
    fun itsCatalogIsFoundByTheAddress() {
        val here = mapOf("a" to "http://nas.local:5000", "b" to "https://komga.lan", "c" to "https://komga.lan")
        assertEquals("a", FollowRules.catalogFor("a", "", here))
        assertEquals("a", FollowRules.catalogFor("gone", "http://nas.local:5000", here))
        assertNull("which one?", FollowRules.catalogFor("gone", "https://komga.lan", here))
        assertNull(FollowRules.catalogFor("gone", "", here))
        assertEquals("waits", "gone", FollowRules.restored(HeldSeries(series(catalog = "gone"), emptyList()), emptyMap()).series.catalogId)
    }

    @Test
    fun askedForOnceADay() {
        val day = 24L * 3_600_000
        val now = 100 * day
        fun s(id: Long, at: Long) = series(listedAt = at).copy(id = id)
        val all = listOf(s(1, now - day), s(2, now - day + 1), s(3, 0), s(4, 0).copy(followed = false), s(5, 0).copy(catalogId = "gone"), s(6, now + day), s(7, 0).copy(kind = OnlineSeries.BOOK))
        assertEquals(listOf(3L, 1L, 6L), FollowRules.due(all, setOf("c1"), emptyMap(), now).map { it.id })
        assertEquals("tried a moment ago", listOf(1L, 6L), FollowRules.due(all, setOf("c1"), mapOf(3L to now - 1), now).map { it.id })
    }

    /** "Automatic downloads" is about files: a chapter read from its catalog never starts it. */
    @Test
    fun readingOnlineDownloadsNothing() {
        val b = Book(id = StreamLogic.idOf("rtl_c|naruto"), uri = "", fileName = "x", format = "CBZ", sizeBytes = 0, title = "x", series = "Naruto")
        assertTrue(StreamLogic.isStream(b))
        assertFalse(StreamLogic.isStream(b.copy(id = 1)))
        val code = listOf("src/main", "app/src/main").map { java.io.File("$it/java/dev/thorreader/app/opds/OnlineIndex.kt") }.first { it.exists() }.readText()
        assertTrue("if (StreamLogic.isStream(b)) return" in code.substringAfter("fun autoManage(").substringBefore("autoQueue"))
        val store = java.io.File(java.io.File(".").absolutePath).let { listOf("src/main", "app/src/main").map { d -> java.io.File("$d/java/dev/thorreader/app/opds/FollowStore.kt") }.first { it.exists() }.readText() }
        assertFalse("autoManage(" in store || "downloadChapters(" in store || "catalogs.download(" in store)
    }

    // ---- backups ----

    private val held = HeldSeries(
        series().copy(coverUrl = "$kavita/cover?apiKey=SECRET", coverPath = "/data/x.jpg", rtl = true, author = "Kishimoto", lastReadAt = 77, changed = true),
        listOf(FollowRules.chapterOf(page("5", "Vol. 5"), 0).copy(id = 3, seriesId = 1, page = 7, openedAt = 8), FollowRules.chapterOf(page("$kavita/file/6", "Vol. 6"), 1).copy(id = 4, seriesId = 1, readAt = 9, fresh = true)),
    )
    private val data = BackupData(appVersion = "6.0", madeAt = 1, books = listOf(BackupBook(Book(uri = "", fileName = "a.cbz", format = "CBZ", sizeBytes = 1, title = "a"))), online = listOf(held))

    @Test
    fun aBackupHasTheSeriesWithoutAnySecret() {
        val text = BackupJson.write(data)
        for (secret in listOf("SECRET", "apiKey", "api/opds", "/data/")) assertFalse(secret, secret in text)
        val read = BackupJson.read(text).online.single()
        assertEquals(FollowRules.forBackup(held), read)
        assertEquals("./series/7", read.series.listRef)
        assertEquals(listOf(7, 0), read.chapters.map { it.page })
        assertEquals("the same after another turn", listOf(read), BackupJson.read(BackupJson.write(data.copy(online = listOf(read)))).online)
        assertFalse("SECRET" in BackupJson.write(data.copy(online = listOf(held.copy(series = held.series.copy(listRef = "$kavita/lists/7"))))))
    }

    /** The print of an id is enough to give the place back when the list comes. */
    @Test
    fun aRestoredPlaceFindsItsChapter() {
        val here = BackupJson.read(BackupJson.write(data)).online.single().chapters.mapIndexed { i, c -> c.copy(id = i + 1L) }
        val now = FollowRules.listed(here, listOf(page("5", "Vol. 5"), page("$kavita/file/6", "Vol. 6")), whole = true, first = false)
        assertEquals(listOf(7 to null, 0 to 9L), now.map { it.page to it.readAt })
        assertEquals("$kavita/file/6", now[1].baseId)
        assertTrue(now.all { it.links != null })
    }

    @Test
    fun oldBackupsHaveNoneAndOldVersionsReadTheRest() {
        val o = JSONObject(BackupJson.write(data))
        assertEquals("a version before 6.0 takes it, and leaves these series out", 1, o.getInt("format"))
        o.remove("online")
        val read = BackupJson.read(o.toString())
        assertTrue(read.online.isEmpty())
        assertEquals(1, read.books.size)
    }

    @Test
    fun damagedSeriesAreLeftOutOrCutDown() {
        fun read(change: (JSONObject) -> Unit): List<HeldSeries> {
            val o = JSONObject(BackupJson.write(data))
            change(o.getJSONArray("online").getJSONObject(0))
            return BackupJson.read(o.toString()).online
        }
        for (k in listOf("catalog", "kind", "key", "title")) assertTrue(k, read { it.put(k, "") }.isEmpty())
        assertTrue(read { it.put("key", "http://x/series/7?k") }.isEmpty())
        val odd = read {
            it.put("list", "http://evil.lan/series/7").put("server", "http://a:b@evil.lan/x").put("type", "Films").put("rtl", 3).put("addedAt", -4)
            it.getJSONArray("chapters").getJSONObject(0).put("page", 9_000_000_000).put("pages", -3).put("unit", "ARC").put("readAt", -1)
        }.single()
        assertEquals(listOf(null, "", "Comics", null, 0L), odd.series.let { listOf(it.listRef, it.server, it.type, it.rtl, it.addedAt) })
        assertEquals(OnlineChapter(baseId = "5", position = 0, title = "Vol. 5", page = 2000, openedAt = 8), odd.chapters[0])
        val many = read { o -> o.put("chapters", JSONArray().also { a -> repeat(6000) { i -> a.put(JSONObject().put("id", "x${i % 5500}").put("title", "Chapter $i")) }; a.put(4) }) }
        assertEquals(5000, many.single().chapters.size)
        val o = JSONObject(BackupJson.write(data)).put("online", "no")
        assertTrue(BackupJson.read(o.toString()).online.isEmpty())
    }
}
