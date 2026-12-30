package dev.thorreader.app

import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupCatalog
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupDownload
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.backup.BackupSettings
import dev.thorreader.app.backup.BackupWork
import dev.thorreader.app.backup.BackupZip
import dev.thorreader.app.backup.HereBook
import dev.thorreader.app.backup.Restore
import dev.thorreader.app.backup.addWaiting
import dev.thorreader.app.backup.backupAddress
import dev.thorreader.app.backup.downloadRows
import dev.thorreader.app.backup.downloadsOf
import dev.thorreader.app.backup.matchBackup
import dev.thorreader.app.backup.mergeBook
import dev.thorreader.app.backup.worthKeeping
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.engine.BookTextStyle
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.OnlineLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** T14: the backup file and the rules that put it back. */
class BackupTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun book(name: String, size: Long = 100_000, id: Long = 0) =
        Book(id = id, uri = "content://x/$name", fileName = name, format = "CBZ", sizeBytes = size, title = name, addedAt = 5)

    private val sample = BackupData(
        appVersion = "0.3.1-plus.6",
        madeAt = 123,
        books = listOf(
            BackupBook(
                book("a.cbz").copy(
                    uri = "", posChapter = 12, progress = 0.5f, lastOpenedAt = 9,
                    series = "Blame", seriesNumber = 2f, rtlOverride = true, mode = "BOOK", fontTop = 12f, editedFields = "title",
                ),
                marks = listOf(
                    BookMark(bookId = 0, kind = BookMark.BOOKMARK, chapter = 3, fraction = 0.25f, quote = "It was a dark night", createdAt = 7),
                    BookMark(bookId = 0, kind = BookMark.BOOKMARK, chapter = 1, fraction = 0.5f, createdAt = 8),
                    BookMark(bookId = 0, kind = BookMark.AUTO, chapter = 9, fraction = 0f, createdAt = 9),
                    BookMark(bookId = 0, kind = BookMark.HIGHLIGHT, chapter = 2, fraction = 0.1f, textStart = 40, textEnd = 52, quote = "words", note = "why?", createdAt = 6),
                ),
                folder = "Blame", source = BackupBook.DOWNLOADS, modeChosen = true, scroll = false, scrollZoom = 1.4f, turnStyle = "CURL", firstAlone = true,
                trimBorders = true, contrast = "HIGH",
                textFont = "SANS", textAlign = "JUSTIFIED",
                work = BackupWork("b:", "A", mapOf("HARDCOVER" to "4|A"), 200),
                listenPlace = "12|0.25|c.xhtml#s1",
                images = mapOf("front" to "covers/1.jpg"),
            ),
        ),
        settings = mapOf("theme" to "NIGHT", "font_pt" to 14f, "hidden_series" to setOf("x"), "download_ahead" to 2, "warm_filter" to 3),
        seriesDirections = mapOf("blame" to true),
        firstAloneSeries = setOf("blame"),
        trimSeries = setOf("blame"),
        contrastSeries = mapOf("blame" to "LOW"),
        onlineLinks = mapOf("c1|blame" to ("Blame" to "Nihei")),
        watchedFolders = setOf("content://tree/manga"),
        catalogs = listOf(BackupCatalog("c1", "Komga", "http://192.168.1.2:25600")),
        syncByName = true,
    )

    private fun written(data: BackupData, images: Map<String, File> = emptyMap()) =
        tmp.newFile().also { f -> f.outputStream().use { BackupZip.write(it, data, images) } }

    private fun refusal(f: File) = runCatching { BackupZip.read(f, tmp.newFolder()) }
        .exceptionOrNull().let { (it as BackupZip.Refused).why }

    private fun zipOf(vararg entries: Pair<String, String>) = tmp.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            entries.forEach { (n, text) ->
                z.putNextEntry(ZipEntry(n))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
    }

    @Test
    fun downloadComesBackToTheRestoredFile() {
        val print = OnlineAddress.safeId("https://h/opds\nname")
        val entry = "urn:uuid:12345678"
        val row = "file_c1_$entry"
        val links = downloadsOf(mapOf(row to "before"), mapOf("c1" to print))
        val b = sample.books.single().copy(download = links.getValue("before"))
        val data = sample.copy(books = listOf(b))
        val text = BackupJson.write(data)
        val books = BackupJson.read(text).books
        assertEquals(BackupDownload("c1", entry, print), books.single().download)
        val file = book("a.cbz", id = 4)
        val found = mapOf(0 to 4L)
        val rows = downloadRows(books, found, listOf(file), mapOf("c2" to print), emptyMap<String, String>())
        assertEquals(mapOf("file_c2_$entry" to file.uri), rows)
        val later = downloadRows(books, found, listOf(file), emptyMap(), emptyMap<String, String>())
        assertEquals(print, later["gone_c1"])
        assertEquals(links["before"], downloadsOf(later, emptyMap())[file.uri])
        assertEquals(rows.entries.single().toPair(), OnlineLogic.backRows(later, setOf("c1"), "c2").values.single())
        val old = org.json.JSONObject(text)
        old.getJSONArray("books").getJSONObject(0).remove("download")
        assertNull(BackupJson.read(old.toString()).books.single().download)
        assertNull(BackupJson.read(text.replace(entry, "a".repeat(201))).books.single().download)
        assertNull(BackupJson.read(text.replace(entry, "https://h/key")).books.single().download)
        assertTrue(BackupJson.read(BackupJson.write(data.copy(books = listOf(b, b)))).books.all { it.download == null })
    }

    @Test
    fun anUncertainLinkNeverOpensAnotherBook() {
        val print = OnlineAddress.safeId("https://h/opds\nuser")
        val catalogs = mapOf("c1" to print)
        val rows = mapOf("file_c1_1" to "u", "file_c1_2" to "u")
        assertTrue(downloadsOf(rows, catalogs).isEmpty())
        val file = book("a.cbz", id = 4)
        val b = sample.books.single().copy(download = BackupDownload("c1", "1", print))
        fun restored(prefs: Map<String, String>, here: List<Book> = listOf(file)) =
            downloadRows(listOf(b), mapOf(0 to 4L), here, catalogs, prefs)
        assertTrue(restored(rows).isEmpty())
        assertTrue(restored(mapOf("file_c1_1:metadata" to "other")).isEmpty())
        assertTrue(restored(mapOf("file_c1_2" to file.uri)).isEmpty())
        assertTrue(restored(emptyMap(), listOf(file, file.copy(id = 5))).isEmpty())
        assertTrue(restored(emptyMap(), listOf(file.copy(fileName = "other.cbz"))).isEmpty())
        val series = OnlineSeries(9, "c1", "", "", OnlineSeries.BOOK, "b:1", title = "Other", seriesKey = "other", type = "Comics", addedAt = 0)
        val chapter = OnlineChapter(seriesId = 9, baseId = "1", position = 0, title = "Other")
        assertTrue(downloadRows(listOf(b), mapOf(0 to 4L), listOf(file), catalogs, emptyMap<String, String>(), listOf(series), listOf(chapter)).isEmpty())
    }

    @Test
    fun everythingComesBack() {
        val picture = tmp.newFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val dir = tmp.newFolder()
        val read = BackupZip.read(written(sample, mapOf("covers/1.jpg" to picture)), dir)
        assertEquals(sample.copy(settings = read.settings), read)
        assertEquals("NIGHT", read.settings["theme"])
        assertEquals(14f, read.settings["font_pt"])
        assertEquals(3, read.settings["warm_filter"])
        assertEquals(setOf("x"), read.settings["hidden_series"])
        assertEquals(3, File(dir, "covers/1.jpg").length())
    }

    @Test
    fun aBackupFromBeforeTheTextStylesChangesNothing() {
        fun edited(change: (org.json.JSONObject) -> Unit): BackupBook {
            val o = org.json.JSONObject(BackupJson.write(sample))
            change(o.getJSONArray("books").getJSONObject(0))
            return BackupJson.read(o.toString()).books.single()
        }
        val old = edited { b -> listOf("textFont", "lineSpacing", "textAlign").forEach(b::remove) }
        assertNull(old.textFont)
        assertNull(old.lineSpacing)
        assertNull(old.textAlign)
        assertTrue("nothing to write over what is chosen here", BookTextStyle.of(old.textFont, old.lineSpacing, old.textAlign).isOwn)
        assertEquals("CURL", old.turnStyle)
        assertEquals(1.4f, old.scrollZoom)
        assertNull(edited { it.remove("scrollZoom") }.scrollZoom)
        assertNull(edited { it.put("scrollZoom", 4) }.scrollZoom)
        assertEquals("TOP_UPRIGHT", edited { it.put("mode", "TOP_UPRIGHT") }.book.mode)
        // Nor does a value this version doesn't know.
        val odd = edited { b -> b.put("textFont", "COMIC").put("lineSpacing", 7) }
        assertNull(odd.textFont)
        assertNull(odd.lineSpacing)
        assertEquals("JUSTIFIED", odd.textAlign)
    }

    @Test
    fun aBackupFromBeforeThePictureSettingsChangesNothing() {
        fun edited(change: (org.json.JSONObject) -> Unit) = BackupJson.read(org.json.JSONObject(BackupJson.write(sample)).also(change).toString())
        val old = edited { o ->
            o.remove("trimBorders")
            o.remove("contrast")
            o.getJSONObject("settings").remove("warm_filter")
            o.getJSONArray("books").getJSONObject(0).apply { remove("trimBorders"); remove("contrast") }
        }
        assertTrue(old.trimSeries.isEmpty() && old.contrastSeries.isEmpty())
        assertFalse(old.books.single().trimBorders)
        assertNull(old.books.single().contrast)
        assertFalse("warm_filter" in old.settings)
        assertEquals("the rest is there", setOf("blame"), old.firstAloneSeries)
        // Nor do values this version doesn't know.
        val odd = edited { o ->
            o.put("contrast", org.json.JSONObject().put("blame", "LOUD").put("dune", 3).put("akira", "OFF"))
            o.getJSONObject("settings").put("warm_filter", 4)
            o.getJSONArray("books").getJSONObject(0).put("contrast", 2)
        }
        assertTrue(odd.contrastSeries.isEmpty())
        assertFalse("warm_filter" in odd.settings)
        assertNull(odd.books.single().contrast)
    }

    @Test
    fun fluidSurvivesBackupAndUnknownStylesAreIgnored() {
        val prefs = mapOf("ambient_motion" to "FLUID")
        assertEquals(prefs, BackupSettings.clean(prefs))
        assertTrue(BackupSettings.clean(mapOf("ambient_motion" to "FUTURE")).isEmpty())
    }

    @Test
    fun onlyListedSettingsAreKept() {
        val prefs = mapOf<String, Any?>(
            "theme" to "SEPIA", "password" to "s3cret", "token" to "s3cret", "remove_finished" to 0,
            "remove_from_folders" to true, "a_new_key" to "s3cret", "margin_level" to 99, "font_pt" to "big",
        )
        assertEquals(mapOf<String, Any>("theme" to "SEPIA"), BackupSettings.clean(prefs))
        assertFalse("remove_finished" in BackupSettings.keys)
    }

    @Test
    fun anAddressKeepsNothingAfterTheHost() {
        assertEquals("https://books.example.org", backupAddress("https://me:pw@books.example.org/api/opds/KEY?x=1#y", emptyList()))
        assertEquals("http://192.168.1.2:5000", backupAddress("HTTP://192.168.1.2:5000/api/opds/KEY", emptyList()))
        assertEquals("http://my_nas:80", backupAddress("http://my_nas:80/opds", emptyList()))
        assertEquals("https://g.org/opds", backupAddress("https://g.org/opds", listOf("https://g.org/opds")))
        assertNull(backupAddress("ftp://x/y", emptyList()))
        assertNull(backupAddress("nonsense", emptyList()))
    }

    @Test
    fun badFilesAreRefused() {
        assertEquals(BackupZip.Refusal.NOT_A_BACKUP, refusal(tmp.newFile().apply { writeText("hello") }))
        assertEquals(BackupZip.Refusal.NOT_A_BACKUP, refusal(zipOf("page.jpg" to "x")))
        assertEquals(BackupZip.Refusal.NOT_A_BACKUP, refusal(zipOf("backup.json" to """{"kind":"other"}""")))
        assertEquals(BackupZip.Refusal.DAMAGED, refusal(zipOf("backup.json" to "{\"kind\":")))
        assertEquals(
            BackupZip.Refusal.NEWER,
            refusal(zipOf("backup.json" to """{"kind":"thor-reader-plus-backup","format":2,"books":[]}""")),
        )
        val whole = written(sample).readBytes()
        assertEquals(BackupZip.Refusal.DAMAGED, refusal(tmp.newFile().apply { writeBytes(whole.copyOf(whole.size / 2)) }))
    }

    @Test
    fun oddValuesAndPathsAreLeftOut() {
        val json = """{"kind":"thor-reader-plus-backup","format":1,"books":[
            {"fileName":"a.cbz","format":"CBZ","progress":7,"marginLevel":40,"mode":"SIDEWAYS",
             "images":{"front":"covers/../../x.jpg"}},
            {"format":"CBZ"}],
            "settings":{"theme":3},"watchedFolders":["/etc"]}"""
        val dir = tmp.newFolder()
        val read = BackupZip.read(zipOf("backup.json" to json, "covers/../../evil.jpg" to "x"), dir)
        val b = read.books.single()
        // Written before "First page alone": read as off.
        assertFalse(b.firstAlone)
        assertEquals(emptySet<String>(), read.firstAloneSeries)
        assertEquals(1f, b.book.progress)
        assertNull(b.book.marginLevel)
        assertNull(b.book.mode)
        assertTrue(b.images.isEmpty())
        assertTrue(read.settings.isEmpty())
        assertTrue(read.watchedFolders.isEmpty())
        assertTrue(dir.walk().none { it.isFile })
    }

    @Test
    fun booksAreRecognisedOnlyWhenThereIsOneAnswer() {
        fun backup(name: String, size: Long, folder: String? = null) = BackupBook(book(name, size), folder = folder)
        val here = listOf(
            HereBook(book("Chapter 1.cbz", 200_000, 1), "Blame"),
            HereBook(book("Chapter 1.cbz", 300_000, 2), "Akira"),
            HereBook(book("renamed.cbz", 400_000, 3)),
            HereBook(book("changed.cbz", 999, 4), "Dune"),
            HereBook(book("twin.cbz", 1000, 5), "one"),
            HereBook(book("twin.cbz", 1000, 6), "two"),
        )
        val found = matchBackup(
            listOf(
                backup("Chapter 1.cbz", 300_000), backup("Chapter 1.cbz", 200_000), backup("old name.cbz", 400_000),
                backup("changed.cbz", 500, "Dune"), backup("twin.cbz", 1000), backup("Chapter 1.cbz", 555),
            ),
            here,
        )
        assertEquals(mapOf(0 to 2L, 1 to 1L, 2 to 3L, 3 to 4L), found)
    }

    @Test
    fun keepingWhatIsHere() {
        val here = book("a.cbz", id = 7).copy(posChapter = 4, lastOpenedAt = 50, mode = "TOP", title = "Mine", editedFields = "title")
        val backup = book("a.cbz").copy(
            posChapter = 9, lastOpenedAt = 10, mode = "BOOK", fontTop = 12f, title = "Theirs",
        ).let(::BackupBook)
        val kept = mergeBook(here, false, backup, Restore.KEEP_HERE)
        assertEquals(4, kept.posChapter)
        assertEquals("Mine", kept.title)
        assertEquals("TOP", kept.mode)
        assertEquals(12f, kept.fontTop) // only fills what was empty
        assertEquals(7L, kept.id)
        // A book never opened here takes the backup's place.
        assertEquals(9, mergeBook(book("a.cbz"), false, backup, Restore.KEEP_HERE).posChapter)
        // Bookmarked here: it was read, its place stays.
        assertEquals(0, mergeBook(book("a.cbz"), true, backup, Restore.KEEP_HERE).posChapter)
    }

    @Test
    fun aBookWithoutItsFileWaitsOnlyIfSomethingWasDoneWithIt() {
        val b = book("a.cbz")
        assertFalse(worthKeeping(BackupBook(b)))
        assertTrue(worthKeeping(BackupBook(b.copy(lastOpenedAt = 5))))
        assertTrue(worthKeeping(BackupBook(b.copy(editedFields = "title"))))
        assertTrue(worthKeeping(BackupBook(b, marks = listOf(BookMark(bookId = 1, kind = BookMark.HIGHLIGHT, chapter = 0, fraction = 0f, textStart = 0, textEnd = 4)))))
        assertTrue(worthKeeping(BackupBook(b, images = mapOf("front" to "covers/1.jpg"))))
        assertFalse("read again from the file", worthKeeping(BackupBook(b, images = mapOf("cover" to "covers/1.jpg"))))
    }

    /** An old backup put back while the file is gone: what waits for it since is the most recent, and stays. */
    @Test
    fun whatWaitsIsNeverReplaced() {
        fun light(from: Int, note: String) =
            BookMark(bookId = 0, kind = BookMark.HIGHLIGHT, chapter = 1, fraction = 0f, textStart = from, textEnd = from + 3, quote = "abc", note = note)
        val waiting = BackupBook(
            book("a.cbz").copy(posChapter = 8, lastOpenedAt = 90, title = "New", editedFields = "title"),
            marks = listOf(light(0, "recent"), light(50, "both, here")), folder = "F", movedAt = 90, turnStyle = "CURL",
            images = mapOf("front" to "covers/new.jpg", "spine" to "covers/spine.jpg"),
        )
        val old = BackupBook(
            book("a.cbz").copy(posChapter = 2, lastOpenedAt = 10, title = "Old"),
            marks = listOf(light(50, "both, backup"), light(80, "older")), folder = "F", movedAt = 10, contrast = "LOW",
            images = mapOf("front" to "covers/old.jpg", "back" to "covers/back.jpg"),
        )
        val other = BackupBook(book("a.cbz"), folder = "G")

        val kept = addWaiting(listOf(waiting), listOf(old, other), Restore.KEEP_HERE)
        assertEquals("another folder: another book", 2, kept.size)
        kept[0].let {
            assertEquals(8, it.book.posChapter)
            assertEquals(90L, it.movedAt)
            assertEquals("New", it.book.title)
            assertEquals(listOf("recent", "both, here", "older"), it.marks.map { m -> m.note })
            assertEquals("CURL" to "LOW", it.turnStyle to it.contrast)
            assertEquals(mapOf("front" to "covers/new.jpg", "spine" to "covers/spine.jpg", "back" to "covers/back.jpg"), it.images)
        }
        val used = addWaiting(listOf(waiting), listOf(old), Restore.USE_BACKUP).single()
        assertEquals(2, used.book.posChapter)
        assertEquals(10L, used.movedAt)
        assertEquals("Old", used.book.title)
        assertEquals(setOf("recent", "both, backup", "older"), used.marks.map { it.note }.toSet())
        assertEquals(mapOf("front" to "covers/old.jpg", "spine" to "covers/spine.jpg", "back" to "covers/back.jpg"), used.images)
        assertEquals("done twice: the same", used, addWaiting(listOf(used), listOf(old), Restore.USE_BACKUP).single())
    }

    @Test
    fun usingTheBackupNeverErases() {
        val here = book("a.cbz", id = 7).copy(posChapter = 4, lastOpenedAt = 50, author = "Here")
        val opened = book("b.cbz").copy(posChapter = 9, lastOpenedAt = 10, title = "Theirs")
        val used = mergeBook(here, false, BackupBook(opened), Restore.USE_BACKUP)
        assertEquals(9, used.posChapter)
        assertEquals("Here", used.author)
        assertEquals("Theirs", used.title)
        assertEquals("a.cbz", used.fileName) // the file is the one found here
        // Never opened in the backup: the place here stays.
        assertEquals(4, mergeBook(here, false, BackupBook(book("b.cbz")), Restore.USE_BACKUP).posChapter)
    }
}
