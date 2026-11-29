package dev.thorreader.app.metadata

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).takeIf { it.isNotBlank() && it != "null" }

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

private fun fmtNum(f: Float) = if (f == f.toLong().toFloat()) f.toLong().toString() else f.toString()

// ---- MangaUpdates (manga, no key) ---------------------------------------------------------

/**
 * MangaUpdates (Baka-Updates): manga, manhwa and manhua, with good volume / status info. Its
 * public API needs no account; its rules ask for credit (shown in Settings and Edit info) and
 * gentle spacing between requests (see [Http]).
 */
object MangaUpdates {
    const val SEARCH_URL = "https://api.mangaupdates.com/v1/series/search"

    fun searchBody(term: String): String = JSONObject().put("search", term).put("perpage", 10).toString()

    fun seriesUrl(id: String) = "https://api.mangaupdates.com/v1/series/$id"

    /** "Manga" -> Japan, "Manhwa" -> Korea, "Manhua" -> China; null for the rest. */
    private fun country(type: String?): String? = when (type?.lowercase()) {
        "manga", "doujinshi" -> "JP"
        "manhwa" -> "KR"
        "manhua" -> "CN"
        else -> null
    }

    fun parse(json: String, q: Query): List<Candidate> {
        val results = JSONObject(json).optJSONArray("results").objects()
        return results.mapNotNull { r ->
            val rec = r.optJSONObject("record") ?: return@mapNotNull null
            val id = rec.optLong("series_id").takeIf { it > 0 }?.toString() ?: return@mapNotNull null
            val title = rec.str("title") ?: return@mapNotNull null
            // hit_title = the name that matched (often the English one, "Ghost in the Shell").
            val hit = r.str("hit_title")
            val type = rec.str("type")
            var score = maxOf(Match.similarity(q.name, title), hit?.let { Match.similarity(q.name, it) * 0.97f } ?: 0f)
            when (type?.lowercase()) {
                "manga", "manhwa", "manhua" -> score += 0.03f
                "doujinshi" -> score -= 0.25f // fan works share the series' name
                "novel", "artbook", "drama cd" -> score -= 0.3f
            }
            val year = rec.str("year")?.take(4)?.toIntOrNull()
            score += 0.05f * (Match.yearScore(q.year, year) - 0.5f)
            val display = hit?.takeIf { Match.similarity(q.name, it) >= Match.similarity(q.name, title) } ?: title
            Candidate(
                source = "MangaUpdates", id = id, title = display, series = display,
                number = q.volume ?: q.issue,
                genres = Genres.normalize(rec.optJSONArray("genres").objects().mapNotNull { it.str("genre") }, trusted = true),
                description = cleanMarkdown(rec.str("description")),
                year = year,
                coverUrl = rec.optJSONObject("image")?.optJSONObject("url")?.let { it.str("original") ?: it.str("thumb") },
                isManga = type?.lowercase() in setOf("manga", "manhwa", "manhua", "doujinshi"),
                country = country(type),
                score = Match.clamp(score),
                altNames = listOfNotNull(title, hit).distinct(),
            )
        }.sortedByDescending { it.score }
    }

    /** Authors, artists, the original publisher and the full description from a series page. */
    fun withDetails(c: Candidate, json: String): Candidate {
        val o = JSONObject(json)
        val people = o.optJSONArray("authors").objects()
        // Writers first, then artists ("SHIROW Masamune" -> "Shirow Masamune").
        val authors = (people.filter { it.str("type") == "Author" } + people.filter { it.str("type") == "Artist" })
            .mapNotNull { it.str("name")?.let(::personName) }.distinct()
        val publishers = o.optJSONArray("publishers").objects()
        val publisher = (publishers.firstOrNull { it.str("type") == "Original" } ?: publishers.firstOrNull())?.str("publisher_name")
        val genres = o.optJSONArray("genres").objects().mapNotNull { it.str("genre") }
        val associated = o.optJSONArray("associated").objects().mapNotNull { it.str("title")?.trim() }
        return c.copy(
            altNames = (c.altNames + associated).distinct(),
            authors = authors.ifEmpty { c.authors },
            publisher = publisher ?: c.publisher,
            genres = Genres.normalize(genres, trusted = true).ifEmpty { c.genres },
            description = cleanMarkdown(o.str("description")) ?: c.description,
            year = o.str("year")?.take(4)?.toIntOrNull() ?: c.year,
            coverUrl = o.optJSONObject("image")?.optJSONObject("url")?.let { it.str("original") ?: it.str("thumb") } ?: c.coverUrl,
        )
    }

    /** MangaUpdates writes family names in capitals: "SHIROW Masamune" -> "Shirow Masamune". */
    fun personName(s: String): String = s.trim().split(Regex("\\s+")).joinToString(" ") { w ->
        if (w.length > 1 && w.all { !it.isLetter() || it.isUpperCase() }) w.lowercase().replaceFirstChar { it.uppercase() } else w
    }

