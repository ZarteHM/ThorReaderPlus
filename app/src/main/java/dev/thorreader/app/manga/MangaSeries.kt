package dev.thorreader.app.manga

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.metadata.AniList
import dev.thorreader.app.metadata.MangaUpdates
import dev.thorreader.app.metadata.RetryLaterException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * A manga series' chapter map, looked up online (only with Settings → Library → Book info →
 * "Look up book info online" on): Wikipedia's volume list (which chapters each volume holds,
 * the newest chapters not in a volume yet), AniList's status (Ongoing / Completed and the final
 * counts), and MangaUpdates' number of volumes when AniList has none (a running series). Only the
 * series' name is sent (the library's, or AniList's name for it). Kept on disk: a week for a running
 * series, three months for a finished one.
 */
class MangaSeries(private val app: ThorApp) {
    private val dir = File(app.filesDir, "manga_series").apply { mkdirs() }

    /** Series key → its map (null = looked up, nothing found). A state map: screens update. */
    val maps = mutableStateMapOf<String, MangaSeriesMap?>()
    private val lock = Mutex()

    /** Series that a site didn't answer for: when they may be asked about again (elapsed time). */
    private val again = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun settled(key: String): Boolean = maps.containsKey(key) && again[key].let { it == null || SystemClock.elapsedRealtime() < it }

    /** The map for [series], from memory, disk, or online (if allowed). Null if unknown. */
    suspend fun map(series: String): MangaSeriesMap? {
        val key = seriesKey(series) ?: return null
        if (settled(key)) return maps[key]
        return lock.withLock {
            if (settled(key)) return@withLock maps[key]
            val cached = withContext(Dispatchers.IO) { readCache(key) }
            if (cached != null && !cached.second) {
                withContext(Dispatchers.Main) { maps[key] = cached.first }
                return@withLock cached.first
            }
            if (!app.settings.lookupOnline) return@withLock cached?.first
            val looked = withContext(Dispatchers.IO) {
                runCatching { lookUp(series) }.onFailure { Log.w(TAG, "Manga series '$series': lookup failed (${it.message})") }
            }
            looked.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            val answer = looked.getOrNull()
            // What a site that didn't answer said before still counts.
            val before = maps[key] ?: cached?.first
            val fresh = if (answer?.whole == true) answer.map else answer?.map?.orElse(before) ?: before
            // Offline / a server error isn't "nothing found": not kept on disk, so it is asked again
            // when the series is next opened, a minute later at least (until then: what is known, or "?").
            if (answer?.whole == true) again -= key else again[key] = SystemClock.elapsedRealtime() + ASK_AGAIN_MS
            if (answer?.whole == true) withContext(Dispatchers.IO) { writeCache(key, fresh) }
            withContext(Dispatchers.Main) { maps[key] = fresh }
            fresh
        }
    }

    /** What is already known of [series], in memory or on disk (even a little old). Never goes online. */
    suspend fun known(series: String): MangaSeriesMap? {
        val key = seriesKey(series) ?: return null
        return maps[key] ?: withContext(Dispatchers.IO) { readCache(key) }?.first
    }

    /** [map] would not go online for [series]: it was looked up already, even if nothing was found. */
    suspend fun looked(series: String): Boolean {
        val key = seriesKey(series) ?: return true
        return maps.containsKey(key) || withContext(Dispatchers.IO) { readCache(key) }?.second == false
    }

    /** [whole]: every site answered; if not, it is not kept on disk. */
    private class Looked(val map: MangaSeriesMap?, val whole: Boolean)

