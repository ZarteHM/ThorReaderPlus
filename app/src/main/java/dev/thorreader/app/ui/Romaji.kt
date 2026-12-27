package dev.thorreader.app.ui

/**
 * Japanese typed in Latin letters: "toukyou" becomes とうきょう letter by letter. No kanji (that takes a dictionary).
 * Pure, unit-tested.
 */
object Romaji {
    /** What a letter gives: [out] is written, [pending] are the letters that still wait for the next one. */
    data class Step(val out: String, val pending: String)

    private val table: Map<String, String> = buildMap {
        fun row(start: String, kana: String) = "aiueo".forEachIndexed { i, v -> if (kana[i] != '.') put("$start$v", kana[i].toString()) }
        row("", "あいうえお"); row("k", "かきくけこ"); row("g", "がぎぐげご"); row("s", "さしすせそ"); row("z", "ざじずぜぞ")
        row("t", "たちつてと"); row("d", "だぢづでど"); row("n", "なにぬねの"); row("h", "はひふへほ"); row("b", "ばびぶべぼ")
        row("p", "ぱぴぷぺぽ"); row("m", "まみむめも"); row("r", "らりるれろ"); row("y", "や.ゆ.よ"); row("w", "わ...を")
        // A kana and a small one: "kya" きゃ, "sha" しゃ, "fa" ふぁ.
        fun small(start: String, kana: Char, vowels: String = "aiueo", after: String = "ゃぃゅぇょ") =
            vowels.forEachIndexed { i, v -> putIfAbsent("$start$v", "$kana${after[i]}") }
        for ((c, i) in "kgsztdnhbpmr".zip("きぎしじちぢにひびぴみり")) small("${c}y", i)
        put("shi", "し"); small("sh", 'し')
        put("chi", "ち"); small("ch", 'ち')
        put("ji", "じ"); small("j", 'じ'); small("jy", 'じ')
        put("fu", "ふ"); small("f", 'ふ', after = "ぁぃぅぇぉ")
        put("vu", "ゔ"); small("v", 'ゔ', after = "ぁぃぅぇぉ")
        put("tsu", "つ"); small("ts", 'つ', after = "ぁぃぅぇぉ")
        small("w", 'う', "ie", "ぃぇ")
        put("thi", "てぃ"); put("dhi", "でぃ"); put("twu", "とぅ"); put("dwu", "どぅ")
        for (x in "xl") {
            row("$x", "ぁぃぅぇぉ"); row("${x}y", "ゃ.ゅ.ょ")
            put("${x}tu", "っ"); put("${x}tsu", "っ")
        }
        put("nn", "ん"); put("n'", "ん"); put("-", "ー")
    }

    /** Letters that can still become a kana. */
    private val starts: Set<String> = table.keys.flatMapTo(HashSet()) { k -> (1 until k.length).map { k.take(it) } }

    /** Is [c] a letter of the romaji, after [pending]? */
    fun takes(c: Char, pending: String): Boolean = c in 'a'..'z' || c == '-' || c == '\'' && pending == "n"

    /** [c] typed after [pending]. */
    fun type(pending: String, c: Char): Step {
        val out = StringBuilder()
        var left = pending + c
        while (left.isNotEmpty()) {
            val kana = table[left]
            when {
                kana != null -> { out.append(kana); left = "" }
                left in starts -> break
                left[0] == 'n' -> { out.append('ん'); left = left.drop(1) }
                // "kka" っか, "tcha" っちゃ.
                left.length > 1 && (left[0] == left[1] || left.startsWith("tc")) && left[0] !in "aiueo" -> { out.append('っ'); left = left.drop(1) }
                else -> { out.append(left[0]); left = left.drop(1) }
            }
        }
        return Step(out.toString(), left)
    }

    /** Nothing more comes after [pending]: a last "n" is ん, other letters stay as they are. */
    fun end(pending: String): String = if (pending == "n") "ん" else pending

    fun katakana(s: String): String = buildString(s.length) { s.forEach { append(if (it in 'ぁ'..'ゖ') it + 0x60 else it) } }

    // ---- the other forms of a kana ----

    private val forms: List<String> = buildList {
        "かきくけこさしすせそたちてと".forEach { add("$it${it + 1}") }
        add("つっづ")
        "はひふへほ".forEach { add("$it${it + 1}${it + 2}") }
        add("うぅゔ")
        "あいえおやゆよわ".forEach { add("$it${it - 1}") }
    }

    /** The other forms of [c], the next one first: か gives が, は gives ば and ぱ, つ gives っ and づ. */
    fun variants(c: Char): List<Char> {
        val kata = c in 'ァ'..'ヶ'
        val hira = if (kata) c - 0x60 else c
        val all = forms.firstOrNull { hira in it } ?: return emptyList()
        val at = all.indexOf(hira)
        return (1 until all.length).map { all[(at + it) % all.length] }.map { if (kata) it + 0x60 else it }
    }
}
