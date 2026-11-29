package dev.thorreader.app.metadata

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * One volume of a manga series, from Open Library (no key). Manga sources (AniList,
 * MangaUpdates) know the series, not its volumes; Open Library lists the volumes themselves
 * ("Chainsaw Man, Vol. 5", "Koukaku Kidoutai 1.5: Human-Error Processer") with their own
 * year, cover, ISBN and subtitle. Only a title naming the series AND that exact number counts
 * (1.5 is not 1, 15 or 2015). Pure (unit-tested).
 */
object OpenLibraryVolumes {
    data class Hit(
        val title: String,
        val subtitle: String?,
        val year: Int?,
        val coverUrl: String?,
        val isbn: String?,
        val workKey: String?,
    )

    private const val FIELDS = "key,title,subtitle,first_publish_year,isbn,cover_i,series_name,series_position"

    private fun fmt(f: Float) = if (f == f.toLong().toFloat()) f.toLong().toString() else f.toString()

    fun search(series: String, number: Float): String =
        "https://openlibrary.org/search.json?q=" + URLEncoder.encode("$series ${fmt(number)}", "UTF-8") + "&limit=10&fields=$FIELDS"

    private fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}.]+"""), " ").replace(Regex("""\s+"""), " ").trim()

    private fun numberRegex(number: Float) = Regex("""(?<![\d.])0*${Regex.escape(fmt(number))}(?![\d]|\.\d)""")

    /** [number] as a whole token: "1.5" in "ghost in the shell 1.5", but not "1" in it. */
    fun hasNumber(title: String, number: Float): Boolean = numberRegex(number).containsMatchIn(norm(title))

    /** The volume of [names] (the series' name and other names) numbered [number], or null. */
    fun pick(json: String, names: List<String>, number: Float): Hit? {
        val wanted = names.map(::norm).filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return null
        val noise = setOf("vol", "vol.", "volume", "tome", "t", "t.", "no", "no.")
        val docs = JSONObject(json).optJSONArray("docs") ?: return null
        val scored = (0 until docs.length()).mapNotNull { i ->
            val d = docs.optJSONObject(i) ?: return@mapNotNull null
            val title = d.str("title") ?: return@mapNotNull null
            val t = norm(title)
            val name = wanted.filter { t.startsWith(it) || " $it " in " $t " }.maxByOrNull { it.length } ?: return@mapNotNull null
            val positions = d.optJSONArray("series_position").strings().mapNotNull { it.trim().toFloatOrNull() }
            val position = number in positions
            if (!hasNumber(title, number) && !position) return@mapNotNull null
            // Words besides the series, the number and "vol": a calendar or an art book has many.
            val extra = t.replace(name, " ").replace(numberRegex(number), " ").split(' ').count { it.isNotBlank() && it !in noise }
            val hit = Hit(
                title = title,
                subtitle = d.str("subtitle"),
                year = if (d.isNull("first_publish_year")) null else d.optInt("first_publish_year").takeIf { it > 0 },
                coverUrl = if (d.isNull("cover_i")) null else "https://covers.openlibrary.org/b/id/${d.optLong("cover_i")}-L.jpg",
                isbn = d.optJSONArray("isbn").strings().firstOrNull(),
                workKey = d.str("key"),
            )
            Triple(hit, position, extra)
        }
        return scored.sortedWith(
            compareByDescending<Triple<Hit, Boolean, Int>> { it.second }
                .thenBy { it.third }
                .thenByDescending { it.first.coverUrl != null }
                .thenBy { it.first.year ?: 9999 },
        ).firstOrNull()?.takeIf { it.second || it.third <= 4 }?.first
    }

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() && it != "null" }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
}
