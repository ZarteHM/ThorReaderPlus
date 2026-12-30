package dev.thorreader.app.opds

import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.io.TooLargeException
import dev.thorreader.app.metadata.ServerInfo
import java.io.IOException
import org.json.JSONException

/** The requests [ServerLookup] makes to one catalog. They throw as [Catalogs.feed] does. */
internal interface ServerAsk {
    suspend fun feed(url: String): Opds.Feed

    /** The address to search with, in or from the catalog's first page. */
    suspend fun template(root: Opds.Feed): String?
    suspend fun text(url: String): String
}

/** A book known by what its catalog calls it ([Opds.Entry.baseId]). [titles]: what it may be called there, the surest first. */
internal class Wanted(val baseId: String, val titles: List<String>, val comic: Boolean)

/**
 * What is to be written of the books of a series whose name changes waits until all its books have been asked for, and is then written in
 * one go: stopped before that, the series is whole under its old name. [series]: that of each book to ask for. Pure, unit-tested.
 */
internal class BySeries<T>(series: List<String>) {
    private val left = series.groupingBy { it }.eachCount().toMutableMap()
    private val held = HashMap<String, MutableList<T>>()

    /** A book of [key] has been asked for. [wait]: what is to be written of it; null: nothing, or it is done already. Gives what can be written now. */
    fun asked(key: String, wait: T?): List<T> {
        if (wait != null) held.getOrPut(key) { ArrayList() } += wait
        val n = (left[key] ?: 1) - 1
        left[key] = n
        return if (n > 0) emptyList() else held.remove(key).orEmpty()
    }
}

/**
 * What the catalog at [address] says of books downloaded from it, asked for one request at a time. Calibre's content server gives
 * many at once by their uuid. The others are searched by title, and a book is only taken with the very same id.
 * What was read is kept as long as this object: one per update. Pure but for [ask], unit-tested.
 */
internal class ServerLookup(private val address: String, private val ask: ServerAsk) {
    private var root: Opds.Feed? = null
    private var places: List<CalibreServer.Place> = emptyList()

    /** Where to search; asked for when it is first needed. */
    private var template: String? = null
    private var templateAsked = false

    /** Its "/ajax" isn't let through (some proxies only know "/opds"). */
    private var searchOnly = false

    /** A book couldn't be asked for: the catalog has no search. */
    var noSearch = false
        private set

    /** The books met in the searches, by id; null: two books have that id. */
    private val seen = HashMap<String, Opds.Entry?>()

    private suspend fun open() {
        if (root != null) return
        val feed = ask.feed(address)
        places = CalibreServer.placesIn(feed).take(MAX_LIBRARIES)
        root = feed
    }

    private suspend fun template(): String? {
        if (!templateAsked) {
            // (No answer: thrown, and asked for again. An error for an answer: there is no search.)
            template = try {
                ask.template(root!!)
            } catch (e: IOException) {
                if (!answered(e)) throw e
                null
            }
            templateAsked = true
        }
        return template
    }

    /** How many books to ask for at once. */
    suspend fun atOnce(): Int {
        open()
        return if (places.isEmpty() || searchOnly) 1 else BATCH
    }

    /** By id: what the server says; null: it doesn't have the book. One that isn't there couldn't be asked for. */
    suspend fun of(wanted: List<Wanted>): Map<String, ServerInfo?> {
        open()
        val out = HashMap<String, ServerInfo?>()
        val byUuid = if (searchOnly || places.isEmpty()) emptyList() else wanted.filter { CalibreServer.uuidOf(it.baseId) != null }
        if (byUuid.isNotEmpty()) byId(byUuid, out)
        for (w in wanted) {
            if (w in byUuid && !searchOnly || w.baseId in out) continue
            // (Nowhere to search: it isn't known if the server has it.)
            if (w.baseId !in seen && !MADE_ID.containsMatchIn(w.baseId) && template() == null) {
                noSearch = true
                continue
            }
            try {
                out[w.baseId] = search(w)?.let { ServerInfo.of(it, w.comic) ?: ServerInfo() }
            } catch (e: IOException) {
                if (!answered(e)) throw e
            }
        }
        return out
    }

    private suspend fun byId(wanted: List<Wanted>, out: HashMap<String, ServerInfo?>) {
        val left = wanted.mapTo(LinkedHashSet()) { CalibreServer.uuidOf(it.baseId)!! }
        val failed = HashSet<String>()
        val found = HashMap<String, ServerInfo>()
        for ((i, p) in places.withIndex()) {
            if (left.isEmpty()) break
            val got = try {
                details(ask, p, left.toList(), failed)
            } catch (e: IOException) {
                if (!refused(e)) throw e
                if (i == 0) {
                    searchOnly = true
                    return
                }
                emptyMap() // another library, not for this user
            }
            found += got
            left -= got.keys
        }
        for (w in wanted) {
            val uuid = CalibreServer.uuidOf(w.baseId)!!
            if (uuid in found) out[w.baseId] = found[uuid] else if (uuid !in failed) out[w.baseId] = null
        }
    }

