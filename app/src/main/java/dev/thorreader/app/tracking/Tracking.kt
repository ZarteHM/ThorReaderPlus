package dev.thorreader.app.tracking

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.BuildConfig
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.ui.LibraryLogic
import dev.thorreader.app.ui.MangaShelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reading lists (Settings → Reading lists): AniList and MyAnimeList for manga,
 * Hardcover for books. When a book closes (or is marked completed) the list entry of its series
 * moves forward: chapter / volume read, "Reading", "Completed" at the end of the series.
 *
 * Nothing runs in the background and nothing is sent until an account is connected. A series is
 * only linked to a work when the site has one with exactly its name; otherwise it waits under
 * "To link" in Settings and the user picks. Lists only ever move forward.
 */
class Tracking(private val app: ThorApp) {
    private val prefs = app.getSharedPreferences("tracking", Context.MODE_PRIVATE)
    private val secrets get() = app.lookup.secrets
    private val lock = Mutex()

    /** Update the lists when a book closes (on by default once an account is connected). */
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set

    fun updateEnabled(on: Boolean) {
        enabled = on
        prefs.edit().putBoolean("enabled", on).apply()
    }

    // ---- accounts --------------------------------------------------------------------------------

    /** The account name per connected service. */
    val accounts = androidx.compose.runtime.mutableStateMapOf<Service, String>().apply {
        Service.entries.forEach { s -> prefs.getString("user_${s.name}", null)?.let { if (token(s) != null) put(s, it) } }
    }

    fun connected(s: Service) = accounts.containsKey(s)

    private fun token(s: Service): String? = secrets.read("trk_${s.name}")

    /** The app's id on AniList / MyAnimeList: from the build, or typed in Settings. */
    fun clientId(s: Service): String = prefs.getString("client_${s.name}", null)?.takeIf { it.isNotBlank() } ?: builtInClientId(s)

    /** The id this build comes with (gradle.properties), or "" (then Settings asks for one). */
    fun builtInClientId(s: Service): String = when (s) {
        Service.ANILIST -> BuildConfig.ANILIST_CLIENT_ID
        Service.MAL -> BuildConfig.MAL_CLIENT_ID
        Service.HARDCOVER -> ""
    }

    fun setClientId(s: Service, id: String) {
        prefs.edit().putString("client_${s.name}", id.trim()).apply()
    }

    /** For Settings: the last thing that happened per service. */
    val status = androidx.compose.runtime.mutableStateMapOf<Service, String>()

    /** Recent list changes, newest first ("AniList: Blue Period → ch. 47"). */
    val activity = mutableStateListOf<String>().apply {
        addAll(prefs.getString("activity", "")!!.split('\n').filter { it.isNotBlank() })
    }

    private fun note(line: String) {
        Log.i(TAG, "Tracking: $line")
        app.scope.launch(Dispatchers.Main) {
            activity.add(0, line)
            while (activity.size > 12) activity.removeAt(activity.size - 1)
            prefs.edit().putString("activity", activity.joinToString("\n")).apply()
        }
    }

    private fun report(s: Service, msg: String, log: String = msg) {
        Log.i(TAG, "Tracking ${s.label}: $log")
        app.scope.launch(Dispatchers.Main) { status[s] = msg }
    }

    /** Opens the site's sign-in page in the browser; it comes back through [AuthActivity]. */
    fun connect(s: Service): String? {
        val id = clientId(s).ifBlank { return "Enter the app's Client ID first." }
        val state = s.name.lowercase(Locale.US) + randomToken(24)
        val url = when (s) {
            Service.ANILIST -> TrackApi.AniList.authorizeUrl(id, state)
            Service.MAL -> {
                val verifier = randomToken(64)
                prefs.edit().putString("mal_verifier", verifier).apply()
                TrackApi.Mal.authorizeUrl(id, verifier, state)
            }
            Service.HARDCOVER -> return "Paste your Hardcover API token."
        }
        // A one-time sign-in waiting for its answer: thorreaderplus://auth can be opened by any
        // app or web page, so an answer is only taken while this is pending (and only once).
        prefs.edit().putString("pending_service", s.name).putString("pending_state", state)
            .putLong("pending_until", System.currentTimeMillis() + AuthCheck.PENDING_MS).commit()
        app.openWebPage(url)
        return null
    }

