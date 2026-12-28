package dev.thorreader.app.tracking

import dev.thorreader.app.data.SeriesRename
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.ui
import kotlin.math.ceil
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject

/** The reading lists the app can update. */
enum class Service(val label: String) { ANILIST("AniList"), MAL("MyAnimeList"), HARDCOVER("Hardcover") }

/**
 * A change made on a list, for "Recent updates". Kept as [line], which is no text: it is read in the
 * language of the moment. (Before languages, whole English lines were kept: they show as they are.)
 */
data class TrackNote(val service: String, val title: String, val kind: Kind, val n: Int = 0, val of: String = "", val completed: Boolean = false) {
    enum class Kind { VOLUME, CHAPTER, PAGE, READ, LINKED }

    /** Where the list is now: "ch. 47, completed". */
    val what: UiText get() {
        val place = when (kind) {
            Kind.VOLUME -> ui(R.string.track_volume, n)
            Kind.CHAPTER -> ui(R.string.track_chapter, n)
            Kind.PAGE -> ui(R.string.track_page, n, of)
            Kind.READ -> ui(R.string.track_read)
            Kind.LINKED -> plain(of)
        }
        return if (completed) facts(place, ui(R.string.track_completed), between = ", ")!! else place
    }

    val text: UiText get() =
        if (kind == Kind.LINKED) ui(R.string.track_linked, service, title, of)
        else ui(R.string.track_line, service, title, what)

    val line: String get() = listOf(MARK, kind.name, service, title, n, of, completed).joinToString("\t") { it.toString().replace(BREAKS, " ") }

    companion object {
        private const val MARK = "#1"
        private val BREAKS = Regex("[\\t\\n\\r]")

        fun read(line: String): UiText {
            val f = line.split('\t')
            val kind = Kind.entries.firstOrNull { it.name == f.getOrNull(1) }
            if (f.size != 7 || f[0] != MARK || kind == null) return plain(line)
            return TrackNote(f[2], f[3], kind, f[4].toIntOrNull() ?: 0, f[5], f[6] == "true").text
        }
    }
}

/** Where a list entry stands, in the app's own words (each service has its own names). */
enum class ListStatus { PLANNING, READING, COMPLETED, PAUSED, DROPPED, REREADING }

/** A list entry on a service: how far the user is. Null numbers = unknown / not set. */
data class Entry(val status: ListStatus?, val chapters: Int, val volumes: Int)

/** A work found on a service: its id there and what it calls it. */
data class Work(
    val service: Service,
    val id: Long,
    val title: String,
    val altTitles: List<String> = emptyList(),
    /** Total chapters / volumes (manga), or pages (Hardcover), when the service knows them. */
    val chapters: Int? = null,
    val volumes: Int? = null,
    val pages: Int? = null,
    /** AniList also gives the MyAnimeList id of the same manga. */
    val malId: Long? = null,
    val year: Int? = null,
    val authors: List<String> = emptyList(),
)

/** What a closed manga book means for the list: [count] chapters or volumes read. */
data class MangaUpdate(val byVolume: Boolean, val count: Int, val finishedThis: Boolean)

/** What a closed book means for Hardcover. */
data class BookUpdate(val pages: Int, val finished: Boolean)

/**
 * The rules, without any network (unit-tested). The list only ever moves forward: re-reading an
 * old volume, or reading out of order, never lowers what the site says.
 */
object TrackLogic {
    /**
     * The lines to add to those [saved] for the series that changed their name: the link of the old one, or its "Not tracked", where the
     * new one has none. The old ones stay.
     */
    fun carried(saved: Map<String, *>, renamed: List<SeriesRename>): Map<String, String> = buildMap {
        for (r in renamed) {
            val links = Service.entries.mapNotNull { s -> (saved["link_${s.name}_m:${r.from}"] as? String)?.let { "link_${s.name}_m:${r.to}" to it } }.filter { it.first !in saved }
            putAll(links)
            if (links.isNotEmpty() && "name_m:${r.to}" !in saved) put("name_m:${r.to}", r.name)
        }
    }

    /** Read to here counts as finished, even if the very last page wasn't turned to. */
    const val DONE_AT = 0.97f

