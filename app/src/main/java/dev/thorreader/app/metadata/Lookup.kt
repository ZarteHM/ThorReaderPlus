package dev.thorreader.app.metadata

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.withTransaction
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.Limits
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import dev.thorreader.app.why
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Online book info (metadata only - never book content, never the files themselves). Books are
 * looked up one at a time in the background: after import, on "Refresh info", for the one-time
 * re-scan after the update, and again later if the network was down.
 */
class MetadataLookup(private val app: ThorApp) {

    val http = Http(File(app.cacheDir, "lookup"))
    val secrets = SecretStore(app)

    /** "Looking up book info… 3 left" while working; null when idle. */
    var status by mutableStateOf<UiText?>(null)
        private set

    /**
     * Books to choose a match for, one after the other (the "Choose the right match" window);
     * null = closed. Opened when "Look up all books again" ends with unsure matches, or from
     * the library's "Choose matches".
     */
    var reviewing by mutableStateOf<List<Long>?>(null)

    /** During "Look up all books again": the books whose match was unsure. */
    private val unsure = LinkedHashSet<Long>()
    @Volatile
    private var collecting = false

    /** One-time hint: a comic was imported but there is no ComicVine key. */
    var showKeyHint by mutableStateOf(false)

    private val queue = Channel<Long>(Channel.UNLIMITED)
    private val waiting = LinkedHashSet<Long>()
    private var retryJob: Job? = null

