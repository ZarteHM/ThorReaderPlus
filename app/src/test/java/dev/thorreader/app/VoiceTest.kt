package dev.thorreader.app

import dev.thorreader.app.engine.ChapterText
import dev.thorreader.app.listen.ListenMessage
import dev.thorreader.app.listen.Sentence
import dev.thorreader.app.listen.Sentences
import dev.thorreader.app.listen.TextMatch
import dev.thorreader.app.listen.SpeechEngine
import dev.thorreader.app.listen.VoiceChoice
import dev.thorreader.app.listen.VoiceInfo
import dev.thorreader.app.listen.VoiceLanguage
import dev.thorreader.app.listen.VoicePlace
import dev.thorreader.app.ui.voiceLanguageLabel
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** T30: the sentences Android's voice reads, where they are, its language and its voice. */
class VoiceTest {
    /** Paragraphs in lines of [width] characters; a word cut at "|" gets MuPDF's hyphen. [blocks]: MuPDF tells them apart. */
    private fun laid(paragraphs: List<String>, width: Int, blocks: Boolean = true): ChapterText {
        val b = ChapterText.Builder()
        var row = 0
        fun put(l: String) {
            val y = row++ * 12f
            b.line(0, y, y + 10f)
            var x = 0f
            l.codePoints().forEach { cp -> b.char(cp, x, y, x + 5f, y + 10f); x += 5f }
        }
        for (p in paragraphs) {
            if (blocks) b.block()
            var line = ""
            for (word in p.split(' ')) {
                val whole = word.replace("|", "")
                val room = width - if (line.isEmpty()) 0 else line.length + 1
                val cut = word.indexOf('|')
                if (whole.length <= room) line += (if (line.isEmpty()) "" else " ") + whole
                else if (cut in 1 until room) {
                    put((if (line.isEmpty()) "" else "$line ") + word.substring(0, cut) + "\u00AD")
                    line = word.substring(cut + 1).replace("|", "")
                } else {
                    if (line.isNotEmpty()) put(line)
                    line = whole
                }
            }
            put(line)
        }
        return b.build()
    }

    private val story = listOf(
        "The Tide", "\u201CIs it far?\u201D asked M. Dupont. Nobody an|swered him.", "* * *", "\u2014 It was extra|ordi|narily late. The end\u2026",
    )
    private val html = "<html><head><title>x</title></head><body><h1>The Tide</h1>" + story.drop(1).joinToString("") { "<p>${it.replace("|", "")}</p>" } + "</body></html>"

    private fun ChapterText.cut(max: Int = 4000, html: String? = null): List<Sentence> =
        Sentences.of(spoken(html?.let { paragraphs(it)!! }), Locale.ENGLISH, max)

    private val read = listOf(
        "The Tide", "\u201CIs it far?\u201D asked M. Dupont.", "Nobody answered him.", "\u2014 It was extraordinarily late.", "The end\u2026",
    )

    @Test
    fun titlesParagraphsAndSentences() {
        assertEquals("from MuPDF's blocks", read, laid(story, 200).cut().map { it.text })
        assertEquals("from the HTML, when nothing on the page tells", read, laid(story, 200, blocks = false).cut(html = html).map { it.text })
    }

    @Test
    fun aSentenceHasTheSameLettersInEveryLayout() {
        val one = laid(story, 200).cut()
        for (width in listOf(60, 30, 18, 12)) {
            for (blocks in listOf(true, false)) {
                val other = laid(story, width, blocks).cut(html = if (blocks) null else html)
                assertEquals("width $width", read, other.map { it.text })
                assertEquals(one.map { it.from to it.until }, other.map { it.from to it.until })
            }
        }
        assertTrue("they follow each other", one.zipWithNext().all { (a, b) -> a.until == b.from })
    }

    @Test
    fun theWordBeingSaidIsFoundOnItsLine() {
        val t = laid(listOf("One two three four five six."), 9, blocks = false)
        val s = t.cut().single()
        val lines = t.lines(s.from, s.until, whole = true)
        val total = lines.sumOf { it.chars }
        assertEquals("the full stop is marked too", 23, total)
        // "three" starts the second line: just what the page turn waits for.
        val at = s.letterAt(s.text.indexOf("three"))
        assertEquals(lines[0].chars.toFloat() / total, t.share(s.from, s.until, at), 0f)
        assertEquals(0f, t.share(s.from, s.until, s.letterAt(0)), 0f)
        assertTrue(t.share(s.from, s.until, s.letterAt(9999)) < 1f)
    }