    private fun clearPending() {
        prefs.edit().remove("pending_service").remove("pending_state").remove("pending_until")
            .remove("mal_verifier").remove("mal_state").commit()
    }

    /**
     * The browser came back to thorreaderplus://auth (AniList: #access_token=…&state=…,
     * MyAnimeList: ?code=…&state=…). Anything that doesn't answer the sign-in started in
     * [connect] (other service, wrong state, too late, already used) is ignored.
     */
    @Synchronized
    fun authReturned(uri: Uri) {
        val fragment = uri.fragment.orEmpty().split('&').associate { it.substringBefore('=') to Uri.decode(it.substringAfter('=', "")) }
        val access = fragment["access_token"]?.takeIf { it.isNotBlank() }
        val code = uri.getQueryParameter("code")?.takeIf { it.isNotBlank() }
        val state = uri.getQueryParameter("state") ?: fragment["state"]
        val error = uri.getQueryParameter("error") ?: fragment["error"]
        val pendingService = prefs.getString("pending_service", null)
        val pendingState = prefs.getString("pending_state", null)
        val pendingUntil = prefs.getLong("pending_until", 0L)
        val service = when {
            access != null -> Service.ANILIST
            code != null -> Service.MAL
            error != null -> Service.entries.firstOrNull { it.name == pendingService }
            else -> null
        }
        // AniList's implicit sign-in may not hand the state back: then the pending sign-in (one
        // use, 10 minutes) is the guard, and a state that is there must match. MyAnimeList's must.
        if (service == null || !AuthCheck.accepts(
                pendingService, pendingState, pendingUntil, System.currentTimeMillis(),
                service.name, state, stateRequired = service == Service.MAL,
            )
        ) {
            Log.w(TAG, "Tracking: sign-in answer ignored (no sign-in waiting for it)")
            return
        }
        val verifier = prefs.getString("mal_verifier", null)
        clearPending() // one use only
        app.scope.launch {
            when {
                error != null -> report(service, "Sign-in cancelled ($error).")
                access != null -> signedIn(Service.ANILIST) {
                    // Checked before it's stored: a bad token never replaces a working one.
                    val name = TrackApi.AniList.viewer(access)
                    secrets.write("trk_ANILIST", access)
                    name
                }
                code != null -> signedIn(Service.MAL) {
                    if (verifier == null) throw IOException("sign-in expired, try again")
                    val t = TrackApi.Mal.exchange(clientId(Service.MAL), code, verifier)
                    val name = TrackApi.Mal.me(t.access)
                    saveMal(t)
                    name
                }
            }
        }
    }

    /** Hardcover: the API token from hardcover.app → Settings → API. Returns a message. */
    suspend fun saveHardcoverToken(raw: String): String {
        val t = TrackApi.Hardcover.clean(raw)
        if (t.isEmpty()) return "Paste the token first."
        return signedIn(Service.HARDCOVER) {
            val (id, name) = TrackApi.Hardcover.me(t)
            secrets.write("trk_HARDCOVER", t)
            prefs.edit().putLong("hc_user", id).apply()
            name
        }
    }

    private suspend fun signedIn(s: Service, check: () -> String): String {
        val msg = try {
            val name = withContext(Dispatchers.IO) { check() }
            withContext(Dispatchers.Main) {
                accounts[s] = name
                prefs.edit().putString("user_${s.name}", name).apply()
            }
            "Connected as $name."
        } catch (e: IOException) {
            // A new token is only stored once it worked: a connected account stays connected.
            "Couldn't connect: ${e.message}"
        } catch (e: org.json.JSONException) {
            "Couldn't connect: unexpected answer"
        }
        report(s, msg, log = if (msg.startsWith("Connected as")) "connected" else msg) // no account name in the log
        return msg
    }

    fun disconnect(s: Service) {
        secrets.write("trk_${s.name}", null)
        if (s == Service.MAL) secrets.write("trk_MAL_refresh", null)
        accounts.remove(s)
        status.remove(s)
        prefs.edit().remove("user_${s.name}").apply()
        Log.i(TAG, "Tracking: ${s.label} disconnected")
    }

    private fun saveMal(t: TrackApi.Mal.Tokens) {
        secrets.write("trk_MAL", t.access)
        t.refresh?.let { secrets.write("trk_MAL_refresh", it) }
        prefs.edit().putLong("mal_expires", t.expiresAt).apply()
    }

