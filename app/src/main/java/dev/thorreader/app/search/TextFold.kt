package dev.thorreader.app.search

import java.text.Normalizer

/**
 * Text as every search here compares it: capitals, accents and the shape of quotes don't count, "œ" is "oe" and "ß" is
 * "ss", katakana is hiragana, and full-width letters are the usual ones. Pure, unit-tested.
 */
object TextFold {
    fun of(s: String): String = if (isPlain(s)) s else Folded(s).string()

    /** [wanted] is already folded ([of]): once for a whole list. */
    fun has(text: String?, wanted: String): Boolean = text != null && of(text).contains(wanted)

    /** Nothing to change: most titles are looked at again at each letter typed. */
    private fun isPlain(s: String): Boolean = s.all { it < '\u0080' && it !in 'A'..'Z' }
}

/** [s] in the form that is compared; [from] tells which character of [s] each of its own comes from. */
internal class Folded(s: String) {
    private var out = CharArray(s.length + 16)
    var from = IntArray(s.length + 16)
        private set
    var length = 0
        private set

    init {
        for (i in s.indices) fold(s[i], i)
    }

    fun string() = String(out, 0, length)

    private fun add(c: Char, i: Int) {
        if (length == out.size) {
            out = out.copyOf(length * 2)
            from = from.copyOf(length * 2)
        }
        out[length] = c
        from[length++] = i
    }

    private fun fold(c: Char, i: Int) {
        when {
            c < '\u0080' -> add(if (c in 'A'..'Z') c + 32 else c, i)
            c == '’' || c == '‘' || c == 'ʼ' -> add('\'', i)
            c == '“' || c == '”' || c == '«' || c == '»' -> add('"', i)
            c == '–' || c == '—' || c == '‑' || c == '−' -> add('-', i)
            c == '\u00A0' || c == '\u202F' || c == '\u3000' -> add(' ', i)
            c == '\u00AD' || c == '\u200B' || c == '\uFEFF' -> Unit
            c == '\u0153' || c == '\u0152' -> { add('o', i); add('e', i) }
            c == 'æ' || c == 'Æ' -> { add('a', i); add('e', i) }
            c == 'ß' || c == 'ẞ' -> { add('s', i); add('s', i) }
            // Latin, Greek and Cyrillic letters lose their accents. (Not kana: か and が are two letters.)
            c < '\u2000' && c.isLetter() -> for (d in Normalizer.normalize(c.toString(), Normalizer.Form.NFD)) {
                if (Character.getType(d) != Character.NON_SPACING_MARK.toInt()) add(d.lowercaseChar(), i)
            }
            c in '\u0300'..'\u036F' -> Unit
            c in 'ァ'..'ヶ' || c == 'ヽ' || c == 'ヾ' -> add(c - 0x60, i)
            // Full-width "！" to "～".
            c in '\uFF01'..'\uFF5E' -> fold(c - 0xFEE0, i)
            else -> add(c.lowercaseChar(), i)
        }
    }
}
