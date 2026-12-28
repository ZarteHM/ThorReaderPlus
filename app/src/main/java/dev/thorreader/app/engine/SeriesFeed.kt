package dev.thorreader.app.engine

import java.io.IOException

/**
 * What is inside one series of a catalog, first to last (pure, unit-tested). A series is known by its address only, so
 * every other folder (newest, authors, categories, a search) keeps the server's order:
 * - **Suwayomi** ("…/series/7/chapters") sends the newest chapter first unless told otherwise, 100 at a time;
 * - **Calibre** ("…/opds/category/{hex}/{hex of I12:series}") and **Calibre-Web** ("…/opds/series/12") sort by the
 *   series number, but in no order for books with the same one (all "1": nobody filled them in).
 * Komga and Kavita sort a series themselves: left as they are.
 */
object SeriesFeed {
    private enum class Server { SUWAYOMI, CALIBRE }

    // ("manga/7" in Suwayomi 2.0 and 2.1.)
    private val SUWAYOMI = Regex("""/api/opds/v1\.2/(?:series/\d+/chapters|manga/\d+(?:/chapters)?)/?$""")

    /** In hex: "I", the series' number, ":series". */
    private val CALIBRE = Regex("""/opds/category/[0-9a-f]+/49(?:3\d)+3a736572696573/?$""", RegexOption.IGNORE_CASE)
    private val CALIBRE_WEB = Regex("""/opds/series/\d+/?$""")

    private fun server(url: String): Server? {
        val path = url.substringBefore('#').substringBefore('?')
        return when {
            SUWAYOMI.containsMatchIn(path) -> Server.SUWAYOMI
            CALIBRE.containsMatchIn(path) || CALIBRE_WEB.containsMatchIn(path) -> Server.CALIBRE
            else -> null
        }
    }

    /** [url] lists one series, and [sorted] can put it in order: once all of it is here, as any part can hold any number. */
    fun isSeries(url: String): Boolean = server(url) != null

    /** Where to start reading it: Suwayomi is asked for the oldest first (its "next" links keep that), so a list cut short has the start. */
    fun start(url: String): String = when {
        server(url) != Server.SUWAYOMI || Regex("""[?&]sort=""").containsMatchIn(url) -> url
        '?' in url -> "$url&sort=number_asc"
        else -> "$url?sort=number_asc"
    }

    /** [entries] of the series at [url], named [title] there, first to last. What says nothing of its place keeps the server's order. */
    fun sorted(url: String, title: String, entries: List<Opds.Entry>): List<Opds.Entry> = when (server(url)) {
        Server.SUWAYOMI -> byUnit(entries)
        Server.CALIBRE -> byPosition(title, entries)
        null -> entries
    }

    /** What [read] brought. [next]: where the rest starts. [broken]: why it stopped before the end, if a part didn't come. [last]: the last part. */
    class Read(val entries: List<Opds.Entry>, val next: String?, val broken: IOException?, val last: Opds.Feed)

    /**
     * Reads a list from its part at [from], [most] parts at most. [done]: the addresses read before, and now these: a
     * "next" link back to one of them is the end. [soFar]: how many entries are here, each time another part is asked for.
     * Throws if not even the first part comes.
     */
    inline fun read(from: String, done: MutableSet<String>, most: Int, fetch: (String) -> Opds.Feed, soFar: (Int) -> Unit): Read {
        val got = ArrayList<Opds.Entry>()
        var url = from
        var last: Opds.Feed? = null
        var parts = 0
        while (true) {
            val part = try {
                fetch(url)
            } catch (e: IOException) {
                return Read(got, url, e, last ?: throw e)
            }
            done += url
            last = part
            got += part.entries
            val next = part.next?.takeIf { it !in done }
            if (next == null || ++parts >= most) return Read(got, next, null, part)
            soFar(got.size)
            url = next
        }
    }

    private class Row(val entry: Opds.Entry, val unit: MangaUnits.Unit?, val number: Float?, val season: Float) {
        val isChapter = number != null && unit?.kind == MangaUnits.Kind.CHAPTER
        val isVolume = number != null && unit?.kind == MangaUnits.Kind.VOLUME
        private val chapterWord = CHAPTER.find(entry.title)?.range?.first

        /** "Extra 1", "Side Story: Chapter 2": the number is the extra's. Not "Chapter 12: Special 1". */
        val isExtra = EXTRA.find(entry.title)?.let { chapterWord == null || it.range.first < chapterWord } == true
        val saysChapter = isChapter && chapterWord != null

        /** "Scan 12": taken for a volume only because the number is small. */
        val isBare = isVolume && !VOLUME.containsMatchIn(entry.title)

        fun withoutNumber() = Row(entry, unit, null, season)
    }

    private fun row(e: Opds.Entry): Row {
        val season = (SEASON.find(e.title) ?: NTH_SEASON.find(e.title) ?: PART.find(e.title))?.groupValues?.get(1)?.toFloatOrNull() ?: 1f
        return Row(e, OnlineLogic.unitOfTitle(e.title), OnlineLogic.numberOf(e.title)?.second, season)
    }

