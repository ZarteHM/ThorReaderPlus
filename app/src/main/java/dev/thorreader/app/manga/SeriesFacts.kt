package dev.thorreader.app.manga

import dev.thorreader.app.engine.MangaSeriesMap
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import kotlin.math.abs

/**
 * What AniList and MangaUpdates say of a manga series: its status, how many volumes there are, and its
 * other names (the library may have the French one). Pure (unit-tested); [MangaSeries] does the asking.
 * Only a work with exactly the series' name counts: a wrong total would show volumes that don't exist.
 */
internal object SeriesFacts {
    /** [volumes] and [chapters]: AniList mostly has them once a series has ended. */
    data class Work(
        val status: MangaSeriesMap.Status?, val chapters: Int?, val volumes: Int?,
        val english: String?, val romaji: String?, val year: Int?,
    )

    const val ANILIST_QUERY = "query(\$s:String){Page(perPage:8){media(search:\$s,type:MANGA,sort:SEARCH_MATCH)" +
        "{status chapters volumes format startDate{year} title{romaji english native} synonyms}}}"

    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("[\\u0300-\\u036f]"), "").lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    /** The work named [series] in AniList's answer, or null. */
    fun aniList(series: String, answer: String): Work? = runCatching {
        val media = JSONObject(answer).optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media")
        val want = norm(series)
        if (want.isEmpty()) return null
        // A work whose own title is the series beats one that only lists it as an alternative name
        // (AniList's top hit for "Blue Period" is "A Bitter Fruit"); the light novel adaptation
        // and one-shots never count; the comic (MANGA) before other formats.
        val all = media.objects().filter { it.optString("format") !in setOf("NOVEL", "ONE_SHOT") }
        fun titles(m: JSONObject) = m.optJSONObject("title").let { t -> listOf("english", "romaji", "native").mapNotNull { t?.str(it) } }
        fun synonyms(m: JSONObject) = m.optJSONArray("synonyms")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        fun List<JSONObject>.best() = firstOrNull { it.optString("format") == "MANGA" } ?: firstOrNull()
        val m = all.filter { x -> titles(x).any { norm(it) == want } }.best() ?: all.filter { x -> synonyms(x).any { norm(it) == want } }.best() ?: return null
        val title = m.optJSONObject("title")
        Work(
            MangaSeriesMap.status(m.str("status")), m.count("chapters"), m.count("volumes"),
            title?.str("english"), title?.str("romaji"), m.optJSONObject("startDate")?.count("year"),
        )
    }.getOrNull()

    /**
     * The id of the series called one of [names] in MangaUpdates' search answer, or null. Novels and fan
     * works share the name; [year] (AniList's start) tells apart two manga that do.
     */
    fun mangaUpdatesId(names: List<String>, year: Int?, answer: String): String? = runCatching {
        val want = names.map(::norm).filter { it.isNotEmpty() }.toSet()
        val works = JSONObject(answer).optJSONArray("results").objects().mapNotNull { r ->
            val rec = r.optJSONObject("record") ?: return@mapNotNull null
            if (rec.optString("type").lowercase() !in setOf("manga", "manhwa", "manhua")) return@mapNotNull null
            val began = rec.str("year")?.take(4)?.toIntOrNull()
            if (year != null && began != null && abs(year - began) > 2) return@mapNotNull null
            rec to r.str("hit_title")
        }
        val hit = works.firstOrNull { (rec, _) -> rec.str("title")?.let(::norm) in want } ?: works.firstOrNull { (_, h) -> h?.let(::norm) in want }
        hit?.first?.optLong("series_id")?.takeIf { it > 0 }?.toString()
    }.getOrNull()

    private val volumeLine = Regex("""(?m)^[\s*_]*(\d{1,4})\s+Volumes?\b""", RegexOption.IGNORE_CASE)

    /**
     * How many volumes a MangaUpdates series page counts. Its status is free text, one edition a line:
     * "27 Volumes (Complete)", then "18 Kanzenban Volumes (Complete)": the first edition is the one without a name.
     */
    fun mangaUpdatesVolumes(answer: String): Int? = runCatching {
        JSONObject(answer).str("status")?.let { volumeLine.find(it) }?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }.getOrNull()

    /**
     * Pages from Wikipedia's answer about several titles at once: the title asked for -> the page's own title and
     * its wikitext. Redirects are followed; a title without a page isn't there.
     */
    fun wikiPages(titles: List<String>, answer: String): Map<String, Pair<String, String>> {
        val query = runCatching { JSONObject(answer) }.getOrNull()?.optJSONObject("query") ?: return emptyMap()
        val moved = listOf("normalized", "redirects").map { k -> query.optJSONArray(k).objects().associate { it.optString("from") to it.optString("to") } }
        val texts = query.optJSONArray("pages").objects().mapNotNull { p ->
            val main = p.optJSONArray("revisions")?.optJSONObject(0)?.optJSONObject("slots")?.optJSONObject("main")
            main?.str("content")?.let { p.optString("title") to it }
        }.toMap()
        val out = LinkedHashMap<String, Pair<String, String>>()
        for (t in titles) {
            val end = moved.fold(t) { at, to -> to[at] ?: at }
            texts[end]?.let { out[t] = end to it }
        }
        return out
    }

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() }

    private fun JSONObject.count(k: String): Int? = optInt(k, 0).takeIf { it > 0 }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