    @Test
    fun aFrenchDialogue() {
        val t = laid(listOf("\u00AB Vraiment\u00A0? \u00BB dit-il. Elle rit\u00A0! Puis\u2026 rien."), 200)
        assertEquals(
            listOf("\u00AB Vraiment ? \u00BB dit-il.", "Elle rit !", "Puis\u2026 rien."),
            Sentences.of(t.spoken(), Locale.FRENCH, 4000).map { it.text },
        )
    }

    @Test
    fun aVeryLongSentenceIsCutBetweenWords() {
        val words = (1..300).joinToString(" ") { "word$it" }
        val cut = laid(listOf(words), 80).cut(max = 100)
        assertTrue(cut.all { it.text.length <= 100 })
        assertEquals(words, cut.joinToString(" ") { it.text })
        assertEquals("one word longer than that", 3, laid(listOf("a".repeat(250)), 300).cut(max = 100).size)
    }

    @Test
    fun aChapterWithoutLettersHasNoSentence() {
        assertEquals(0, laid(listOf("* * *", "\u2014"), 50).cut().size)
        assertEquals(0, ChapterText.Builder().build().cut().size)
    }

    @Test
    fun findingTheSentenceOfALetter() {
        val all = laid(story, 200).cut()
        for ((i, s) in all.withIndex()) {
            assertEquals(i, Sentences.at(all, s.from))
            assertEquals(i, Sentences.at(all, s.until - 1))
        }
        assertEquals("past the end", all.lastIndex, Sentences.at(all, 99999))
        assertEquals(-1, Sentences.at(emptyList(), 3))
    }

    @Test
    fun oneBrIsNotAParagraphTwoAre() {
        fun breaks(html: String) = ArrayList<Int>().also { TextMatch.scan(html, emptySet(), breaks = it) }.filter { it in 1..3 }
        assertEquals(emptyList<Int>(), breaks("<p>ab<br/>cd</p>"))
        assertEquals(listOf(2), breaks("<p>ab<br/><br/>cd</p>"))
        assertEquals(listOf(2), breaks("<p>ab</p><p>cd</p>"))
        assertEquals("inside a line", emptyList<Int>(), breaks("<p>ab<i>c</i>d</p>"))
    }

    @Test
    fun placesAreKept() {
        assertEquals(VoicePlace(12, 3456), VoicePlace.parse(VoicePlace(12, 3456).toString()))
        for (bad in listOf(null, "", "c.xhtml#s1", "voice:", "voice:1", "voice:a:2", "voice:-1:2", "voice:1:-2", "voice:1:2:3")) assertNull("$bad", VoicePlace.parse(bad))
    }

    @Test
    fun theLanguageOfABook() {
        fun of(tag: String?) = VoiceLanguage.of(tag)?.toLanguageTag()
        assertEquals("fr", of("fr"))
        assertEquals("fr-FR", of(" fr_FR "))
        assertEquals("en-US", of("EN-us"))
        assertEquals("old codes of three letters", listOf("fr", "fr", "de", "en"), listOf("fre", "fra", "ger", "eng").map(::of))
        for (bad in listOf(null, "", " ", "und", "mul", "zxx", "French", "xx", "?")) assertNull("$bad", of(bad))
        assertEquals("Book (French)", voiceLanguageLabel(false, VoiceLanguage.of("fr-CA")!!, Locale.UK))
        assertEquals("Device (English)", voiceLanguageLabel(true, Locale.UK, Locale.UK))
    }

    @Test
    fun aLanguageAloneTakesTheReadersCountry() {
        val mine = listOf(Locale.CANADA_FRENCH, Locale.UK)
        assertEquals(Locale.UK, VoiceLanguage.withCountry(Locale.ENGLISH, mine))
        assertEquals(Locale.CANADA_FRENCH, VoiceLanguage.withCountry(Locale.FRENCH, mine))
        assertEquals("its own stays", Locale.US, VoiceLanguage.withCountry(Locale.US, mine))
        assertEquals("never another language", Locale.GERMAN, VoiceLanguage.withCountry(Locale.GERMAN, mine))
    }