    /**
     * Its descriptions are Markdown with lists of shop links at the end: keep the story text,
     * drop the paragraphs that are mostly links, unwrap the remaining links.
     */
    fun cleanMarkdown(s: String?): String? {
        if (s.isNullOrBlank()) return null
        val link = Regex("""\[([^\]]*)]\((?:[^()]|\([^)]*\))*\)""")
        val paragraphs = s.replace("\r", "").split(Regex("\\n\\s*\\n"))
            .filter { p -> link.findAll(p).count() < 2 }
            .map { p -> p.replace(link, "$1").replace(Regex("(?m)^#+\\s*"), "").replace("**", "").replace("__", "").trim() }
            .filter { it.isNotEmpty() }
        return cleanDescription(paragraphs.joinToString("\n\n"))
    }
}

// ---- Metron (comics, the user's own API token) -------------------------------------------

/**
 * Metron (metron.cloud): a free, community comic database (CC BY-SA). Each person makes a free
 * account and uses its API token ("Authorization: Bearer"). About 20 requests a minute.
 * Series by name, then the issue by series + number, then the issue's credits and story.
 */
object Metron {
    private const val BASE = "https://metron.cloud/api"

    fun auth(token: String) = mapOf("Authorization" to "Bearer $token")

    fun seriesSearch(name: String) = "$BASE/series/?name=${enc(name)}"

    fun issueSearch(seriesId: String, number: String) = "$BASE/issue/?series_id=${enc(seriesId)}&number=${enc(number)}"

    fun issueDetails(issueId: String) = "$BASE/issue/${enc(issueId)}/"

    /** "Saga (2012)" -> "Saga": the list shows the start year after the name. */
    private fun bareName(display: String): String = display.replace(Regex("""\s*\(\d{4}\)\s*$"""), "").trim()

    fun parseSeries(json: String, q: Query): List<Candidate> {
        val results = JSONObject(json).optJSONArray("results").objects()
        return results.mapNotNull { s ->
            val id = s.optLong("id").takeIf { it > 0 }?.toString() ?: return@mapNotNull null
            val display = s.str("series") ?: s.str("name") ?: return@mapNotNull null
            val name = bareName(display)
            val year = if (s.isNull("year_began")) null else s.optInt("year_began").takeIf { it > 0 }
            val count = s.optInt("issue_count", 0)
            val publisher = s.optJSONObject("publisher")?.str("name")
            var score = Match.similarity(q.name, name) * 0.75f + 0.15f * Match.yearScore(q.year, year)
            val issue = q.issue
            if (issue != null && count > 0) score += if (issue <= count) 0.1f else -0.15f
            if (q.publisher != null && publisher != null && Match.similarity(q.publisher, publisher) > 0.8f) score += 0.05f
            Candidate(
                source = "Metron", id = id,
                title = name + (issue?.let { " #" + fmtNum(it) } ?: ""), series = name, number = issue,
                year = year, publisher = publisher, isManga = false, score = Match.clamp(score),
            )
        }.sortedWith(
            // "v1" in the file name: among equally good matches, the earliest series (volume 1).
            compareByDescending<Candidate> { it.score }.thenBy { if (q.volume == 1f) it.year ?: 9999 else 0 },
        )
    }

    fun firstIssueId(json: String): String? =
        JSONObject(json).optJSONArray("results")?.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 }?.toString()

    /** Writers then artists, story arc, genres, description, cover and date from an issue. */
    fun withDetails(c: Candidate, json: String): Candidate {
        val o = JSONObject(json)
        val writers = ArrayList<String>()
        val artists = ArrayList<String>()
        o.optJSONArray("credits").objects().forEach { cr ->
            val name = cr.str("creator") ?: return@forEach
            val roles = cr.optJSONArray("role").objects().mapNotNull { it.str("name")?.lowercase() }
            if (roles.any { "writer" in it || "story" in it || "script" in it }) writers += name
            if (roles.any { "artist" in it || "penciller" in it || "penciler" in it }) artists += name
        }
        val series = o.optJSONObject("series")
        val genres = series?.optJSONArray("genres").objects().mapNotNull { it.str("name") }
        val arc = o.optJSONArray("arcs").objects().firstNotNullOfOrNull { it.str("name") }
        return c.copy(
            authors = (writers + artists).distinct().ifEmpty { c.authors },
            storyArc = arc ?: c.storyArc,
            genres = (c.genres + Genres.normalize(genres, trusted = true)).distinct(),
            description = cleanDescription(o.str("desc")) ?: c.description,
            year = o.str("cover_date")?.take(4)?.toIntOrNull() ?: c.year,
            publisher = o.optJSONObject("publisher")?.str("name") ?: c.publisher,
            coverUrl = o.str("image") ?: c.coverUrl,
            series = series?.str("name") ?: c.series,
        )
    }
}
