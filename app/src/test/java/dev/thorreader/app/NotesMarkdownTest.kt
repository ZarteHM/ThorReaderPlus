package dev.thorreader.app

import dev.thorreader.app.data.BookMark
import dev.thorreader.app.notebook.ExportedBook
import dev.thorreader.app.notebook.NotesMarkdown
import dev.thorreader.app.notebook.NotesWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** T40: the notes as Markdown files. */
class NotesMarkdownTest {
    private val words = NotesWords("Highlights", "Bookmarks") { "p. $it" }
    private val today = LocalDate.of(2026, 12, 28)
    private fun day(d: Int) = LocalDate.of(2026, 12, d).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun highlight(quote: String?, note: String? = null, d: Int = 12) =
        BookMark(id = 1, bookId = 1, kind = BookMark.HIGHLIGHT, chapter = 0, fraction = 0f, quote = quote, note = note, createdAt = day(d))

    private fun bookmark(chapter: Int, quote: String? = null, d: Int = 3) =
        BookMark(id = 2, bookId = 1, kind = BookMark.BOOKMARK, chapter = chapter, fraction = 0f, quote = quote, createdAt = day(d))

    private fun book(vararg m: BookMark, title: String = "Dune", author: String? = "Frank Herbert", file: String = "dune.epub", pages: Boolean = false) =
        ExportedBook(title, author, file, pages, m.toList())

    private fun text(b: ExportedBook, kept: String = "\n") = NotesMarkdown.write(b, words, today, ZoneOffset.UTC, kept)

    @Test
    fun theFileOfTheSpec() {
        val b = book(highlight("I must not fear. Fear is the mind-killer.", "My note."), bookmark(11), pages = true)
        assertEquals(
            """
            ---
            title: "Dune"
            author: "Frank Herbert"
            source: Thor Reader+
            book_file: "dune.epub"
            exported: 2026-12-28
            tags: [thor-reader]
            ---

            # Dune

            ## Highlights

            > I must not fear. Fear is the mind-killer.

            My note.

            *p. 1 · 2026-12-12*

            ## Bookmarks

            - p. 12 · 2026-12-03

            %% Thor Reader+: everything below this line is kept when you export again. %%

            """.trimIndent(),
            text(b),
        )
    }

    @Test
    fun aTextBookHasNoPageAndWhatIsMissingIsLeftOut() {
        val t = text(book(highlight("Words"), author = null))
        assertFalse("p. " in t || "author" in t || "Bookmarks" in t)
        assertTrue("*2026-12-12*" in t)
        assertTrue("- The page began so · 2026-12-03\n" in text(book(bookmark(4, "The page\nbegan so"))))
        assertFalse("## Highlights" in text(book(bookmark(4))))
    }

    @Test
    fun aQuoteShowsAsItIs() {
        val t = text(book(highlight("# [One] *two*\n\n- three\n12. four %% five")))
        assertTrue(t, "> \\# \\[One\\] \\*two\\*\n> \n> \\- three\n> 12\\. four %\\% five\n" in t)
        assertEquals("a - b 1.5", NotesMarkdown.escape("a - b 1.5"))
    }

    @Test
    fun aNoteIsAsWrittenAndCannotPassForTheEnd() {
        val note = "**Mine** [[Dune]]\n${NotesMarkdown.END}\n%%%"
        val t = text(book(highlight("x", note), file = "d.epub"), kept = "\nmine\n")
        assertTrue("**Mine** [[Dune]]\n" in t)
        assertEquals("\nmine\n", NotesMarkdown.kept(t, "d.epub"))
        assertEquals("twice", 2, t.windowed(2).count { it == "%%" })
    }

    @Test
    fun valuesAreEscapedAndReadBack() {
        val file = "a \"b\" \\c: d\u0007é.epub"
        val t = text(book(highlight("x"), title = "One \"two\"\nthree", file = file))
        assertTrue("title: \"One \\\"two\\\" three\"\n" in t)
        assertEquals("\n", NotesMarkdown.kept(t, file))
    }