    /** Each site on its own: one that is down or asks to wait ("HTTP 429") doesn't lose what the others say. */
    private suspend fun lookUp(series: String): Looked = coroutineScope {
        val body = JSONObject().put("query", SeriesFacts.ANILIST_QUERY).put("variables", JSONObject().put("s", series)).toString()
        // An odd answer is just no work.
        val asked = ask(series, "AniList") { SeriesFacts.aniList(series, request(AniList.URL, body)) }
        val work = asked.getOrNull()
        val counted = async { if (work?.volumes != null) Result.success(null) else ask(series, "MangaUpdates") { mangaUpdates(series, work) } }
        // Wikipedia is in English: a French name ("L'Attaque des Titans") finds nothing there.
        val listed = ask(series, "Wikipedia") {
            wikipedia(series) ?: listOfNotNull(work?.english, work?.romaji)
                .firstOrNull { SeriesFacts.norm(it) != SeriesFacts.norm(series) && !MangaSeriesMap.titleMatches(it, "") }?.let { wikipedia(it) }
        }
        val count = counted.await()
        val sites = listOf(asked, listed, count)
        if (sites.all { it.isFailure }) throw IOException("no site answered")
        val whole = sites.all { it.isSuccess }
        val volumes = listed.getOrNull()
        val status = work?.status
        val total = work?.volumes ?: count.getOrNull()
        if (volumes == null && status == null && total == null) {
            Log.i(TAG, "Manga series '$series': no volume list or status found")
            return@coroutineScope Looked(null, whole)
        }
        val source = listOfNotNull(volumes?.let { "Wikipedia" }, work?.let { "AniList" }, count.getOrNull()?.let { "MangaUpdates" }).joinToString(" + ")
        val map = MangaSeriesMap(volumes?.first ?: emptyMap(), volumes?.second ?: emptyList(), status, work?.chapters, source, total)
        Log.i(TAG, "Manga series '$series': ${map.volumes.size} volumes listed, $total counted, ${map.loose.size} chapters not in a volume, last ${map.lastChapter}, $status (${map.source})")
        Looked(map, whole)
    }

    private suspend fun <T> ask(series: String, site: String, question: suspend () -> T): Result<T> =
        runCatching { question() }.onFailure {
            if (it is CancellationException) throw it
            Log.w(TAG, "Manga series '$series': $site failed (${it.message})")
        }

    /** How many volumes MangaUpdates counts; null: it doesn't know the series. */
    private suspend fun mangaUpdates(series: String, work: SeriesFacts.Work?): Int? {
        // Its own titles are the romaji ones.
        val term = work?.romaji ?: series
        val found = request(MangaUpdates.SEARCH_URL, MangaUpdates.searchBody(term))
        val id = SeriesFacts.mangaUpdatesId(listOfNotNull(series, work?.romaji, work?.english), work?.year, found) ?: return null
        return SeriesFacts.mangaUpdatesVolumes(request(MangaUpdates.seriesUrl(id)))
    }

    // ---- Wikipedia -------------------------------------------------------------------------------

    /**
     * The wikitext of [titles], by the title asked for. Several pages in one request: Wikipedia refuses
     * everything ("HTTP 429") for some ten seconds after about ten requests in a row. A network failure is
     * thrown: not the same as "no such page".
     */
    private suspend fun pages(titles: List<String>): Map<String, Pair<String, String>> =
        titles.distinct().chunked(PAGES_AT_ONCE).map { some ->
            SeriesFacts.wikiPages(some, request(
                "$WIKIPEDIA?action=query&format=json&formatversion=2&redirects=1&prop=revisions&rvprop=content&rvslots=main&titles=" + enc(some.joinToString("|")),
            ))
        }.fold(emptyMap()) { all, more -> all + more }

