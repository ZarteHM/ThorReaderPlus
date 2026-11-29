package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.MangaUnits.Kind
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.importer.withFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A new chapter / volume gets its number on import, from wherever there is one. */
class NumberFillTest {
    private fun book(name: String, format: BookFormat = BookFormat.CBZ) =
        Book(uri = "u:$name", fileName = name, format = format.name, sizeBytes = 1, title = name)

    private fun comicInfo(series: String?, title: String? = null, number: Float? = null) = ExtractedMeta().apply {
        this.series = series
        this.title = title
        this.seriesNumber = number
    }

    @Test
    fun comicInfoWithoutNumberTakesTheFileName() {
        // The case that stayed empty: ComicInfo names the series but has no <Number>.
        assertEquals(47f, withFileMeta(book("Witch Hat Atelier - Ch. 47.cbz"), comicInfo("Witch Hat Atelier")).seriesNumber)
        assertEquals(47f, withFileMeta(book("Witch Hat Atelier - Chapitre 47.cbz"), comicInfo("Witch Hat Atelier")).seriesNumber)
        assertEquals(11f, withFileMeta(book("Witch Hat Atelier Tome 11.cbz"), comicInfo("Witch Hat Atelier")).seriesNumber)
        // ...or from ComicInfo's own title when the file name has none.
        assertEquals(12f, withFileMeta(book("Witch Hat Atelier.cbz"), comicInfo("Witch Hat Atelier", "Ch. 12 - The Exam")).seriesNumber)
        // ComicInfo's number still wins.
        assertEquals(5f, withFileMeta(book("Witch Hat Atelier - Ch. 47.cbz"), comicInfo("Witch Hat Atelier", number = 5f)).seriesNumber)
    }

    @Test
    fun frenchChapterWords() {
        withFileMeta(book("Witch Hat Atelier - Chapitre 47.cbz"), ExtractedMeta()).let {
            assertEquals("Witch Hat Atelier", it.series)
            assertEquals(47f, it.seriesNumber)
        }
        withFileMeta(book("Witch Hat Atelier Episode 3.cbz"), ExtractedMeta()).let {
            assertEquals("Witch Hat Atelier", it.series)
            assertEquals(3f, it.seriesNumber)
        }
        assertEquals(MangaUnits.Unit("Witch Hat Atelier", Kind.CHAPTER, null, 47f), MangaUnits.fromFileName("Witch Hat Atelier - Chapitre 47.cbz"))
    }

    @Test
    fun nameWithOnlyTheChapterTakesItsFolder() {
        assertEquals(MangaUnits.Unit(null, Kind.CHAPTER, null, 47f), MangaUnits.fromFileName("Chapitre 47.cbz"))
        assertEquals(MangaUnits.Unit(null, Kind.CHAPTER, null, 12.5f), MangaUnits.fromFileName("Ch. 012.5.cbz"))
        assertEquals(MangaUnits.Unit(null, Kind.VOLUME, 3f, null), MangaUnits.fromFileName("Tome 3.cbz"))
        for ((name, n) in listOf("Chapitre 47.cbz" to 47f, "Ch. 47.cbz" to 47f, "Tome 3.cbz" to 3f, "Episode 8.cbz" to 8f)) {
            val b = withFolder(withFileMeta(book(name), ExtractedMeta()), "Witch Hat Atelier [Kodansha]")
            assertEquals(name, "Witch Hat Atelier", b.series)
            assertEquals(name, n, b.seriesNumber)
        }
        // A picture folder of one chapter, inside the series folder.
        val pics = withFolder(withFileMeta(book("Chapitre 48", BookFormat.IMAGES), ExtractedMeta()), "Witch Hat Atelier")
        assertEquals("Witch Hat Atelier", pics.series)
        assertEquals(48f, pics.seriesNumber)
    }

    @Test
    fun folderNeverReplacesARealSeriesOrNamesANumberlessBook() {
        val own = withFolder(withFileMeta(book("Blue Period v03.cbz"), ExtractedMeta()), "Manga")
        assertEquals("Blue Period", own.series)
        assertEquals(3f, own.seriesNumber)
        val plain = withFolder(withFileMeta(book("Watchmen.cbz"), ExtractedMeta()), "Comics")
        assertNull(plain.series)
        assertNull(plain.seriesNumber)
        // Books (not comics) are left alone.
        assertNull(withFolder(withFileMeta(book("Chapitre 1.epub", BookFormat.EPUB), ExtractedMeta()), "Notes").series)
    }
}
