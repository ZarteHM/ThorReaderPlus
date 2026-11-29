package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.FilenameParser
import dev.thorreader.app.importer.withFileMeta
import dev.thorreader.app.metadata.Candidate
import dev.thorreader.app.metadata.MetaApply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Manga volume numbers: read from the file name on import, then kept / fixed by the lookup. */
class VolumeNumberTest {
    private fun imported(name: String, manga: Boolean = true) =
        withFileMeta(Book(uri = "u:$name", fileName = name, format = BookFormat.CBZ.name, sizeBytes = 1, title = name, isManga = manga), ExtractedMeta())

    /** What a manga source answers once the volume step ran (see MetadataLookup.withVolume). */
    private fun found(volume: Float, subtitle: String? = null) = Candidate(
        source = "MangaUpdates", id = "1", title = "Ghost in the Shell", series = "Ghost in the Shell",
        isManga = true, volumeNumber = volume, volumeTitle = subtitle,
    )

    @Test
    fun tomeOnePointFiveIsNotTomeOneNumberFive() {
        FilenameParser.parse("Ghost in the Shell - Tome 1.5.cbz", comic = true).let {
            assertEquals("Ghost in the Shell", it.series)
            assertEquals(1.5f, it.volume)
            assertNull(it.issue)
        }
        assertEquals(1.5f, imported("Ghost in the Shell - Tome 1.5.cbz").seriesNumber)
    }

    @Test
    fun bareNumberOfAMangaIsAVolume() {
        val q = MetaApply.queryFor(imported("Ghost in the Shell 02.cbz"))
        assertEquals(2f, q.volume)
        assertNull(q.issue)
        // Not for comics: "Saga 12" is issue #12.
        val c = MetaApply.queryFor(imported("Saga 12.cbz", manga = false))
        assertNull(c.volume)
        assertEquals(12f, c.issue)
    }

    @Test
    fun lookupFillsTitleAndNumber() {
        for ((name, vol) in listOf(
            "Ghost in the Shell 1.5.cbz" to 1.5f,
            "Ghost in the Shell - Tome 1.5.cbz" to 1.5f,
            "Ghost in the Shell T01.cbz" to 1f,
            "Ghost in the Shell 02.cbz" to 2f,
            "Ghost in the Shell - Tome 02 (Glénat).cbz" to 2f,
        )) {
            val a = MetaApply.apply(imported(name), found(vol))
            assertEquals(name, vol, a.seriesNumber)
            assertEquals(name, "Ghost in the Shell", a.series)
            assertEquals(name, "Ghost in the Shell, Vol. " + dev.thorreader.app.importer.formatNumber(vol), a.title)
        }
        val sub = MetaApply.apply(imported("Ghost in the Shell 1.5.cbz"), found(1.5f, "Human-Error Processor"))
        assertEquals("Ghost in the Shell, Vol. 1.5: Human-Error Processor", sub.title)
        // A wrong number from an older import ("Tome 1.5" read as 5) is fixed by the lookup.
        val old = imported("Ghost in the Shell - Tome 1.5.cbz").copy(seriesNumber = 5f)
        assertEquals(1.5f, MetaApply.apply(old, found(1.5f)).seriesNumber)
        // ...but never a number typed by hand.
        assertEquals(5f, MetaApply.apply(old.copy(editedFields = "number"), found(1.5f)).seriesNumber)
    }
}