    /** Volumes → chapters (and loose chapters) from the series' Wikipedia pages, or null. */
    private suspend fun wikipedia(series: String): Pair<Map<Int, List<Float>>, List<Float>>? {
        val tried = HashSet<String>()
        // ("|" separates titles, and no title has one.)
        val name = series.replace('|', ' ')
        volumeList(series, listOf("List of $name chapters", "$name (manga)", name), tried)?.let { return it }
        // Under another title: only then is it searched for.
        val search = request("$WIKIPEDIA?action=query&list=search&format=json&srlimit=5&srsearch=" + enc("$series manga"))
        val found = runCatching {
            val arr = JSONObject(search).optJSONObject("query")?.optJSONArray("search") ?: JSONArray()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("title") }
        }.getOrDefault(emptyList())
        // (A page about something else isn't worth loading.)
        return volumeList(series, found.filter { it.lowercase() !in tried && MangaSeriesMap.titleMatches(series, it) }, tried)
    }

    /** From the first of [candidates] that has a volume list. */
    private suspend fun volumeList(series: String, candidates: List<String>, tried: MutableSet<String>): Pair<Map<Int, List<Float>>, List<Float>>? {
        if (candidates.isEmpty()) return null
        val texts = pages(candidates)
        for (c in candidates) {
            if (!tried.add(c.lowercase())) continue
            val (title, text) = texts[c] ?: continue
            if (!MangaSeriesMap.titleMatches(series, title)) continue // a different article
            var parsed = MangaSeriesMap.fromWikitext(text)
            // A main article that points to separate chapter lists: read those (several pages for
            // long series, e.g. "List of One Piece chapters (1–186)") and merge.
            val lists = Regex("""\[\[(List of [^\]|#]*chapters[^\]|#]*)""").findAll(text).map { it.groupValues[1] }.distinct()
                .filter { l -> MangaSeriesMap.titleMatches(series, l) }.take(12).toList()
            if (lists.isNotEmpty()) {
                val vols = LinkedHashMap<Int, List<Float>>(parsed?.first ?: emptyMap())
                val loose = ArrayList<Float>(parsed?.second ?: emptyList())
                val fresh = lists.filter { tried.add(it.lowercase()) }
                val linked = texts + pages(fresh.filter { it !in texts })
                for (l in fresh) {
                    val more = linked[l]?.second?.let { MangaSeriesMap.fromWikitext(it) } ?: continue
                    MangaSeriesMap.mergeVolumes(vols, more.first)
                    loose += more.second
                }
                if (vols.isNotEmpty()) {
                    val last = vols.values.flatten().maxOrNull() ?: 0f
                    parsed = vols.toSortedMap() to loose.filter { it > last }.distinct().sorted()
                }
            }
            if (parsed != null && parsed.first.values.any { it.isNotEmpty() }) {
                Log.i(TAG, "Manga series '$series': volume list from Wikipedia '$title'")
                return parsed
            }
        }
        return null
    }

    // ---- HTTP and cache --------------------------------------------------------------------------

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * Through the lookup's client, which spaces the requests to a site. One that asks to wait a little
     * (Wikipedia: some ten seconds) is asked once more after that.
     */
    private suspend fun request(url: String, body: String? = null): String {
        val http = app.lookup.http
        return try {
            http.request(url, url, body, useCache = false)
        } catch (e: RetryLaterException) {
            if (e.waitMs !in 1..LONGEST_WAIT_MS) throw e
            delay(e.waitMs + 500)
            http.request(url, url, body, useCache = false)
        }
    }

    private fun file(key: String) = File(dir, dev.thorreader.app.metadata.Http.sha1(key) + ".json")

    /** (map, stale?) from disk; a missing entry is null. */
    private fun readCache(key: String): Pair<MangaSeriesMap?, Boolean>? {
        val f = file(key)
        if (!f.exists()) return null
        return runCatching {
            val j = JSONObject(f.readText())
            val map = j.optJSONObject("map")?.let { m ->
                val vols = LinkedHashMap<Int, List<Float>>()
                m.getJSONObject("volumes").let { v -> v.keys().forEach { k -> vols[k.toInt()] = floats(v.getJSONArray(k)) } }
                MangaSeriesMap(
                    vols.toSortedMap(), floats(m.getJSONArray("loose")),
                    m.optString("status").ifEmpty { null }?.let { runCatching { MangaSeriesMap.Status.valueOf(it) }.getOrNull() },
                    m.optInt("total", 0).takeIf { it > 0 }, m.optString("source"),
                    m.optInt("totalVolumes", 0).takeIf { it > 0 },
                )
            }
            val age = System.currentTimeMillis() - j.getLong("at")
            val ttl = if (map?.status == MangaSeriesMap.Status.COMPLETED) 90L * DAY else 7L * DAY
            // From a version that didn't ask how many volumes there are: old.
            map to (age > ttl || j.optInt("v") < VERSION)
        }.getOrNull()
    }

    private fun writeCache(key: String, map: MangaSeriesMap?) {
        val j = JSONObject().put("at", System.currentTimeMillis()).put("v", VERSION)
        if (map != null) {
            val vols = JSONObject()
            map.volumes.forEach { (k, v) -> vols.put(k.toString(), JSONArray(v.map { it.toDouble() })) }
            j.put("map", JSONObject().put("volumes", vols).put("loose", JSONArray(map.loose.map { it.toDouble() }))
                .put("status", map.status?.name ?: "").put("total", map.totalChapters ?: 0).put("source", map.source)
                .put("totalVolumes", map.totalVolumes ?: 0))
        }
        runCatching { file(key).writeText(j.toString()) }
    }

    private fun floats(a: JSONArray) = (0 until a.length()).map { a.getDouble(it).toFloat() }

    private companion object {
        const val DAY = 24L * 3600 * 1000
        const val VERSION = 2
        const val WIKIPEDIA = "https://en.wikipedia.org/w/api.php"
        const val PAGES_AT_ONCE = 6
        const val ASK_AGAIN_MS = 60_000L
        const val LONGEST_WAIT_MS = 20_000L
    }
}