    /**
     * Volume / chapter [unit] closed at [progress] (0..1), [completed] when the library marks it
     * read. Null when it says nothing (opened, nothing read, no number).
     */
    fun mangaUpdate(unit: MangaUnits.Unit, progress: Float, completed: Boolean): MangaUpdate? {
        val byVolume = unit.kind == MangaUnits.Kind.VOLUME
        val number = (if (byVolume) unit.volume else unit.chapter) ?: return null
        val done = completed || progress >= DONE_AT
        val count = if (done) floor(number).toInt() else ceil(number).toInt() - 1
        if (count <= 0) return null
        return MangaUpdate(byVolume, count, done)
    }

    /**
     * The entry to write after [u], given what the site has ([current], null = not on the list)
     * and the work's totals. Null = nothing to change.
     */
    fun nextMangaEntry(u: MangaUpdate, current: Entry?, work: Work): Entry? {
        val had = if (u.byVolume) current?.volumes ?: 0 else current?.chapters ?: 0
        val total = if (u.byVolume) work.volumes else work.chapters
        val count = if (total != null && total > 0) u.count.coerceAtMost(total) else u.count
        val status = current?.status
        if (count <= had && status != null && status != ListStatus.PLANNING) return null
        val newCount = maxOf(count, had)
        val newStatus = when {
            total != null && total > 0 && newCount >= total && u.finishedThis -> ListStatus.COMPLETED
            status == ListStatus.REREADING -> ListStatus.REREADING
            status == ListStatus.COMPLETED -> return null // finished before; a re-read isn't guessed
            else -> ListStatus.READING
        }
        return if (u.byVolume) {
            Entry(newStatus, current?.chapters ?: 0, newCount)
        } else {
            Entry(newStatus, newCount, current?.volumes ?: 0)
        }
    }

    /** A book closed at [progress]: the pages read out of [pages] (its edition on Hardcover). */
    fun bookUpdate(progress: Float, completed: Boolean, pages: Int): BookUpdate? {
        val done = completed || progress >= DONE_AT
        if (!done && progress <= 0.005f) return null
        val read = if (done) pages else (progress * pages).toInt()
        return BookUpdate(read.coerceAtLeast(0), done)
    }

    // ---- matching a series / book to a work ------------------------------------------------------