    @Test
    fun onlyOurOwnFileIsReplaced() {
        val ours = text(book(highlight("x")), kept = "\n\nWritten by me.\n")
        assertEquals("\n\nWritten by me.\n", NotesMarkdown.kept(ours, "dune.epub"))
        assertEquals("the same again", ours, text(book(highlight("x")), kept = NotesMarkdown.kept(ours, "dune.epub")!!))
        assertNull("another book", NotesMarkdown.kept(ours, "dune2.epub"))
        assertNull("no end line", NotesMarkdown.kept(ours.replace(NotesMarkdown.END, ""), "dune.epub"))
        assertNull("no source", NotesMarkdown.kept(ours.replace("source: Thor Reader+\n", ""), "dune.epub"))
        assertNull("someone's own", NotesMarkdown.kept("# Dune\n\nsource: Thor Reader+", "dune.epub"))
        // Obsidian writes the properties its own way, Windows its line ends.
        val edited = ours.replace("\"dune.epub\"", "dune.epub").replace("source: Thor Reader+", "source: 'Thor Reader+'").replace("\n", "\r\n")
        assertEquals("\r\n\r\nWritten by me.\r\n", NotesMarkdown.kept(edited, "dune.epub"))
    }

    @Test
    fun anExportIsNoBook() {
        assertTrue(NotesMarkdown.isExport(text(book(highlight("x")))))
        assertTrue(NotesMarkdown.isExport("\uFEFF---\r\ntags: [a]\r\nsource: \"Thor Reader+\"\r\n---\r\n"))
        assertTrue("cut in its properties", NotesMarkdown.isExport("---\nsource: Thor Reader+\nbook_f"))
        assertFalse(NotesMarkdown.isExport("---\nsource: Elsewhere\n---\nsource: Thor Reader+\n"))
        assertFalse(NotesMarkdown.isExport("# About Thor Reader+\n\nsource: Thor Reader+\n"))
        assertFalse(NotesMarkdown.isExport(""))
    }

    @Test
    fun names() {
        assertEquals("Dune - Frank Herbert", NotesMarkdown.baseName("Dune", "Frank Herbert"))
        assertEquals("Dune", NotesMarkdown.baseName("Dune", " "))
        assertEquals("AB C1", NotesMarkdown.baseName("A/B: \nC#1?[]^|", null))
        assertEquals("Book", NotesMarkdown.baseName("???", null))
        assertEquals("hidden", NotesMarkdown.baseName("..hidden.", null))
        val long = NotesMarkdown.fileName(NotesMarkdown.baseName("x".repeat(300), "y"), 12)
        assertTrue(long.length <= 120 && long.endsWith(" (12).md"))
        val japanese = NotesMarkdown.baseName("本".repeat(200), null)
        assertTrue(NotesMarkdown.fileName(japanese, 99).toByteArray().size + 9 <= 255)
        // Never half a letter.
        assertFalse(NotesMarkdown.baseName("a" + "😀".repeat(100), null).last().isHighSurrogate())
    }

    private fun spot(there: Map<String, String?>, file: String = "dune.epub", taken: Set<String> = emptySet()) =
        NotesMarkdown.spot("Dune", file, there.keys, taken) { there.getValue(it) }

    @Test
    fun aForeignFileIsNeverWrittenOver() {
        val ours = text(book(highlight("x")), kept = "\nkept")
        spot(emptyMap()).let { assertEquals("Dune.md", it.name); assertNull(it.kept) }
        spot(mapOf("dune.md" to "Mine")).let { assertEquals("Dune (2).md", it.name); assertNull(it.kept) }
        spot(mapOf("dune.md" to "Mine", "dune (2).md" to null)).let { assertEquals("Dune (3).md", it.name); assertNull(it.kept) }
        // The one of the time before is used again, even once the first name is free.
        spot(mapOf("dune.md" to "Mine", "dune (2).md" to ours)).let { assertEquals("Dune (2).md", it.name); assertEquals("\nkept", it.kept) }
        assertEquals("Dune (2).md", spot(mapOf("dune (2).md" to ours)).name)
        // Not a number of ours.
        assertEquals("Dune.md", spot(mapOf("dune (02).md" to ours, "dune (x).md" to ours)).name)
    }

    @Test
    fun twoBooksOfOneTitleHaveTwoFiles() {
        val one = text(book(highlight("x")))
        assertEquals("another file", "Dune (2).md", spot(mapOf("dune.md" to one), file = "other.epub").name)
        assertEquals("the same file name", "Dune (2).md", spot(mapOf("dune.md" to one), taken = setOf("dune.md")).name)
        assertEquals("nothing there yet", "Dune (2).md", spot(emptyMap(), taken = setOf("dune.md")).name)
    }

    @Test(expected = java.io.IOException::class)
    fun aFileThatCannotBeReadStopsTheBook() {
        NotesMarkdown.spot("Dune", "dune.epub", setOf("dune.md"), emptySet()) { throw java.io.IOException() }
    }
}
