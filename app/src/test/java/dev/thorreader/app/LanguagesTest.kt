package dev.thorreader.app

import dev.thorreader.app.tracking.TrackNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.IllegalFormatException
import java.util.Locale

/** The languages of the app: all of them say the same things, with the same arguments. */
class LanguagesTest {
    private val english = ResFile(File(ResFile.FOLDER, "values"))
    private val others = ResFile.FOLDER.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }!!
        .filter { f -> f.listFiles().orEmpty().any { it.name.startsWith("strings") } }.associate { it.name to ResFile(it) }

    private val argument = Regex("""%(\d+)\$[\d.,+\- 0]*([a-zA-Z])""")

    /** The arguments a text takes, and how: "1s", "2d". Nothing of the kind in one with a loose %. */
    private fun arguments(text: String): Set<String> = argument.findAll(text).map { it.groupValues[1] + it.groupValues[2] }.toSet()

    @Test
    fun everyLanguageHasTheSameTexts() {
        for ((folder, other) in others) {
            assertEquals("$folder: twice", emptyList<String>(), other.twice)
            assertEquals("$folder: not translated", emptySet<String>(), english.strings.keys - english.fixed - other.strings.keys)
            assertEquals("$folder: not in English (or the same in all)", emptySet<String>(), other.strings.keys - (english.strings.keys - english.fixed))
            assertEquals("$folder: plurals not translated", emptySet<String>(), english.plurals.keys - other.plurals.keys)
            assertEquals("$folder: plurals not in English", emptySet<String>(), other.plurals.keys - english.plurals.keys)
        }
    }

    @Test
    fun everyLanguageTakesTheSameArguments() {
        for ((folder, other) in others) {
            for ((name, text) in other.strings) assertEquals("$folder: $name", arguments(english.strings.getValue(name)), arguments(text))
            for ((name, forms) in other.plurals) {
                val mine = english.plurals.getValue(name)
                assertTrue("$folder: $name", "other" in forms)
                for ((quantity, text) in forms) {
                    // "one" can say it in words: "This book" for "These %1$d books".
                    if (quantity == "one") assertTrue("$folder: $name, one", arguments(mine.getValue("other")).containsAll(arguments(text)))
                    else assertEquals("$folder: $name, $quantity", arguments(mine.getValue("other")), arguments(text))
                }
            }
        }
    }

    /** A loose "%" or a "%s" without its number would only be found on screen, as a crash. */
    @Test
    fun everyTextCanBeFormatted() {
        for ((folder, r) in others + ("values" to english)) {
            val all = r.strings.map { it.key to it.value } + r.plurals.flatMap { (k, v) -> v.values.map { k to it } }
            for ((name, text) in all) {
                val takes = arguments(text)
                if (takes.isEmpty() && name !in r.plurals) continue // shown as it is, never formatted
                assertFalse("$folder: $name has an argument without its number", Regex("""%[^%\d]""").containsMatchIn(text.replace("%%", "")))
                val most = takes.maxOfOrNull { it.dropLast(1).toInt() } ?: 0
                val args = Array<Any>(most) { i -> if ("${i + 1}d" in takes) 3 else "x" }
                try {
                    String.format(Locale.ROOT, text, *args)
                } catch (e: IllegalFormatException) {
                    throw AssertionError("$folder: $name: $text", e)
                }
            }
        }
    }

    /** Texts of a place that can't grow: the tiles of the reader menu, the mode buttons, the listening bar. */
    @Test
    fun shortTextsAreShort() {
        for ((folder, r) in others + ("values" to english)) {
            fun most(latin: Int, japanese: Int) = if (folder == "values-ja") japanese else latin
            val texts = r.strings + r.plurals.map { it.key to it.value.getValue("other").replace("%1\$d", "24") }
            for ((name, text) in texts) {
                val limit = when {
                    name.startsWith("tile_") -> most(13, 7)
                    name.startsWith("mode_short_") -> 10
                    name in messages -> 30
                    else -> continue
                }
                assertTrue("$folder: $name: \"$text\" is over $limit letters", text.length <= limit)
            }
        }
    }

    private val messages = listOf("preparing", "missing", "broken", "end", "timer", "no_engine", "not_installed", "language", "internet", "cant", "book_end").map { "listen_$it" }

    @Test
    fun englishIsWhole() {
        assertTrue("the messages of the listening bar", english.strings.keys.containsAll(messages))
        assertEquals(emptyList<String>(), english.twice)
        for ((name, forms) in english.plurals) assertEquals(name, setOf("one", "other"), forms.keys)
    }

    /** Settings, Android's own page of the app, and the build: one list. */
    @Test
    fun theListOfLanguagesIsTheSameEverywhere() {
        val tags = AppLanguage.Choice.entries.map { it.tag }.filter { it.isNotEmpty() }
        val config = File(ResFile.FOLDER, "xml/locales_config.xml").readText()
        assertEquals(tags, Regex("""android:name="([^"]+)"""").findAll(config).map { it.groupValues[1] }.toList())
        val build = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.exists() && "resourceConfigurations" in it.readText() }.readText()
        val kept = build.substringAfter("resourceConfigurations").substringAfter('(').substringBefore(')').split(',').map { it.trim(' ', '"') }
        assertEquals(tags.map { it.replace("-", "-r") }, kept)
        for (folder in others.keys) assertTrue(folder, folder.removePrefix("values-") in kept)
        // Each says which one it is (for its dates and numbers).
        assertEquals("en", english.strings["language_tag"])
        for ((folder, other) in others) assertEquals(folder.removePrefix("values-").replace("-r", "-"), other.strings["language_tag"])
    }

    // ---- which language ----

    @Test
    fun theChoiceIsWhatAndroidKeeps() {
        assertEquals(AppLanguage.Choice.SYSTEM, AppLanguage.of(emptyList()))
        assertEquals(AppLanguage.Choice.FRENCH, AppLanguage.of(listOf("fr")))
        assertEquals("chosen in Android's settings", AppLanguage.Choice.FRENCH, AppLanguage.of(listOf("fr-CA", "en")))
        assertEquals(AppLanguage.Choice.PORTUGUESE, AppLanguage.of(listOf("pt-BR")))
        assertEquals(AppLanguage.Choice.JAPANESE, AppLanguage.of(listOf("ja-JP")))
        assertEquals("one the app doesn't have", AppLanguage.Choice.SYSTEM, AppLanguage.of(listOf("nl")))
        for (c in AppLanguage.Choice.entries) assertEquals(c, AppLanguage.of(listOf(c.tag).filter { it.isNotEmpty() }))
    }

    @Test
    fun datesFollowTheTexts() {
        assertEquals("the country of the console, for its dates", Locale.UK, AppLanguage.shown("en", Locale.UK))
        assertEquals(Locale.CANADA_FRENCH, AppLanguage.shown("fr", Locale.CANADA_FRENCH))
        assertEquals("a console in Dutch: the texts are in English, the dates too", "en", AppLanguage.shown("en", Locale("nl", "NL")).toLanguageTag())
        assertEquals("pt-BR", AppLanguage.shown("pt-BR", null).toLanguageTag())
    }

    // ---- texts ----

    private class In(override val locale: Locale) : Words by EnglishWords {
        override fun datePattern(skeleton: String) = EnglishWords.datePattern(skeleton)
    }

    @Test
    fun numbersAreWrittenAsTheLanguageDoes() {
        val french = In(Locale.FRENCH)
        val time = UiText.Decimal(1.5)
        assertEquals("1.5", time.en)
        assertEquals("1,5", time.read(french))
        assertEquals("2", UiText.Decimal(2.0).en)
        assertEquals("1.5 GB", fileSize(3L shl 29).en)
        assertEquals("1,5 GB", fileSize(3L shl 29).read(french))
        assertEquals("340 KB", fileSize(340L shl 10).en)
        assertEquals("512 B", fileSize(512).en)
        assertEquals("38%", percent(38).en)
    }

    @Test
    fun aTextIsReadWithTheTextsInIt() {
        val t = ui(R.string.named_fact, "Komga", facts(uiCount(R.plurals.books, 1), null, uiCount(R.plurals.books, 12))!!)
        assertEquals("Komga: 1 book · 12 books", t.en)
        assertEquals("states only change when it does", t, ui(R.string.named_fact, "Komga", facts(uiCount(R.plurals.books, 1), uiCount(R.plurals.books, 12))!!))
        assertNull(facts(null, null))
        assertEquals("100 % real", plain("100 % real").en)
    }

    @Test
    fun aFailureSaysOnlyOurWords() {
        assertEquals("HTTP 500", said(R.string.why_http, 500).said.en)
        assertNull((java.io.IOException("EPIPE") as Throwable).said)
        assertEquals("after a sentence of ours, the system's own is better than nothing", "EPIPE", java.io.IOException("EPIPE").why().en)
    }

    // ---- "Recent updates" of the reading lists ----

    @Test
    fun listChangesAreKeptWithoutTheirLanguage() {
        val n = TrackNote("AniList", "Blue\tPeriod\n", TrackNote.Kind.CHAPTER, 47, completed = true)
        assertFalse('\n' in n.line)
        assertEquals("AniList: Blue Period  → ch. 47, completed", TrackNote.read(n.line).en)
        assertEquals("Hardcover: Dune → p. 12/300", TrackNote.read(TrackNote("Hardcover", "Dune", TrackNote.Kind.PAGE, 12, "300").line).en)
        assertEquals("Hardcover: Dune → read", TrackNote("Hardcover", "Dune", TrackNote.Kind.READ).text.en)
        assertEquals("MyAnimeList: S linked to T", TrackNote.read(TrackNote("MyAnimeList", "S", TrackNote.Kind.LINKED, of = "T").line).en)
        // Kept by an older version, as text.
        assertEquals("AniList: Blue Period → ch. 46", TrackNote.read("AniList: Blue Period → ch. 46").en)
    }
}