    @Test
    fun aStoreEngineWorksEvenWithoutAnAndroidDefault() {
        val store = SpeechEngine("store", "Store", false)
        val system = SpeechEngine("system", "System", true)
        val other = SpeechEngine("other", "Other", true)
        val all = listOf(store, system, other)
        assertEquals(store, SpeechEngine.pick(all, "store", "other"))
        assertEquals(other, SpeechEngine.pick(all, "gone", "other"))
        assertEquals(system, SpeechEngine.pick(all, null, "gone"))
        assertEquals(store, SpeechEngine.pick(listOf(store), "gone", ""))
        assertNull(SpeechEngine.pick(emptyList(), null, null))
    }

    @Test
    fun anOnlineVoiceCanBeChosenWhileConnected() {
        val local = VoiceInfo("local", Locale.FRANCE, false, true)
        val net = VoiceInfo("net", Locale.CANADA_FRENCH, true, true)
        val english = VoiceInfo("english", Locale.US, false, true)
        val missing = VoiceInfo("missing", Locale.FRANCE, false, false)
        val all = listOf(local, net, english, missing)
        fun pick(name: String?, network: Boolean = true) = VoiceChoice.preferred(name, Locale.FRANCE, all, network)
        assertEquals(net, pick("net"))
        assertEquals(local, pick("local", false))
        for (name in listOf(null, "gone", "english", "missing")) assertNull(pick(name))
        assertNull(pick("net", false))
        assertEquals(VoiceChoice("local"), VoiceChoice.of(net, all, false))
    }

    @Test
    fun voicesAreNumberedInTheSameOrderWhateverTheEngineSends() {
        val voices = listOf(
            VoiceInfo("missing", Locale.FRANCE, false, false),
            VoiceInfo("other", Locale.CANADA_FRENCH, false, true),
            VoiceInfo("english", Locale.US, false, true),
            VoiceInfo("net", Locale.FRANCE, true, true, 500),
            VoiceInfo("b", Locale.FRANCE, false, true),
            VoiceInfo("a", Locale.FRANCE, false, true),
            VoiceInfo("best", Locale.FRANCE, false, true, 400),
        )
        val list = VoiceChoice.numbered(Locale.FRANCE, voices)
        assertEquals(list, VoiceChoice.numbered(Locale.FRANCE, voices.reversed()))
        assertEquals(listOf("best", "a", "b", "net", "other", "missing"), list.map { it.voice.name })
        assertEquals((1..6).toList(), list.map { it.number })
    }

    @Test
    fun aVoiceOnTheDeviceIsPreferred() {
        fun v(name: String, locale: Locale, online: Boolean = false, installed: Boolean = true, quality: Int = 300) = VoiceInfo(name, locale, online, installed, quality)
        val net = v("net", Locale.FRANCE, online = true)
        val gone = v("gone", Locale.FRANCE, installed = false)
        val local = v("local", Locale.FRANCE)
        val canada = v("canada", Locale.CANADA_FRENCH, quality = 500)
        val english = v("english", Locale.UK)
        fun name(chosen: VoiceInfo?, vararg all: VoiceInfo, network: Boolean = true) = VoiceChoice.of(chosen, all.toList(), network)
        assertEquals(VoiceChoice("local"), name(local, canada, local))
        assertEquals("the same country first", VoiceChoice("local"), name(net, english, canada, net, local))
        assertEquals("else the same language", VoiceChoice("canada"), name(gone, english, canada, gone, network = false))
        assertEquals(VoiceChoice("net"), name(net, english, net))
        assertEquals(VoiceChoice(null, ListenMessage.INTERNET), name(net, english, net, network = false))
        assertEquals(VoiceChoice(null, ListenMessage.NOT_INSTALLED), name(gone, english, net, gone))
        assertEquals("an engine without a list", VoiceChoice(null), name(null))
    }

    @Test
    fun whatTheBarSays() {
        val opens = listOf("No speech engine", "Voice not installed", "Language not supported", "Voice needs internet")
        assertEquals(opens, ListenMessage.entries.filter { it.opens }.map { en(it.text) })
        assertTrue(ListenMessage.entries.filter { it.opens }.all { it.warning })
        assertEquals(listOf("End of audio", "End of book"), ListenMessage.entries.filter { it.ended }.map { en(it.text) })
    }
}
