package dev.thorreader.app.listen

import java.text.BreakIterator
import java.util.Locale

/**
 * The text of a chapter as it is read aloud. [ranks]: for each character of [text], how many letters of the chapter come before
 * it. [starts]: where its paragraphs and titles begin in [text]. [letters]: all the letters of the chapter.
 */
class SpokenText(val text: String, val ranks: IntArray, val starts: IntArray, val letters: Int)

/** What the voice says at once: the letters [from] until [until] of its chapter, which don't depend on the layout. */
class Sentence(val from: Int, val until: Int, val text: String, private val source: SpokenText, private val at: Int) {
    /** The letter of the chapter at (or just after) the character [offset] of [text]. */
    fun letterAt(offset: Int): Int = source.ranks[(at + offset).coerceIn(at, at + text.length - 1)].coerceIn(from, until - 1)
}

/** Cuts a chapter into sentences for Android's voice. Pure, unit-tested (VoiceTest). */
object Sentences {
    /** A paragraph or a title always ends its sentence. None is longer than [max] characters; what has no letters ("* * *") is left out. */
    fun of(t: SpokenText, locale: Locale, max: Int): List<Sentence> {
        val out = ArrayList<Sentence>()
        val cuts = BreakIterator.getSentenceInstance(locale)
        for ((i, start) in t.starts.withIndex()) {
            val end = t.starts.getOrElse(i + 1) { t.text.length }
            val paragraph = t.text.substring(start, end)
            cuts.setText(paragraph)
            var from = 0
            while (true) {
                val to = cuts.next()
                if (to == BreakIterator.DONE) break
                if (to < paragraph.length && (abbreviated(paragraph, from, to) || goesOn(paragraph, to))) continue
                add(out, t, start + from, start + to, max)
                from = to
            }
            add(out, t, start + from, end, max)
        }
        return out
    }

    private fun add(out: MutableList<Sentence>, t: SpokenText, start: Int, end: Int, max: Int) {
        var a = start
        while (a < end) {
            while (a < end && t.text[a].isWhitespace()) a++
            var b = end
            if (b - a > max) {
                b = t.text.lastIndexOf(' ', a + max).takeIf { it > a } ?: (a + max)
                if (Character.isLowSurrogate(t.text[b])) b--
            }
            var e = b
            while (e > a && t.text[e - 1].isWhitespace()) e--
            if (e > a) {
                val until = if (e < t.text.length) t.ranks[e] else t.letters
                if (until > t.ranks[a]) out += Sentence(t.ranks[a], until, t.text.substring(a, e), t, a)
            }
            a = b
        }
    }

    /** "“Really?” he said", "« Vraiment ? » dit-il": what follows at [at] is still the same sentence. */
    private fun goesOn(s: String, at: Int): Boolean =
        s[at].isLowerCase() || (s[at] in CLOSING && s.getOrNull(at + 1)?.isLetterOrDigit() != true)

    private const val CLOSING = "»”’)]?!:;,.…"

    /** "M. Dupont", "Mr. Hyde", "J. Verne": the full stop of a short form with a capital doesn't end the sentence. */
    private fun abbreviated(s: String, from: Int, to: Int): Boolean {
        var e = to
        while (e > from && s[e - 1].isWhitespace()) e--
        if (e == from || s[e - 1] != '.') return false
        val end = e - 1
        var a = end
        while (a > from && s[a - 1].isLetter()) a--
        val word = s.substring(a, end)
        return word.length in 1..3 && word[0].isUpperCase() && (word.length == 1 || word.none { it.lowercaseChar() in VOWELS })
    }

    private const val VOWELS = "aeiouyéèêàüöä"

    /** The sentence with the letter [letter], or the last one before it; -1 without any. */
    fun at(list: List<Sentence>, letter: Int): Int {
        var lo = 0
        var hi = list.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (list[mid].from <= letter) lo = mid else hi = mid - 1
        }
        return hi
    }
}

/** The place of a sentence, as it is saved: the same at every text size. */
data class VoicePlace(val chapter: Int, val letter: Int) {
    override fun toString() = "$PREFIX$chapter:$letter"

    companion object {
        private const val PREFIX = "voice:"

        /** Null: not such a place (one of a book's own audio, or a broken one). */
        fun parse(s: String?): VoicePlace? {
            val bits = s?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.split(':')?.takeIf { it.size == 2 } ?: return null
            val chapter = bits[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            return VoicePlace(chapter, bits[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null)
        }
    }
}
