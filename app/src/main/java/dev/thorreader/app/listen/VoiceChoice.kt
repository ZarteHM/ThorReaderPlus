package dev.thorreader.app.listen

import java.util.Locale

/** The language a book is read in. Pure, unit-tested (VoiceTest). */
object VoiceLanguage {
    /** The language codes of three letters, and the two-letter ones Android wants. */
    private val twoLetters: Map<String, String> by lazy {
        val out = HashMap<String, String>()
        for (l in Locale.getISOLanguages()) runCatching { out[Locale(l).isO3Language] = l }
        // The other three-letter codes of the same languages (ISO 639-2/B), as in some old files.
        out += mapOf(
            "fre" to "fr", "ger" to "de", "dut" to "nl", "chi" to "zh", "cze" to "cs", "gre" to "el", "rum" to "ro", "slo" to "sk",
            "ice" to "is", "per" to "fa", "wel" to "cy", "alb" to "sq", "arm" to "hy", "baq" to "eu", "geo" to "ka", "mac" to "mk", "may" to "ms",
        )
        out
    }

    /** The language of a book from its `dc:language` ("fr", "en_US", "fre"); null: none, or it can't be read. */
    fun of(tag: String?): Locale? {
        val clean = tag?.trim()?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
        val code = clean.substringBefore('-').lowercase(Locale.ROOT)
        val two = when (code.length) {
            2 -> code.takeIf { c -> twoLetters.values.any { it == c } || c in OLD }
            3 -> twoLetters[code]
            else -> null
        } ?: return null
        val rest = clean.substringAfter('-', "")
        return Locale.forLanguageTag(if (rest.isEmpty()) two else "$two-$rest").takeIf { it.language.isNotEmpty() } ?: Locale(two)
    }

    /** Codes that changed since: Java still knows them. */
    private val OLD = setOf("iw", "in", "ji", "he", "id", "yi")

    fun same(a: Locale, b: Locale): Boolean = a.language == b.language

    /** [wanted] without a country takes the one of the first of [mine] in that language: "en" is read as the reader has it. */
    fun withCountry(wanted: Locale, mine: List<Locale>): Locale =
        if (wanted.country.isNotEmpty() || wanted.script.isNotEmpty()) wanted
        else mine.firstOrNull { same(it, wanted) && it.country.isNotEmpty() }?.let { Locale(it.language, it.country) } ?: wanted
}

/** Android can overlook a store engine when it has no default. */
data class SpeechEngine(val packageName: String, val label: String, val system: Boolean) {
    companion object {
        fun pick(all: List<SpeechEngine>, saved: String?, default: String?): SpeechEngine? =
            all.firstOrNull { it.packageName == saved } ?: all.firstOrNull { it.packageName == default }
                ?: all.firstOrNull { it.system } ?: all.firstOrNull()
    }
}

data class NumberedVoice(val number: Int, val voice: VoiceInfo)

/** A voice of the speech engine. */
class VoiceInfo(val name: String, val locale: Locale, val online: Boolean, val installed: Boolean, val quality: Int = 0)

/** The voice to read with ([name]: null, the engine's own choice), or why there is none. Pure, unit-tested (VoiceTest). */
data class VoiceChoice(val name: String?, val problem: ListenMessage? = null) {
    companion object {
        /** A name stays saved even when it needs a connection we don't have today. */
        fun preferred(name: String?, language: Locale, all: List<VoiceInfo>, network: Boolean): VoiceInfo? =
            all.firstOrNull { it.name == name && VoiceLanguage.same(it.locale, language) && it.installed && (!it.online || network) }

        /** Number after sorting. Engines return a set, in no particular order. */
        fun numbered(wanted: Locale, all: List<VoiceInfo>): List<NumberedVoice> =
            all.filter { VoiceLanguage.same(it.locale, wanted) }
                .sortedWith(compareBy({ !it.installed }, { it.locale.country != wanted.country }, { it.online }, { -it.quality }, { it.name }))
                .mapIndexed { i, voice -> NumberedVoice(i + 1, voice) }

        /**
         * [chosen]: the one chosen in Android for the language. If it needs the internet or isn't installed, one of the same
         * language that is on the device, the same country first: the text of the book then stays there. Never another language.
         */
        fun of(chosen: VoiceInfo?, all: List<VoiceInfo>, network: Boolean): VoiceChoice {
            if (chosen == null || (chosen.installed && !chosen.online)) return VoiceChoice(chosen?.name)
            val here = all.filter { it.installed && !it.online && VoiceLanguage.same(it.locale, chosen.locale) }
                .sortedWith(compareBy({ it.locale.country != chosen.locale.country }, { -it.quality }, { it.name })).firstOrNull()
            return when {
                here != null -> VoiceChoice(here.name)
                !chosen.installed -> VoiceChoice(null, ListenMessage.NOT_INSTALLED)
                !network -> VoiceChoice(null, ListenMessage.INTERNET)
                else -> VoiceChoice(chosen.name)
            }
        }
    }
}