    /** Lower case, letters and digits only ("Witch Hat Atelier!" -> "witchhatatelier"). */
    fun norm(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Words that name an edition or a part of a story, not the work: a library calls a series
     * "Clear Card Arc", "Édition Perfect" or "Kanzenban" where the sites say "Clear Card-hen" or
     * nothing. Numbers are never dropped ("Part 2" keeps the 2).
     */
    private val QUALIFIERS = setOf(
        "arc", "hen", "saga", "part", "season", "edition", "perfect", "deluxe", "kanzenban",
        "integrale", "omnibus", "collector", "ultimate", "tome",
    )

    /** Japanese "arc" written after a title (クリアカード編). */
    private val CJK_ARC = Regex("""\s*[編篇]\s*$""")

    /** The title's words (accents, punctuation and "the / a / of / vol" gone), qualifiers out
     *  unless the title is nothing else ("Saga" stays "saga"). */
    private fun words(s: String): List<String> {
        val all = dev.thorreader.app.metadata.Match.norm(s.replace(CJK_ARC, "")).split(' ').filter { it.isNotEmpty() }
        return all.filter { it !in QUALIFIERS }.ifEmpty { all }
    }

    /** Same work, spelled differently: "Card Captor Sakura - Clear Card Arc" = "Cardcaptor Sakura: Clear Card-hen". */
    fun key(s: String): String = words(s).joinToString("")

    /** The numbers in a title: "Ghost in the Shell 2" must never be linked to "Ghost in the Shell". */
    private fun numbers(s: String): Set<String> =
        dev.thorreader.app.metadata.Match.norm(s).split(' ').filter { w -> w.isNotEmpty() && w.all { it.isDigit() } }.toSet()

    /** 0..1: how sure we are that a site's title is [name]. 1 = the same words; 0 = different numbers. */
    fun titleScore(name: String, title: String): Float {
        if (numbers(name) != numbers(title)) return 0f
        val a = key(name)
        if (a.isEmpty()) return 0f
        if (a == key(title)) return 1f
        return dev.thorreader.app.metadata.Match.similarity(words(name).joinToString(" "), words(title).joinToString(" "))
    }

    /** The best of a work's titles (romaji, English, native, synonyms). */
    fun score(name: String, w: Work): Float = (listOf(w.title) + w.altTitles).maxOf { titleScore(name, it) }

    /** Linked without asking at or above this; below, the series waits under "To link". */
    const val AUTO_LINK = 0.9f

    /** A fuzzy best must lead the next work by this much (two close sequels: ask). */
    private const val LEAD = 0.1f

    /**
     * What to search a site for, best first: the name, the name without its edition / arc words,
     * then the title before " - " or ":" ("Cardcaptor Sakura - Clear Card Arc" -> "Cardcaptor
     * Sakura - Clear Card" -> "Cardcaptor Sakura"). A site's search finds nothing for a name with
     * a word it doesn't know; the scoring decides which result is the series.
     */
    fun searchTerms(name: String): List<String> {
        val full = name.trim()
        val noBrackets = full.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim()
        val tokens = noBrackets.split(Regex("""\s+"""))
        val noQualifiers = tokens.dropLastWhile { t ->
            val w = t.lowercase().trim('-', '–', ':', ',', '.')
            w.isEmpty() || w in QUALIFIERS || w.endsWith("-hen")
        }.joinToString(" ").trimEnd('-', '–', ':', ' ').replace(CJK_ARC, "")
        val main = noQualifiers.split(Regex("""\s+[-–—]\s+|\s*:\s+""")).first().trim()
        return listOf(full, noBrackets, noQualifiers, main).filter { key(it).length >= 3 }.distinct()
    }

    /**
     * The work that is [name], or null: a title the same once spelling, punctuation and edition
     * words are set aside, or a near-identical one (typos, a missing word) clearly ahead of the
     * others. An uncertain guess is never used to change someone's list: it waits under "To link".
     * Several works with the very same title (editions of a book): [author] picks one.
     */
    fun bestMatch(name: String, works: List<Work>, author: String? = null): Work? {
        val ranked = rank(name, works)
        val (top, topScore) = ranked.firstOrNull() ?: return null
        if (topScore < AUTO_LINK) return null
        if (topScore >= 1f) {
            val same = ranked.filter { it.second >= 1f }.map { it.first }
            if (same.size == 1 || author.isNullOrBlank()) return top
            val a = norm(author.substringBefore(',').substringBefore(';'))
            return same.firstOrNull { w -> w.authors.any { norm(it).contains(a) || a.contains(norm(it)) } } ?: top
        }
        val second = ranked.getOrNull(1)?.second ?: 0f
        return top.takeIf { topScore - second >= LEAD }
    }

    /** [works] best first, with their score; one entry per work (searches overlap). */
    fun rank(name: String, works: List<Work>): List<Pair<Work, Float>> =
        works.distinctBy { it.service to it.id }.map { it to score(name, it) }.sortedByDescending { it.second }

    // ---- AniList ---------------------------------------------------------------------------------

    fun aniStatus(s: String?): ListStatus? = when (s) {
        "CURRENT" -> ListStatus.READING
        "PLANNING" -> ListStatus.PLANNING
        "COMPLETED" -> ListStatus.COMPLETED
        "DROPPED" -> ListStatus.DROPPED
        "PAUSED" -> ListStatus.PAUSED
        "REPEATING" -> ListStatus.REREADING
        else -> null
    }

    fun aniStatusName(s: ListStatus): String = when (s) {
        ListStatus.READING -> "CURRENT"
        ListStatus.PLANNING -> "PLANNING"
        ListStatus.COMPLETED -> "COMPLETED"
        ListStatus.DROPPED -> "DROPPED"
        ListStatus.PAUSED -> "PAUSED"
        ListStatus.REREADING -> "REPEATING"
    }

    /** AniList's search answer (Page.media) as works. */
    fun parseAniSearch(json: String): List<Work> {
        val media = JSONObject(json).optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media") ?: return emptyList()
        return (0 until media.length()).map { aniWork(media.getJSONObject(it)) }
    }

    fun aniWork(m: JSONObject): Work {
        val t = m.optJSONObject("title") ?: JSONObject()
        val titles = listOfNotNull(t.str("english"), t.str("romaji"), t.str("native"))
        return Work(
            Service.ANILIST, m.optLong("id"),
            titles.firstOrNull() ?: "?",
            altTitles = titles.drop(1) + m.optJSONArray("synonyms").strings(),
            chapters = m.int("chapters"), volumes = m.int("volumes"),
            malId = m.optLong("idMal").takeIf { !m.isNull("idMal") && it > 0 },
            year = m.optJSONObject("startDate")?.int("year"),
        )
    }

    /** The viewer's entry in AniList's Media answer (mediaListEntry), or null. */
    fun parseAniEntry(json: String): Pair<Work, Entry?>? {
        val m = JSONObject(json).optJSONObject("data")?.optJSONObject("Media") ?: return null
        val e = m.optJSONObject("mediaListEntry")
        val entry = e?.let { Entry(aniStatus(it.str("status")), it.optInt("progress"), it.optInt("progressVolumes")) }
        return aniWork(m) to entry
    }

    // ---- MyAnimeList -----------------------------------------------------------------------------

    fun malStatus(s: String?, rereading: Boolean = false): ListStatus? = when (s) {
        "reading" -> ListStatus.READING
        "completed" -> if (rereading) ListStatus.REREADING else ListStatus.COMPLETED
        "on_hold" -> ListStatus.PAUSED
        "dropped" -> ListStatus.DROPPED
        "plan_to_read" -> ListStatus.PLANNING
        else -> null
    }

    fun malStatusName(s: ListStatus): String = when (s) {
        ListStatus.READING -> "reading"
        ListStatus.COMPLETED, ListStatus.REREADING -> "completed"
        ListStatus.PAUSED -> "on_hold"
        ListStatus.DROPPED -> "dropped"
        ListStatus.PLANNING -> "plan_to_read"
    }

    /** A MyAnimeList manga (GET /v2/manga/{id}) with the user's list status. */
    fun parseMalManga(json: String): Pair<Work, Entry?> {
        val m = JSONObject(json)
        val alt = m.optJSONObject("alternative_titles")
        val work = Work(
            Service.MAL, m.optLong("id"), m.str("title") ?: "?",
            altTitles = listOfNotNull(alt?.str("en"), alt?.str("ja")) + (alt?.optJSONArray("synonyms").strings()),
            chapters = m.int("num_chapters")?.takeIf { it > 0 }, volumes = m.int("num_volumes")?.takeIf { it > 0 },
        )
        val s = m.optJSONObject("my_list_status")
        val entry = s?.let {
            Entry(malStatus(it.str("status"), it.optBoolean("is_rereading")), it.optInt("num_chapters_read"), it.optInt("num_volumes_read"))
        }
        return work to entry
    }

    // ---- Hardcover -------------------------------------------------------------------------------

    /** Hardcover's search answer (search.results, a Typesense result) as works. */
    fun parseHardcoverSearch(json: String): List<Work> {
        val results = JSONObject(json).optJSONObject("data")?.optJSONObject("search")?.opt("results") ?: return emptyList()
        val obj = when (results) {
            is JSONObject -> results
            is String -> runCatching { JSONObject(results) }.getOrNull() ?: return emptyList()
            else -> return emptyList()
        }
        val hits = obj.optJSONArray("hits") ?: return emptyList()
        return (0 until hits.length()).mapNotNull { i ->
            val d = hits.optJSONObject(i)?.optJSONObject("document") ?: return@mapNotNull null
            val id = d.opt("id")?.toString()?.toLongOrNull() ?: return@mapNotNull null
            Work(
                Service.HARDCOVER, id, d.str("title") ?: "?",
                altTitles = d.optJSONArray("alternative_titles").strings(),
                pages = d.int("pages")?.takeIf { it > 0 },
                year = d.int("release_year"),
                authors = d.optJSONArray("author_names").strings(),
            )
        }
    }

    // ---- JSON helpers ----------------------------------------------------------------------------

    private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).trim().takeIf { it.isNotEmpty() }
    private fun JSONObject.int(k: String): Int? = if (!has(k) || isNull(k)) null else optInt(k)
    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).trim().takeIf { s -> s.isNotEmpty() && s != "null" } }
}
