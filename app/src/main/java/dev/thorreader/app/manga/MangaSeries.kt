package dev.thorreader.app.manga

import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaSeriesMap
import dev.thorreader.app.metadata.MangaUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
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

    /** The map for [series], from memory, disk, or online (if allowed). Null if unknown. */
    suspend fun map(series: String): MangaSeriesMap? {
        val key = seriesKey(series) ?: return null
        if (maps.containsKey(key)) return maps[key]
        return lock.withLock {
            if (maps.containsKey(key)) return@withLock maps[key]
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
            val fresh = if (answer?.whole == true) answer.map else answer?.map?.orElse(cached?.first) ?: cached?.first
            // Offline / a server error isn't "nothing found": not kept on disk, so it is asked
            // again next time the app starts (this session shows what is known, or "?").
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
        val asked = ask(series, "AniList") { SeriesFacts.aniList(series, post("https://graphql.anilist.co", body)) }
        val work = asked.getOrNull()
        val counted = async { if (work?.volumes != null) Result.success(null) else ask(series, "MangaUpdates") { mangaUpdates(series, work) } }
        // Wikipedia is in English: a French name ("L'Attaque des Titans") finds nothing there.
        val listed = ask(series, "Wikipedia") {
            wikipedia(series) ?: listOfNotNull(work?.english, work?.romaji)
                .firstOrNull { SeriesFacts.norm(it) != SeriesFacts.norm(series) && !MangaSeriesMap.titleMatches(it, "") }?.let(::wikipedia)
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

    /** How many volumes MangaUpdates counts; null: it doesn't know the series. Through the lookup's [Http][dev.thorreader.app.metadata.Http], which spaces the requests. */
    private suspend fun mangaUpdates(series: String, work: SeriesFacts.Work?): Int? {
        val http = app.lookup.http
        // Its own titles are the romaji ones.
        val term = work?.romaji ?: series
        val found = http.request(MangaUpdates.SEARCH_URL, "mangaupdates:$term", MangaUpdates.searchBody(term), useCache = false)
        val id = SeriesFacts.mangaUpdatesId(listOfNotNull(series, work?.romaji, work?.english), work?.year, found) ?: return null
        val url = MangaUpdates.seriesUrl(id)
        return SeriesFacts.mangaUpdatesVolumes(http.request(url, url, useCache = false))
    }

    // ---- Wikipedia -------------------------------------------------------------------------------

    private fun wikitext(title: String): Pair<String, String>? {
        val u = "https://en.wikipedia.org/w/api.php?action=parse&format=json&formatversion=2&redirects=1&prop=wikitext&page=" + enc(title)
        val text = get(u) // a network failure is thrown: not the same as "no such page"
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val p = j.optJSONObject("parse") ?: return null
        return p.optString("title") to p.optString("wikitext")
    }

    /** Volumes → chapters (and loose chapters) from the series' Wikipedia pages, or null. */
    private fun wikipedia(series: String): Pair<Map<Int, List<Float>>, List<Float>>? {
        val tried = HashSet<String>()
        val candidates = ArrayList<String>().apply {
            add("List of $series chapters")
            add("$series (manga)")
            add(series)
        }
        val search = get("https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=5&srsearch=" + enc("$series manga"))
        runCatching {
            val arr = JSONObject(search).optJSONObject("query")?.optJSONArray("search") ?: JSONArray()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("title")?.let(candidates::add)
        }
        for (c in candidates) {
            if (!tried.add(c.lowercase())) continue
            val (title, text) = wikitext(c) ?: continue
            if (!MangaSeriesMap.titleMatches(series, title)) continue // a different article
            var parsed = MangaSeriesMap.fromWikitext(text)
            // A main article that points to separate chapter lists: read those (several pages for
            // long series, e.g. "List of One Piece chapters (1–186)") and merge.
            val lists = Regex("""\[\[(List of [^\]|#]*chapters[^\]|#]*)""").findAll(text).map { it.groupValues[1] }.distinct()
                .filter { l -> MangaSeriesMap.titleMatches(series, l) }.take(12).toList()
            if (lists.isNotEmpty()) {
                val vols = LinkedHashMap<Int, List<Float>>(parsed?.first ?: emptyMap())
                val loose = ArrayList<Float>(parsed?.second ?: emptyList())
                for (l in lists) {
                    if (!tried.add(l.lowercase())) continue
                    val more = wikitext(l)?.second?.let { MangaSeriesMap.fromWikitext(it) } ?: continue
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

    private fun get(url: String): String = request(url, null)

    private fun post(url: String, body: String): String = request(url, body)

    private fun request(url: String, body: String?): String {
        val conn = (URL(dev.thorreader.app.metadata.Http.requireHttps(url)).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", dev.thorreader.app.metadata.Http.USER_AGENT)
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toByteArray()) }
            }
        }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.use { String(dev.thorreader.app.io.Limits.readCapped(it, 4L shl 20, "a series answer"), Charsets.UTF_8) }
        } finally {
            conn.disconnect()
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
    }
}