    /** A usable token, refreshing MyAnimeList's when it's about to run out. */
    private fun liveToken(s: Service): String? {
        val t = token(s) ?: return null
        if (s != Service.MAL) return t
        if (System.currentTimeMillis() < prefs.getLong("mal_expires", 0L) - 86_400_000L) return t
        val refresh = secrets.read("trk_MAL_refresh") ?: return t
        return runCatching { TrackApi.Mal.refresh(clientId(s), refresh).also(::saveMal).access }
            .onFailure { if (it is SignedOutException) lostSignIn(s) }
            .getOrNull()
    }

    private fun lostSignIn(s: Service) {
        report(s, "The sign-in expired: connect again.")
        app.scope.launch(Dispatchers.Main) { disconnect(s); status[s] = "The sign-in expired: connect again." }
    }

    // ---- links: series / book -> work ------------------------------------------------------------

    /** A linked work, or [NOT_TRACKED]. */
    data class Link(val id: Long, val title: String)

    /** Everything Settings lists: key -> name shown (series name or book title). */
    val known = androidx.compose.runtime.mutableStateMapOf<String, String>().apply {
        prefs.all.keys.filter { it.startsWith("name_") }.forEach { k -> put(k.removePrefix("name_"), prefs.getString(k, "")!!) }
    }

    /** Bumped when a link changes (Settings redraws). */
    var linksVersion by mutableStateOf(0)
        private set

    fun link(s: Service, key: String): Link? = prefs.getString("link_${s.name}_$key", null)?.let {
        Link(it.substringBefore('|').toLongOrNull() ?: return null, it.substringAfter('|'))
    }

    fun setLink(s: Service, key: String, work: Work?) {
        val v = if (work == null) "$NOT_TRACKED|Not tracked" else "${work.id}|${work.title}"
        prefs.edit().putString("link_${s.name}_$key", v).remove("missing_${s.name}_$key")
            .putInt("hc_pages_$key", work?.pages ?: 0).apply()
        linksVersion++
        Log.i(TAG, "Tracking: ${s.label} link for '${known[key]}' -> ${work?.title ?: "not tracked"}")
    }

    fun unlink(s: Service, key: String) {
        prefs.edit().remove("link_${s.name}_$key").apply()
        linksVersion++
    }

    /** No exact match found: waits for the user under "To link". */
    fun missing(s: Service, key: String) = prefs.getBoolean("missing_${s.name}_$key", false)

    private fun remember(key: String, name: String) {
        if (known[key] == name) return
        prefs.edit().putString("name_$key", name).apply()
        app.scope.launch(Dispatchers.Main) { known[key] = name }
    }

    /** Which services a key belongs to: manga series -> AniList / MyAnimeList; books -> Hardcover. */
    fun servicesFor(key: String): List<Service> =
        if (key.startsWith("m:")) listOf(Service.ANILIST, Service.MAL) else listOf(Service.HARDCOVER)

    /**
     * Search a site by hand (Settings → Change). For the series' own [name] every search term is
     * tried; results come best first, compared with [name].
     */
    suspend fun search(s: Service, term: String, name: String = term): List<Work> = withContext(Dispatchers.IO) {
        try {
            val token = if (s == Service.ANILIST) token(s) else liveToken(s) ?: return@withContext emptyList()
            val one: (String) -> List<Work> = { t ->
                when (s) {
                    Service.ANILIST -> TrackApi.AniList.search(t, token)
                    Service.MAL -> TrackApi.Mal.search(t, token!!)
                    Service.HARDCOVER -> TrackApi.Hardcover.search(t, token!!)
                }
            }
            if (term.trim() == name.trim()) find(name, null, one).second
            else TrackLogic.rank(term, one(term)).map { it.first }
        } catch (e: IOException) {
            report(s, "Search failed: ${e.message}")
            emptyList()
        } catch (e: org.json.JSONException) {
            emptyList()
        }
    }

    // ---- the reader's hook -----------------------------------------------------------------------

    private var lastSent: String? = null