    private const val CHAPTER_WORD = """(?<!\p{L})(?:chapitre|chapter|chap|ch|c|[ée]pisode|ep|#)[\s_.:]*\d"""
    private val CHAPTER = Regex("""$CHAPTER_WORD|第\s*\d+(?:\.\d+)?\s*[話话回]""", RegexOption.IGNORE_CASE)
    private val VOLUME = Regex("""(?<!\p{L})(?:volume|vol|v|tome|t)[\s_.:]*\d|\d\s*巻""", RegexOption.IGNORE_CASE)
    private val EXTRA = Regex(
        """(?<!\p{L})(?:extra|special|spécial|spéciale|bonus|omake|gaiden|side[- ]stor(?:y|ie)|hors[- ]s[ée]rie)s?""" +
            """[\s_.:#–—\-]*(?:(?:chapitre|chapter|chap|ch|[ée]pisode|ep)[\s_.:#]*)?\d""",
        RegexOption.IGNORE_CASE,
    )

    private val SEASON = Regex("""(?<!\p{L})(?:(?:season|saison)\s*|s)(\d{1,2})(?!\d)""", RegexOption.IGNORE_CASE)
    private val NTH_SEASON = Regex("""(?<!\d)(\d{1,2})(?:st|nd|rd|th|re|ère|e|ème)\s+(?:season|saison)(?!\p{L})""", RegexOption.IGNORE_CASE)

    /** "Part 2 Chapter 1", at the start only: "Chapter 1 Part 2" is a piece of chapter 1. */
    private val PART = Regex("""^[^\p{L}\d]*part(?:ie)?\s*(\d{1,2})(?!\d)(?=.*?$CHAPTER_WORD)""", RegexOption.IGNORE_CASE)

    /**
     * As [OnlineLogic.inReadingOrder]: volumes, then chapters, by number, then the rest. Where the chapters start again
     * at 1 in each season or volume, that one counts first ("Vol. 1 Ch. 2" before "Vol. 2 Ch. 1"); a chapter in no
     * volume is then after them. Next to chapters, an extra's number says nothing of its place; next to titles that say
     * "Chapter", nor does a small number alone ("Scan 12"), unless most titles are like that.
     */
    private fun byUnit(entries: List<Opds.Entry>): List<Opds.Entry> {
        val read = entries.map(::row)
        val main = read.filter { !it.isExtra }
        val hasChapters = main.any { it.isChapter }
        val worded = main.count { it.saysChapter }
        val dropBare = worded > 0 && worded >= main.count { it.isBare }
        val rows = read.map { if (if (it.isExtra) hasChapters else dropBare && it.isBare) it.withoutNumber() else it }
        val chapters = rows.filter { it.isChapter }
        val seasons = startsAgain(chapters.map { it.season to it.number!! })
        val volumes = startsAgain(chapters.mapNotNull { r -> r.unit?.volume?.let { it to r.number!! } })
        return rows.sortedWith(
            compareBy(
                { if (it.number == null) 2 else if (it.isVolume) 0 else 1 },
                { if (seasons) it.season else 0f },
                { if (volumes) it.unit?.volume ?: Float.MAX_VALUE else 0f },
                { it.number ?: 0f },
            ),
        ).map { it.entry }
    }

    /**
     * Most parts (first of each pair) don't start after the one before them. (Most: one wrong volume in a title changes
     * nothing.) A chapter 0 or 0.5 is no start: it can be a bonus of any volume.
     */
    private fun startsAgain(numbers: List<Pair<Float, Float>>): Boolean {
        val lowest = numbers.filter { it.second >= 1f }.groupBy({ it.first }, { it.second }).toSortedMap().values.map { it.min() }
        return lowest.size > 1 && lowest.zipWithNext().count { (a, b) -> b <= a } * 2 > lowest.size - 1
    }

    /** By the number in the series that Calibre writes in each book's description, then by the one in its title. */
    private fun byPosition(series: String, entries: List<Opds.Entry>): List<Opds.Entry> {
        // What each entry says itself, else "SERIES: Dune [2]" in its description (the word is in the server's language).
        val key = OnlineLogic.key(series)
        val name = series.trim().split(SPACES).joinToString(" ")
        val line = Regex("""[:：]\s*""" + Regex.escape(name) + """\s*\[(\d+(?:\.\d+)?)\]""", RegexOption.IGNORE_CASE)
        val at = entries.map { e -> e to (e.seriesNumber?.takeIf { OnlineLogic.key(e.series) == key } ?: e.summary?.let { line.find(it) }?.groupValues?.get(1)?.toFloatOrNull() ?: return entries) }
        return at.map { (e, n) -> Triple(e, n, OnlineLogic.numberOf(e.title)) }.sortedWith(
            compareBy({ it.second }, { it.third?.first?.ordinal ?: Int.MAX_VALUE }, { it.third?.second ?: 0f }),
        ).map { it.first }
    }

    private val SPACES = Regex("""\s+""")
}
