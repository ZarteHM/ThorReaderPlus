package dev.thorreader.app

import dev.thorreader.app.convert.EpubRepair
import dev.thorreader.app.convert.RtfConverter
import dev.thorreader.app.importer.EpubMeta
import dev.thorreader.app.importer.ExtractedMeta
import dev.thorreader.app.importer.ImportIndex
import dev.thorreader.app.importer.TextToHtml
import dev.thorreader.app.io.SafeXml
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Import / conversion review fixes: duplicates, encodings, XML safety, creator roles, RTF. */
class ImportFixesTest {

    // ---- duplicates ------------------------------------------------------------------------

    @Test
    fun theSameFileByAnotherRouteIsADuplicate() {
        val idx = ImportIndex()
        idx.add("content://p/tree/x/document/primary%3ABooks%2Fa.epub", "p\u0000primary:Books/a.epub", "a.epub", 1234)
        // Same document picked on its own: another uri, same provider + document id.
        assertTrue(idx.contains("content://p/document/primary%3ABooks%2Fa.epub", "p\u0000primary:Books/a.epub", "a.epub", 1234))
        // Another provider: no document match, but the same name and size.
        assertTrue(idx.contains("content://other/1", null, "A.epub", 1234))
        // A different book.
        assertFalse(idx.contains("content://p/document/b", "p\u0000b", "a.epub", 999))
        // Unknown size never matches by name alone.
        idx.add("content://p/document/c", null, "c.cbz", -1)
        assertFalse(idx.contains("content://q/document/c", null, "c.cbz", -1))
    }

    // ---- text encodings --------------------------------------------------------------------

    @Test
    fun textFilesWithAByteOrderMarkAreDecodedByIt() {
        val s = "Café — ok"
        assertEquals(s, TextToHtml.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + s.toByteArray(Charsets.UTF_16LE)))
        assertEquals(s, TextToHtml.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + s.toByteArray(Charsets.UTF_16BE)))
        assertEquals(s, TextToHtml.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + s.toByteArray()))
        assertEquals(s, TextToHtml.decode(s.toByteArray()))
        assertEquals("café", TextToHtml.decode("café".toByteArray(Charsets.ISO_8859_1)))
        val html = String(TextToHtml.convert(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hello".toByteArray(Charsets.UTF_16LE)))
        assertTrue(html, html.contains("<p>Hello</p>"))
    }

    @Test
    fun onlyUtf8ChaptersAreRepaired() {
        assertTrue(EpubRepair.isUtf8("<?xml version=\"1.0\" encoding=\"UTF-8\"?><p>é</p>".toByteArray()))
        assertTrue(EpubRepair.isUtf8("<p>plain</p>".toByteArray()))
        assertFalse(EpubRepair.isUtf8("<?xml version=\"1.0\" encoding=\"windows-1252\"?><p>a-?b</p>".toByteArray()))
        assertFalse(EpubRepair.isUtf8("<html><head><meta http-equiv=\"Content-Type\" content=\"text/html; charset=iso-8859-1\"/>".toByteArray()))
        assertFalse(EpubRepair.isUtf8(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "<p/>".toByteArray(Charsets.UTF_16LE)))
        assertFalse(EpubRepair.isUtf8("<p>café</p>".toByteArray(Charsets.ISO_8859_1))) // not valid UTF-8

        val latin = "<?xml version=\"1.0\" encoding=\"iso-8859-1\"?><p>café drip-?drip</p>".toByteArray(Charsets.ISO_8859_1)
        val buf = ByteArrayOutputStream()
        ZipOutputStream(buf).use { z ->
            z.putNextEntry(ZipEntry("a.xhtml")); z.write(latin); z.closeEntry()
            z.putNextEntry(ZipEntry("b.xhtml")); z.write("<p>drip-?drip</p>".toByteArray()); z.closeEntry()
        }
        fun zip(b: ByteArray) = ZipFile.builder().setSeekableByteChannel(SeekableInMemoryByteChannel(b)).get()
        assertEquals(1, zip(buf.toByteArray()).use { EpubRepair.damage(it) })
        val out = ByteArrayOutputStream()
        zip(buf.toByteArray()).use { EpubRepair.write(it, out) }
        zip(out.toByteArray()).use { z ->
            assertArrayEquals(latin, z.getInputStream(z.getEntry("a.xhtml")).use { it.readBytes() })
            assertEquals("<p>drip-drip</p>", z.getInputStream(z.getEntry("b.xhtml")).use { String(it.readBytes()) })
        }
    }

    // ---- XML safety ------------------------------------------------------------------------

    @Test
    fun utf16AndQuotedDoctypesAreStripped() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc\">]><a>&x;</a>"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + xml.toByteArray(Charsets.UTF_16LE)
        val outLe = SafeXml.strip(le)
        assertEquals(0xFF.toByte(), outLe[0])
        val textLe = String(outLe, 2, outLe.size - 2, Charsets.UTF_16LE)
        assertFalse(textLe.contains("ENTITY"))
        assertTrue(textLe.endsWith("<a>&x;</a>"))
        // No BOM, big-endian.
        val textBe = String(SafeXml.strip(xml.toByteArray(Charsets.UTF_16BE)), Charsets.UTF_16BE)
        assertFalse(textBe.contains("DOCTYPE"))
        // A '>' inside a quoted string doesn't end the DOCTYPE early.
        val quoted = "<!DOCTYPE a [<!ENTITY y \"]>\"><!ENTITY z \"zz\">]><a/>"
        assertEquals("<a/>", String(SafeXml.strip(quoted.toByteArray())))
        // Unchanged when there's nothing to strip.
        val plain = "<a>x</a>".toByteArray()
        assertTrue(plain === SafeXml.strip(plain))
    }

    @Test
    fun leftoverEntityDeclarationsAreRejected() {
        try {
            SafeXml.strip("<a/><!ENTITY x \"y\">".toByteArray())
            fail("an entity outside any DOCTYPE must be rejected")
        } catch (e: IOException) {
            // expected
        }
    }

    // ---- creator roles ---------------------------------------------------------------------

    @Test
    fun translatorsAndEditorsAreNotAuthors() {
        val m = ExtractedMeta()
        EpubMeta.sortCreators(
            listOf(
                null to "Leo Tolstoy",
                "trl" to "Constance Garnett",
                "aut" to "Second Author",
                "ill" to "Pat Painter",
                "bkp" to "Calibre",
                "edt" to "Ed Itor",
            ),
            m,
        )
        assertEquals(listOf("Leo Tolstoy", "Second Author"), m.authors)
        assertEquals(listOf("Pat Painter"), m.artists)
        // An anthology with only an editor keeps the editor.
        val anthology = ExtractedMeta()
        EpubMeta.sortCreators(listOf("edt" to "Ed Itor", "trl" to "T"), anthology)
        assertEquals(listOf("Ed Itor"), anthology.authors)
    }

    // ---- RTF -------------------------------------------------------------------------------

    @Test
    fun rtfWithBadUnicodeAndBinaryDataStillConverts() {
        val rtf = "{\\rtf1\\ansi Before \\u99999999? after {\\*\\blipuid \\bin6 ab}{cd} tail\\par}"
        val b = RtfConverter.convert(rtf.toByteArray(Charsets.ISO_8859_1))
        val body = b.sections.joinToString("") { it.body }
        assertTrue(body, body.contains("Before"))
        assertTrue(body, body.contains("tail"))
        assertFalse("binary data is never shown as text", body.contains("cd"))
    }
}