    fun start() {
        app.scope.launch(dev.thorreader.app.Background.dispatcher) {
            rescanAfterUpdate()
            enqueue(app.db.books().idsNeedingLookup(), "start-up (pending or retry)")
            for (id in queue) {
                dev.thorreader.app.Background.awaitAllowed() // no lookups while turning pages, hidden or screen off
                synchronized(waiting) { waiting.remove(id) }
                showProgress()
                try {
                    process(id, force = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "Lookup for book $id failed: ${t.message}")
                }
                showProgress()
                // "Look up all books again" is done: ask about the unsure ones. Checked and
                // cleared under the same lock [enqueue] sets it under (no lost window).
                val allDone = synchronized(waiting) {
                    (collecting && waiting.isEmpty()).also { if (it) collecting = false }
                }
                if (allDone) {
                    val ids = synchronized(unsure) { unsure.toList().also { unsure.clear() } }
                    if (ids.isNotEmpty()) {
                        Log.i(TAG, "Look up all again: ${ids.size} unsure match(es) to choose")
                        withContext(Dispatchers.Main) { if (app.session == null) reviewing = ids }
                    }
                }
            }
        }
        // Back online: retry what failed.
        runCatching {
            app.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = retrySoon(5_000, "network available")
            })
        }
    }

    /** [collect]: "Look up all books again" - gather the unsure matches until the queue is empty. */
    fun enqueue(ids: List<Long>, reason: String, collect: Boolean = false) {
        if (ids.isEmpty()) return
        val added = synchronized(waiting) {
            // Set together with the books being added: the worker can't find the queue empty
            // (and close the collection) between the two.
            if (collect) collecting = true
            ids.filter { waiting.add(it) }
        }
        if (added.isEmpty()) return
        Log.i(TAG, "Lookup queued ${added.size} book(s) ($reason)")
        added.forEach { queue.trySend(it) }
        showProgress()
    }

    /** "Refresh info" in the library popup: look this book up again, ignoring the cache. */
    fun refresh(book: Book) {
        app.scope.launch(dev.thorreader.app.Background.dispatcher) {
            app.db.books().setLookupState(book.id, "pending", book.needsReview, book.lookupAt)
            try {
                process(book.id, force = true)
                // Unsure: let the reader choose right away.
                if (app.db.books().get(book.id)?.needsReview == true) {
                    withContext(Dispatchers.Main) { if (app.session == null) reviewing = listOf(book.id) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Refresh info for '${book.title}' failed: ${t.message}")
            }
        }
    }

    /** "Look up all books again": every book, then a window for the unsure matches. */
    fun lookUpAllAgain() {
        app.scope.launch(dev.thorreader.app.Background.dispatcher) {
            val all = app.db.books().all()
            synchronized(unsure) { unsure.clear() }
            all.forEach { app.db.books().setLookupState(it.id, "pending", it.needsReview, it.lookupAt) }
            enqueue(all.map { it.id }, "look up all again", collect = true)
        }
    }

    /** The reader picked [c] for [book] in the "Choose the right match" window. */
    suspend fun applyChoice(book: Book, c: Candidate) = applyMatch(book, c, useCache = true, volumeOnline = true)

    /** "None of these": stop asking about [book] (its own info stays). */
    suspend fun dismissMatch(book: Book) {
        app.db.books().setLookupState(book.id, "nomatch", false, System.currentTimeMillis())
    }

    /**
     * Fill [book] from [c] (details, its volume, cover) and save it. [volumeOnline]: also look
     * the manga volume itself up on Open Library - only when the reader asked for this one book
     * (Refresh info, the match chooser), not in the automatic pass over many books.
     */
    /**
     * [book] with only its file's own description and genres (and those typed by hand, or of its server): asked for again, the
     * ones from an earlier match, maybe a wrong one, give way. The file can't be read: as it is.
     */
    private fun withoutEarlierMatch(book: Book): Book {
        val bare = book.copy(
            description = book.description.takeIf { book.held("description") }, genres = book.genres.takeIf { book.held("genres") },
        )
        val own = app.importer.rescan(bare) ?: return book
        return book.copy(description = bare.description ?: own.description, genres = bare.genres ?: own.genres)
    }

    /** [volumeOnline]: the reader asked for it, or chose [c]. */
    private suspend fun applyMatch(book: Book, c: Candidate, useCache: Boolean, volumeOnline: Boolean) {
        val dao = app.db.books()
        val full = withVolume(book, complete(c, useCache = useCache), useCache = useCache, online = volumeOnline)
        var updated = MetaApply.apply(if (volumeOnline) withoutEarlierMatch(book) else book, full)
            .copy(lookupState = "done", needsReview = false, lookupAt = System.currentTimeMillis())
        // (The new match has none: better the old one than nothing.)
        if (updated.description == null) updated = updated.copy(description = book.description)
        if (updated.genres == null) updated = updated.copy(genres = book.genres)
        if (updated.coverPath == null) full.coverUrl?.let { url -> downloadCover(url)?.let { updated = updated.copy(coverPath = it) } }
        // (Asking took a while: what was typed, or came from the book's server, meanwhile stays.)
        val worked = updated
        app.db.withTransaction {
            val now = dao.get(book.id) ?: book
            updated = ServerRules.keep(now, worked).copy(coverPath = if (now.coverPath != book.coverPath) now.coverPath else worked.coverPath)
            // (Without a series, the one in its file's name counts.)
            if (updated.series != now.series || now.series.isNullOrBlank()) app.shelves.followingSeries { dao.saveMeta(updated) }
            else dao.saveMeta(updated)
        }
        if (updated.coverPath != worked.coverPath && worked.coverPath != book.coverPath) worked.coverPath?.let { File(it).delete() } // not used
        if (updated.coverPath != book.coverPath) app.palettes.of(updated) // the new cover's colours
        // Japanese manga: the rest of the series reads right-to-left too (unless set by hand).
        if (updated.mangaRtl && !book.mangaRtl) seriesKey(updated.series)?.let { dao.setSeriesAutoRtl(it) }
    }

    /** Called by the importer: comics were added. Shows the ComicVine hint once if there's no key. */
    fun comicsImported() {
        val prefs = app.getSharedPreferences("thor_reader", android.content.Context.MODE_PRIVATE)
        if (secrets.comicVineKey == null && secrets.metronToken == null && !prefs.getBoolean("cv_hint_shown", false)) {
            prefs.edit().putBoolean("cv_hint_shown", true).apply()
            app.scope.launch(Dispatchers.Main) { showKeyHint = true }
        }
    }

    private fun showProgress() {
        val n = synchronized(waiting) { waiting.size }
        app.scope.launch(Dispatchers.Main) { status = if (n > 0) uiCount(R.plurals.lookup_left, n) else null }
    }

    private fun retrySoon(ms: Long, reason: String) {
        synchronized(this) {
            val at = System.currentTimeMillis() + ms
            if (retryJob?.isActive == true && retryAt <= at) return // an earlier retry is planned
            retryJob?.cancel()
            retryAt = at
            retryJob = app.scope.launch(dev.thorreader.app.Background.dispatcher) {
                delay(ms)
                enqueue(app.db.books().idsNeedingLookup(), "retry: $reason")
            }
        }
    }

    private var retryAt = 0L

    /**
     * Books whose lookup failed with a server error (not offline): failures so far and when they
     * may be asked again (this run), so a broken answer isn't fetched again on every retry.
     */
    private val backoff = HashMap<Long, Pair<Int, Long>>()

    // ---- one book -----------------------------------------------------------------------

    private suspend fun process(id: Long, force: Boolean) {
        val dao = app.db.books()
        val book = dao.get(id) ?: return
        if (!app.settings.lookupOnline) {
            dao.setLookupState(id, "off", book.needsReview, book.lookupAt)
            return
        }
        val now = System.currentTimeMillis()
        // A server error earlier this run: not asked again before its back-off is over (the
        // book stays "retry"; a retry is planned for then).
        val until = if (force) 0L else synchronized(backoff) { backoff[id] }?.second ?: 0L
        if (until > now) {
            retrySoon(until - now, "server error back-off")
            return
        }
        try {
            val result = search(book, useCache = !force)
            val best = result.candidates.firstOrNull()
            val confident = best != null && best.score >= result.threshold
            val q = MetaApply.queryFor(book)
            Log.i(
                TAG,
                "Lookup '${book.title}': source=${result.source}, query=\"${q.name}\"" +
                    (q.volume?.let { " vol $it" } ?: "") + (q.issue?.let { " #$it" } ?: "") + (q.year?.let { " ($it)" } ?: "") +
                    ", best=${best?.let { "\"${it.title}\" (${it.year ?: "?"})" } ?: "none"}" +
                    ", score=${best?.let { "%.2f".format(it.score) } ?: "-"}" +
                    ", ${if (confident) "APPLIED" else if (result.source == "none") "skipped: ${result.note}" else "not applied (needs review)"}",
            )
            when {
                result.source == "none" -> dao.setLookupState(id, result.note, false, now)
                // force: "Refresh info" for this one book (the volume's own info too).
                confident -> applyMatch(book, best!!, useCache = !force, volumeOnline = force)
                else -> {
                    dao.setLookupState(id, if (best == null) "nomatch" else "review", true, now)
                    if (collecting) synchronized(unsure) { unsure += id }
                }
            }
            synchronized(backoff) { backoff.remove(id) }
        } catch (e: BadKeyException) {
            Log.w(TAG, "Lookup '${book.title}': the ComicVine key / Metron token was rejected")
            dao.setLookupState(id, "badkey", book.needsReview, now)
        } catch (e: OfflineException) {
            Log.i(TAG, "Lookup '${book.title}': offline (${e.message}); will retry")
            dao.setLookupState(id, "retry", book.needsReview, now)
        } catch (e: RetryLaterException) {
            Log.i(TAG, "Lookup '${book.title}': ${e.message}; will retry")
            dao.setLookupState(id, "retry", book.needsReview, now)
            retrySoon(10 * 60_000L, "rate limit")
        } catch (e: java.io.IOException) {
            serverError(book, e)
        } catch (e: org.json.JSONException) {
            serverError(book, e)
        }
    }

    /** An error answer (HTTP 404, a ComicVine error, broken JSON): retried later, less often each time. */
    private suspend fun serverError(book: Book, e: Exception) {
        val now = System.currentTimeMillis()
        val pause = synchronized(backoff) {
            val n = (backoff[book.id]?.first ?: 0) + 1
            val p = (10 * 60_000L shl (n - 1).coerceAtMost(5)).coerceAtMost(6 * 3600_000L) // 10 min … 6 h
            backoff[book.id] = n to now + p
            p
        }
        Log.i(TAG, "Lookup '${book.title}': ${e.javaClass.simpleName} (${e.message}); will retry in ${pause / 60_000} min")
        app.db.books().setLookupState(book.id, "retry", book.needsReview, now)
        retrySoon(pause, "server error")
    }

    class Result(val source: String, val candidates: List<Candidate>, val threshold: Float, val note: String = "")

    /**
     * Pick the source(s) for [b] and return their candidates, best first (Settings → Book info
     * chooses them; "Best match" asks every one available and keeps the best).
     * Manga -> AniList / MangaUpdates. Comics: a confident manga match first (is it manga?),
     * else Metron / ComicVine with the user's own token / key. Books -> Open Library.
     */
    suspend fun search(b: Book, useCache: Boolean = true): Result {
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
        val q = MetaApply.queryFor(b)
        if (format?.comic != true) return Result("Open Library", openLibrary(q, useCache), Match.THRESHOLD)
        val manga = b.isManga || b.rtl || b.typeOverride == "Manga"
        if (manga) return mangaSearch(q, useCache).let { Result(it.first, it.second, Match.THRESHOLD) }
        val (mSource, mList) = mangaSearch(q, useCache)
        if ((mList.firstOrNull()?.score ?: 0f) >= Match.STRICT_THRESHOLD) return Result(mSource, mList, Match.STRICT_THRESHOLD)
        val sources = comicSources()
        if (sources.isEmpty()) {
            if (b.author != null && b.series != null) return Result("none", emptyList(), 1f, "done (ComicInfo / file name)")
            return Result("none", emptyList(), 1f, "nokey")
        }
        val (cSource, cList) = gather(sources.map { src -> src to suspend { comicCandidates(src, q, useCache) } })
        return Result(cSource, cList, Match.THRESHOLD)
    }

    /** The manga source(s) chosen in Settings, best candidates first; "A + B" when both answered. */
    private suspend fun mangaSearch(q: Query, useCache: Boolean): Pair<String, List<Candidate>> {
        val chosen = when (app.settings.mangaSource) {
            dev.thorreader.app.MangaSource.BEST -> listOf("AniList", "MangaUpdates")
            dev.thorreader.app.MangaSource.ANILIST -> listOf("AniList")
            dev.thorreader.app.MangaSource.MANGAUPDATES -> listOf("MangaUpdates")
        }
        return gather(chosen.map { src -> src to suspend { if (src == "AniList") aniList(q, useCache) else mangaUpdates(q, useCache) } })
    }

    /** Comic sources chosen in Settings that are set up (have a key / token). */
    private fun comicSources(): List<String> {
        val have = buildList {
            if (secrets.metronToken != null) add("Metron")
            if (secrets.comicVineKey != null) add("ComicVine")
        }
        return when (app.settings.comicSource) {
            dev.thorreader.app.ComicSource.BEST -> have
            dev.thorreader.app.ComicSource.METRON -> have.filter { it == "Metron" }
            dev.thorreader.app.ComicSource.COMICVINE -> have.filter { it == "ComicVine" }
        }
    }

    private suspend fun comicCandidates(src: String, q: Query, useCache: Boolean): List<Candidate> = when (src) {
        "Metron" -> secrets.metronToken?.let { metron(it, q, useCache) } ?: emptyList()
        else -> secrets.comicVineKey?.let { comicVine(it, q, useCache) } ?: emptyList()
    }

    /**
     * Ask each source in turn; one that fails is skipped as long as another answered (a bad key or
     * no network everywhere is still reported, so the book is retried later).
     */
    private suspend fun gather(sources: List<Pair<String, suspend () -> List<Candidate>>>): Pair<String, List<Candidate>> {
        val all = ArrayList<Candidate>()
        val answered = ArrayList<String>()
        var failure: Exception? = null
        for ((name, fetch) in sources) {
            try {
                all += fetch()
                answered += name
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Lookup: $name failed (${e.message}); trying the others")
                if (failure == null || e is BadKeyException) failure = e
            }
        }
        if (answered.isEmpty() && failure != null) throw failure
        return answered.joinToString(" + ").ifEmpty { "none" } to all.sortedByDescending { it.score }
    }

    /** Candidates for "Search online" in Edit info: the top 5 from the book's source(s). */
    suspend fun candidatesFor(b: Book, name: String? = null): List<Candidate> {
        // "Look up book info online" off: nothing is contacted (Edit info says so instead).
        if (!app.settings.lookupOnline) return emptyList()
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
        // [name]: the reader typed another name to search for.
        val q = MetaApply.queryFor(b).let { q -> name?.trim()?.takeIf { it.isNotEmpty() }?.let { q.copy(series = it, title = it) } ?: q }
        val list = if (format?.comic != true) openLibrary(q, true) else {
            val m = runCatching { mangaSearch(q, true).second }.getOrDefault(emptyList())
            val c = if (!(b.isManga || b.rtl)) runCatching { gather(comicSources().map { src -> src to suspend { comicCandidates(src, q, true) } }).second }.getOrDefault(emptyList()) else emptyList()
            (m + c).sortedByDescending { it.score }
        }
        return list.take(5)
    }

    /** Fetch what a candidate needs before it is applied (ComicVine credits, OL description). */
    suspend fun complete(c: Candidate, useCache: Boolean = true): Candidate = when {
        c.source == "ComicVine" -> {
            val key = secrets.comicVineKey ?: return c
            var r = c
            val issueId = c.detailId ?: c.number?.let { n ->
                val (url, safe) = ComicVine.issueSearch(key, c.id, fmt(n))
                ComicVine.firstIssueId(http.request(url, safe, useCache = useCache, check = CV_OK))
            }
            if (issueId != null) {
                val (url, safe) = ComicVine.issueDetails(key, issueId)
                r = ComicVine.withDetails(r, http.request(url, safe, useCache = useCache, check = CV_OK))
            }
            r
        }
        c.source == "Metron" -> {
            val token = secrets.metronToken ?: return c
            var r = c
            val issueId = c.detailId ?: c.number?.let { n ->
                val url = Metron.issueSearch(c.id, fmt(n))
                Metron.firstIssueId(http.request(url, url, useCache = useCache, headers = Metron.auth(token)))
            }
            if (issueId != null) {
                val url = Metron.issueDetails(issueId)
                r = Metron.withDetails(r, http.request(url, url, useCache = useCache, headers = Metron.auth(token)))
            }
            r
        }
        c.source == "MangaUpdates" -> runCatching {
            val url = MangaUpdates.seriesUrl(c.id)
            MangaUpdates.withDetails(c, http.request(url, url, useCache = useCache))
        }.getOrDefault(c)
        c.source == "Open Library" && c.workKey != null && c.description == null ->
            runCatching { c.copy(description = OpenLibrary.description(http.request(OpenLibrary.work(c.workKey), OpenLibrary.work(c.workKey), useCache = useCache, check = JSON_OK))) }.getOrDefault(c)
        else -> c
    }

    private suspend fun aniList(q: Query, useCache: Boolean): List<Candidate> =
        AniList.parse(http.request(AniList.URL, "anilist:" + q.name, AniList.body(q.name), useCache, check = AniList::check), q)

    /**
     * A manga volume ("Ghost in the Shell 1.5", "Blue Period v03"): the series sources only know
     * the series, so look the volume itself up on Open Library for its own year, cover, ISBN,
     * subtitle and story. Nothing found: the series' info is used as before.
     *
     * [online] false (the automatic pass over many books): no Open Library request at all, only
     * the volume number. Per series, the name that found a volume is tried first next time and
     * names that found nothing aren't searched again ([volumeNames]).
     */
    suspend fun withVolume(b: Book, c: Candidate, useCache: Boolean = true, online: Boolean = true): Candidate {
        if (c.source != "AniList" && c.source != "MangaUpdates") return c
        val q = MetaApply.queryFor(b)
        val unit = dev.thorreader.app.engine.MangaUnits.fromFileName(b.fileName)
        // A chapter ("Series v05 c047"): not volume 5, nothing to look up for it.
        if (unit?.kind == dev.thorreader.app.engine.MangaUnits.Kind.CHAPTER) return c
        val number = unit?.volume ?: q.volume ?: return c
        // The series' start year is not this volume's: keep the book's own year (if any).
        if (!online) return c.copy(volumeNumber = number, year = b.year)
        // Its main names first, then the other names it goes by ("Atelier of Witch Hat",
        // "L'Atelier des Sorciers"): Open Library often files a volume under one of those.
        val main = listOfNotNull(c.series, q.series, q.name)
        val names = (main + c.altNames).map { it.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        val seriesId = c.source + ":" + c.id
        // "Refresh info" (no cache): every name is tried again.
        val memo = synchronized(volumeNames) { volumeNames[seriesId] }?.let { if (useCache) it else it.copy(missed = emptySet()) } ?: VolumeNames()
        val order = (listOfNotNull(memo.found?.takeIf { f -> names.any { it.equals(f, true) } }) + names)
            .distinctBy { it.lowercase() }
            .filter { it.lowercase() !in memo.missed }
        var hit: OpenLibraryVolumes.Hit? = null
        val missed = HashSet(memo.missed)
        var found = memo.found
        for (n in order.take(MAX_VOLUME_SEARCHES)) {
            val url = OpenLibraryVolumes.search(n, number)
            val r = runCatching { OpenLibraryVolumes.pick(http.request(url, url, useCache = useCache), names, number) }
                .onFailure { Log.w(TAG, "Volume lookup failed: ${it.message}") }
            hit = r.getOrNull()
            if (hit != null) {
                found = n
                break
            }
            if (r.isSuccess && !n.equals(memo.found, true)) missed += n.lowercase() // an answer without it (not an error)
        }
        synchronized(volumeNames) {
            volumeNames[seriesId] = VolumeNames(found, missed)
            if (volumeNames.size > 200) volumeNames.remove(volumeNames.keys.first())
        }
        if (hit == null) {
            Log.i(TAG, "Volume ${fmt(number)} of '${c.series}': not found on Open Library, series info only")
            // The series' start year is not this volume's: keep the book's own year (if any).
            return c.copy(volumeNumber = number, year = b.year)
        }
        // Its story only fills an empty description (see MetaApply.apply): not fetched otherwise.
        val story = hit.workKey?.takeIf { b.description.isNullOrBlank() }?.let { k ->
            runCatching { OpenLibrary.description(http.request(OpenLibrary.work(k), OpenLibrary.work(k), useCache = useCache)) }.getOrNull()
        }
        Log.i(TAG, "Volume ${fmt(number)} of '${c.series}': '${hit.title}' (${hit.year ?: "?"}), story=${story != null}")
        return c.copy(
            volumeNumber = number,
            volumeTitle = hit.subtitle,
            volumeDescription = story,
            year = hit.year ?: c.year,
            coverUrl = hit.coverUrl ?: c.coverUrl,
            isbn = hit.isbn,
        )
    }

    /** Per series (source:id): the name Open Library filed a volume under, and names that found none. */
    private data class VolumeNames(val found: String? = null, val missed: Set<String> = emptySet())
    private val volumeNames = LinkedHashMap<String, VolumeNames>()

    private suspend fun mangaUpdates(q: Query, useCache: Boolean): List<Candidate> =
        MangaUpdates.parse(http.request(MangaUpdates.SEARCH_URL, "mangaupdates:" + q.name, MangaUpdates.searchBody(q.name), useCache), q)

    private suspend fun metron(token: String, q: Query, useCache: Boolean): List<Candidate> {
        val url = Metron.seriesSearch(q.name)
        return Metron.parseSeries(http.request(url, url, useCache = useCache, headers = Metron.auth(token)), q)
    }

    private suspend fun comicVine(key: String, q: Query, useCache: Boolean): List<Candidate> {
        val (url, safe) = ComicVine.volumeSearch(key, q.name)
        return ComicVine.parseVolumes(http.request(url, safe, useCache = useCache, check = CV_OK), q)
    }

    private suspend fun openLibrary(q: Query, useCache: Boolean): List<Candidate> {
        val url = OpenLibrary.search(q)
        val list = OpenLibrary.parse(http.request(url, url, useCache = useCache, check = JSON_OK), q)
        // ISBN gave nothing, or another book: try title + author.
        if (list.isEmpty() && q.isbn != null) {
            val q2 = q.copy(isbn = null)
            val u2 = OpenLibrary.search(q2)
            return OpenLibrary.parse(http.request(u2, u2, useCache = useCache, check = JSON_OK), q2)
        }
        return list
    }

    /** "Test key" in Settings: one ComicVine search. Returns null if it worked, else the error. */
    suspend fun testKey(key: String): UiText? = withContext(Dispatchers.IO) {
        try {
            val (url, safe) = ComicVine.volumeSearch(key, "Batman")
            ComicVine.check(http.request(url, safe, useCache = false))
            Log.i(TAG, "ComicVine key test: works")
            null
        } catch (e: BadKeyException) {
            Log.i(TAG, "ComicVine key test: rejected")
            ui(R.string.key_rejected)
        } catch (e: OfflineException) {
            ui(R.string.site_no_connection, "ComicVine")
        } catch (e: Exception) {
            ui(R.string.site_error, "ComicVine", e.why())
        }
    }

    /** "Test token" in Settings: one Metron search. Returns null if it worked, else the error. */
    suspend fun testMetronToken(token: String): UiText? = withContext(Dispatchers.IO) {
        try {
            val url = Metron.seriesSearch("Batman")
            http.request(url, url, useCache = false, headers = Metron.auth(token))
            Log.i(TAG, "Metron token test: works")
            null
        } catch (e: BadKeyException) {
            Log.i(TAG, "Metron token test: rejected")
            ui(R.string.token_rejected)
        } catch (e: OfflineException) {
            ui(R.string.site_no_connection, "Metron")
        } catch (e: RetryLaterException) {
            ui(R.string.site_busy, "Metron")
        } catch (e: Exception) {
            ui(R.string.site_error, "Metron", e.why())
        }
    }

    /** Download a cover picture into app storage (for books whose file has none). */
    suspend fun downloadCover(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(Http.requireHttps(url)).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", Http.USER_AGENT)
            }
            val bytes = try { conn.inputStream.use { dev.thorreader.app.io.Limits.readCapped(it, Http.MAX_IMAGE, "a cover") } } finally { conn.disconnect() }
            keepCover(bytes)?.first
        }.getOrNull()
    }

    /** The picture [bytes] kept as a book's cover: its file and height. Null: not a picture. Not on the main thread. */
    fun keepCover(bytes: ByteArray): Pair<String, Int>? {
        // Size-checked (no image bombs), kept at a cover's useful size.
        val bmp = dev.thorreader.app.io.SafeImages.decode(bytes, 1400) ?: return null
        val dir = File(app.filesDir, "covers").apply { mkdirs() }
        val out = File(dir, UUID.randomUUID().toString() + ".jpg")
        try {
            out.outputStream().use { if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw java.io.IOException("Cover not saved") }
        } catch (t: Throwable) {
            out.delete()
            throw t
        }
        return out.absolutePath to bmp.height
    }

    /** Small picture for the Edit info candidate list. */
    suspend fun thumbnail(url: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(Http.requireHttps(url)).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", Http.USER_AGENT)
            }
            try { conn.inputStream.use { Limits.readCapped(it, Http.MAX_IMAGE, "a cover").let { b -> dev.thorreader.app.io.SafeImages.decode(b, 200) } } } finally { conn.disconnect() }
        }.getOrNull()
    }

    // ---- one-time re-scan after the update ------------------------------------------------

    /**
     * First start after the step-13 update: re-read every book's file metadata with the new
     * rules (genres vs description, manga flag, ISBN...), then look them all up online.
     */
    private suspend fun rescanAfterUpdate() {
        val prefs = app.getSharedPreferences("thor_reader", android.content.Context.MODE_PRIVATE)
        if (prefs.getInt("meta_version", 1) >= META_VERSION) return
        val books = app.db.books().all()
        Log.i(TAG, "Metadata re-scan of ${books.size} books (new rules)")
        books.forEachIndexed { i, b ->
            dev.thorreader.app.Background.awaitAllowed()
            withContext(Dispatchers.Main) { status = ui(R.string.lookup_updating, i + 1, books.size) }
            val fresh = app.importer.rescan(b) ?: b.copy(genres = Genres.join(Genres.normalize(Genres.split(b.genres))), description = b.description ?: Genres.descriptionFrom(Genres.split(b.genres)))
            app.db.books().saveMeta(fresh.copy(lookupState = "pending", needsReview = false))
        }
        prefs.edit().putInt("meta_version", META_VERSION).apply()
        withContext(Dispatchers.Main) { status = null }
        Log.i(TAG, "Metadata re-scan done; looking all books up online")
    }

    private fun fmt(f: Float) = if (f == f.toLong().toFloat()) f.toLong().toString() else f.toString()

    companion object {
        const val META_VERSION = 3

        /** Answer checks before caching (see [Http.request]): ComicVine's status, and JSON at all. */
        private val CV_OK: (String) -> Unit = { ComicVine.check(it) }
        private val JSON_OK: (String) -> Unit = { org.json.JSONObject(it) }

        /** Open Library searches for one volume (one per name), at most. */
        const val MAX_VOLUME_SEARCHES = 6
    }
}