    /** A book closed, or was marked completed: move its list entries forward. */
    fun bookClosed(book: Book, why: String) {
        if (!enabled || accounts.isEmpty()) return
        // Same place as last time (lid closed, then the book closed): nothing new to say.
        val sig = "${book.id}:${(book.progress * 1000).toInt()}:${book.completedAt != null}"
        if (sig == lastSent) return
        lastSent = sig
        app.scope.launch(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                runCatching { update(book, why) }.onFailure { Log.w(TAG, "Tracking: '${book.title}' not sent", it) }
            }
        }
    }

    private fun update(book: Book, why: String) {
        val type = LibraryLogic.typeOf(book)
        if (type == LibraryLogic.BOOKS) {
            if (connected(Service.HARDCOVER)) updateBook(book, why)
            return
        }
        if (type != LibraryLogic.MANGA) return // western comics: no list site for them yet
        val unit = MangaShelf.unitOf(book)
            ?: book.seriesNumber?.let { MangaUnits.Unit(book.series, MangaUnits.Kind.VOLUME, it, null) }
            ?: return
        val series = unit.series?.takeIf { it.isNotBlank() } ?: book.series ?: return
        val key = "m:" + (seriesKey(series) ?: return)
        remember(key, series)
        val u = TrackLogic.mangaUpdate(unit, book.progress, book.completedAt != null) ?: return
        for (s in listOf(Service.ANILIST, Service.MAL)) {
            if (!connected(s)) continue
            try {
                val token = liveToken(s) ?: continue
                val link = link(s, key) ?: autoLinkManga(s, key, series, token) ?: continue
                if (link.id == NOT_TRACKED) continue
                val (work, entry) = if (s == Service.ANILIST) TrackApi.AniList.entry(link.id, token) else TrackApi.Mal.entry(link.id, token)
                val next = TrackLogic.nextMangaEntry(u, entry, work) ?: continue
                if (s == Service.ANILIST) TrackApi.AniList.save(link.id, next, token) else TrackApi.Mal.save(link.id, next, token)
                val what = if (u.byVolume) "vol. ${next.volumes}" else "ch. ${next.chapters}"
                val done = if (next.status == ListStatus.COMPLETED) ", completed" else ""
                note("${s.label}: ${work.title} → $what$done")
                report(s, "Updated ${work.title} ($what$done).")
            } catch (e: SignedOutException) {
                lostSignIn(s)
            } catch (e: IOException) {
                report(s, "Couldn't update '$series' ($why): ${e.message}")
            } catch (e: org.json.JSONException) {
                report(s, "Couldn't update '$series': unexpected answer")
            }
        }
    }

    /**
     * Search a site under each of [TrackLogic.searchTerms] of [name] (a name with a word the
     * site doesn't know finds nothing) until one result is surely [name]. Returns that work, or
     * null, and every result found, best first (the suggestions under "To link").
     */
    private fun find(name: String, author: String?, search: (String) -> List<Work>): Pair<Work?, List<Work>> {
        val found = mutableListOf<Work>()
        for (term in TrackLogic.searchTerms(name)) {
            found += search(term)
            TrackLogic.bestMatch(name, found, author)?.let { return it to TrackLogic.rank(name, found).map { r -> r.first } }
        }
        return null to TrackLogic.rank(name, found).map { it.first }
    }

    /**
     * Try again to link every series / book waiting under "To link" (Settings → Reading lists is
     * open): a newer version may find what an older one didn't, without reading a volume first.
     * Only links; lists are updated when a volume or book closes. Returns how many were linked.
     */
    suspend fun retryMissing(): Int = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext 0
        var linked = 0
        lock.withLock {
            for ((key, name) in known.toMap()) for (s in servicesFor(key)) {
                if (!connected(s) || link(s, key) != null || !missing(s, key)) continue
                val token = runCatching { liveToken(s) }.getOrNull() ?: continue
                val work = runCatching {
                    if (key.startsWith("m:")) findManga(s, name, token)
                    else find(name, null) { TrackApi.Hardcover.search(it, token) }.first
                }.onFailure { Log.w(TAG, "Tracking: '$name' not linked again", it) }.getOrNull() ?: continue
                withContext(Dispatchers.Main) { setLink(s, key, work) }
                note("${s.label}: $name linked to ${work.title}")
                linked++
            }
        }
        linked
    }

    /** The series on AniList / MyAnimeList; AniList also gives the MyAnimeList id. */
    private fun findManga(s: Service, series: String, token: String): Work? {
        val anilistHit = runCatching { find(series, null) { TrackApi.AniList.search(it, token(Service.ANILIST)) }.first }.getOrNull()
        return when (s) {
            Service.ANILIST -> anilistHit
            else -> anilistHit?.malId?.let { Work(Service.MAL, it, anilistHit.title) }
                ?: find(series, null) { TrackApi.Mal.search(it, token) }.first
        }
    }

    /** Find the series on the site by its name; AniList also gives the MyAnimeList id. */
    private fun autoLinkManga(s: Service, key: String, series: String, token: String): Link? {
        val work = findManga(s, series, token)
        if (work == null) {
            prefs.edit().putBoolean("missing_${s.name}_$key", true).apply()
            app.scope.launch(Dispatchers.Main) { linksVersion++ }
            report(s, "'$series' needs linking: Settings → Reading lists.")
            return null
        }
        setLink(s, key, work)
        return Link(work.id, work.title)
    }

    private fun updateBook(book: Book, why: String) {
        val s = Service.HARDCOVER
        val key = "b:${book.id}"
        remember(key, book.title)
        val done = book.completedAt != null
        if (!done && book.progress <= 0.005f) return
        try {
            val token = liveToken(s) ?: return
            val link = link(s, key) ?: run {
                val hit = find(book.title, book.author) { TrackApi.Hardcover.search(it, token) }.first
                if (hit == null) {
                    prefs.edit().putBoolean("missing_${s.name}_$key", true).apply()
                    app.scope.launch(Dispatchers.Main) { linksVersion++ }
                    report(s, "'${book.title}' needs linking: Settings → Reading lists.")
                    return
                }
                setLink(s, key, hit)
                Link(hit.id, hit.title)
            }
            if (link.id == NOT_TRACKED) return
            val userId = prefs.getLong("hc_user", 0L).takeIf { it > 0 } ?: TrackApi.Hardcover.me(token).first.also {
                prefs.edit().putLong("hc_user", it).apply()
            }
            val pages = prefs.getInt("hc_pages_$key", 0).takeIf { it > 0 } ?: book.displayPages.coerceAtLeast(1)
            val u = TrackLogic.bookUpdate(book.progress, done, pages) ?: return
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val ub = TrackApi.Hardcover.userBook(link.id, userId, token)
            if (ub?.status == TrackApi.Hardcover.READ && !u.finished) return // read before; a re-read isn't guessed
            if (ub?.pages != null && ub.pages >= u.pages && (ub.status == TrackApi.Hardcover.READ || !u.finished)) return
            val status = if (u.finished) TrackApi.Hardcover.READ else TrackApi.Hardcover.READING
            val ubId = ub?.id ?: TrackApi.Hardcover.addBook(link.id, status, token)
            if (ub != null && ub.status != status) TrackApi.Hardcover.setStatus(ub.id, status, token)
            TrackApi.Hardcover.saveRead(
                ubId, ub?.readId, u.pages, ub?.startedAt ?: today,
                if (u.finished) (ub?.finishedAt ?: today) else null, ub?.editionId, token,
            )
            val what = if (u.finished) "read" else "p. ${u.pages}/$pages"
            note("${s.label}: ${link.title} → $what")
            report(s, "Updated ${link.title} ($what).")
        } catch (e: SignedOutException) {
            lostSignIn(s)
        } catch (e: IOException) {
            report(s, "Couldn't update '${book.title}' ($why): ${e.message}")
        } catch (e: org.json.JSONException) {
            report(s, "Couldn't update '${book.title}': unexpected answer")
        }
    }

    private fun randomToken(n: Int): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val r = SecureRandom()
        return String(CharArray(n) { chars[r.nextInt(chars.length)] })
    }

    /** The rule for taking a sign-in answer (pure, for tests). */
    object AuthCheck {
        /** How long a started sign-in waits for its answer. */
        const val PENDING_MS = 10 * 60_000L

        fun accepts(
            pendingService: String?, pendingState: String?, pendingUntil: Long, now: Long,
            service: String, returnedState: String?, stateRequired: Boolean,
        ): Boolean {
            if (pendingService == null || pendingState == null) return false
            if (pendingService != service) return false
            if (now > pendingUntil || pendingUntil - now > PENDING_MS) return false
            if (returnedState == null) return !stateRequired
            return java.security.MessageDigest.isEqual(returnedState.toByteArray(), pendingState.toByteArray())
        }
    }

    companion object {
        /** A link set to "don't track this". */
        const val NOT_TRACKED = -1L

        const val ANILIST_DEV_PAGE = "https://anilist.co/settings/developer"
        const val MAL_DEV_PAGE = "https://myanimelist.net/apiconfig"
    }
}