    private suspend fun search(w: Wanted): Opds.Entry? {
        // (An id made here from the place of a row says nothing.)
        if (MADE_ID.containsMatchIn(w.baseId)) return null
        if (w.baseId in seen) return seen[w.baseId]
        val t = template() ?: return null
        for (term in terms(w.titles)) {
            // (Calibre reads "or", "not" and the like as words of its own, but not between quotes.)
            var url: String? = Opds.searchUrl(t, if (places.isEmpty()) term else "\"$term\"")
            var pages = 0
            while (url != null && pages++ < MAX_PAGES) {
                val f = try {
                    ask.feed(url)
                } catch (e: IOException) {
                    if (e is Refused && e.gone) break // Calibre's way to say it found nothing
                    throw e
                }
                for (e in f.entries) if (e.isBook) {
                    val other = seen[e.baseId]
                    seen[e.baseId] = if (e.baseId in seen && other?.title != e.title) null else e
                }
                if (w.baseId in seen) return seen[w.baseId]
                url = f.next?.takeIf { it != url }
            }
        }
        return null
    }

    companion object {
        /** Books in one answer of Calibre: with their descriptions, well under what is read of an answer. */
        const val BATCH = 25
        private const val MAX_LIBRARIES = 6
        private const val MAX_TERMS = 3
        private const val MAX_PAGES = 3
        private val MADE_ID = Regex("""^(entry|nav|group)\d+:""")

        /**
         * The [rows] (catalog, id there) of a file that surely say which book it is there: not a chapter of Suwayomi, which has no info of its
         * own, nor those of a catalog that knows the file by two ids.
         */
        fun <C> sure(rows: List<Pair<C, String>>): List<Pair<C, String>> =
            rows.filter { !it.second.startsWith("urn:suwayomi:") }.distinct().groupBy { it.first }.values.mapNotNull { it.singleOrNull() }

        /** Did the server answer, though not with what was asked for? Else it can't be reached, or wants another sign-in. */
        fun answered(e: IOException): Boolean = e is Refused || e is TooLargeException

        /** That address isn't there, or not for this user. */
        private fun refused(e: IOException) = e is Refused && e.gone || e is SignInRefused

        /**
         * The books [uuids] of the library [p], by uuid. An answer that can't be read is asked for again in halves: one book that Calibre
         * itself can't send must not hide the others. [failed] gets those that couldn't be had.
         */
        suspend fun details(ask: ServerAsk, p: CalibreServer.Place, uuids: List<String>, failed: MutableSet<String>): Map<String, ServerInfo> {
            var good = false
            var tries = 0
            suspend fun part(some: List<String>): Map<String, ServerInfo> {
                val url = CalibreServer.booksUrl(p, some)
                tries++
                try {
                    return CalibreServer.books(ask.text(url), url).filterKeys { it in some }.also { good = true }
                } catch (e: JSONException) {
                    // below
                } catch (e: IOException) {
                    if (!answered(e) || e is Refused && e.gone) throw e
                }
                // (Nothing good so far: it is the server, not one book.)
                if (some.size == 1 || !good && tries > MAX_BAD) {
                    failed += some
                    return emptyMap()
                }
                val half = some.size / 2
                return part(some.take(half)) + part(some.drop(half))
            }
            return part(uuids)
        }

        private const val MAX_BAD = 6

        private val APART = Regex("""[/\\%?#:"()=<>~!&*+|,;\[\]{}]+""")

        /**
         * What to search for: the longest part of each title without signs that mean something to a server or its proxy (Calibre-Web
         * wants a piece of the title as it is written), then the longest word of the first title.
         */
        fun terms(titles: List<String>): List<String> {
            fun part(t: String) = t.split(APART).map { it.trim() }.maxByOrNull { it.length }?.let { p ->
                if (p.length <= 80) p else p.take(80).substringBeforeLast(' ')
            }?.takeIf { it.length > 1 }
            val parts = titles.mapNotNull(::part).distinctBy { it.lowercase() }.take(MAX_TERMS - 1)
            val word = parts.firstOrNull()?.split(' ')?.maxByOrNull { it.length }?.takeIf { it.length > 3 }
            return (parts + listOfNotNull(word)).distinctBy { it.lowercase() }
        }

        /** The title in the name of a downloaded file: "Title - Author (1).epub". */
        fun titleOfFile(name: String): String {
            val base = name.substringBeforeLast('.').replace(Regex("""\s*\(\d{1,3}\)$"""), "")
            return base.substringBeforeLast(" - ").trim()
        }
    }
}
