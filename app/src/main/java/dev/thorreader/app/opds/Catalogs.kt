package dev.thorreader.app.opds

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import dev.thorreader.app.R
import dev.thorreader.app.SaidException
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.OnlineLogic
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.megabytes
import dev.thorreader.app.said
import dev.thorreader.app.ui
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** The server is there, but not with what was asked for. [gone]: it has nothing at that address. */
internal class Refused(said: UiText, val gone: Boolean = false, named: UiText = said) : Answered(said, named)

/** The server, or what stands before it, answered with an error. [named]: the same as [said], with the catalog's name for its address. */
internal sealed class Answered(said: UiText, val named: UiText) : SaidException(said)

/** A gateway answers for a server that doesn't. */
internal class Unanswered(said: UiText, named: UiText = said) : Answered(said, named)

/** The server wants a sign-in, or another one. */
internal class SignInRefused(said: UiText) : SaidException(said)

/** The requests about books to one catalog; given up when the coroutine is cancelled. */
internal interface CatalogAsk : ServerAsk, SendAsk {
    suspend fun picture(url: String): ByteArray
}

/** One saved OPDS catalog. The password is kept encrypted (Android Keystore), never in the clear. */
data class Catalog(val id: String, val name: String, val url: String, val user: String?, val password: String?) {
    val host: String get() = runCatching { URL(url).host }.getOrDefault(url)

    /** The same address and sign-in: what [other] was answered is still true. */
    internal fun asks(other: Catalog): Boolean = id == other.id && url == other.url && user == other.user && password == other.password
}

/**
 * The user's OPDS catalogs (Settings → Catalogs): saved list, fetching pages and covers,
 * and downloading a book into Download/Thor Reader, then adding it to the library.
 * HTTPS only, except plain http for a catalog on the home network (see [secure]). A catalog's
 * sign-in is sent only to its own server, and over http only to an IP address (see [signInAllowed]).
 */
class Catalogs(private val app: ThorApp) {
    private val prefs = app.getSharedPreferences("opds", Context.MODE_PRIVATE)

    /** Saved catalogs, in order (a state list: Settings updates as it changes). */
    val list = mutableStateListOf<Catalog>().apply { addAll(load()) }

    private fun load(): List<Catalog> = runCatching {
        val arr = JSONArray(prefs.getString("catalogs", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Catalog(
                o.getString("id"), o.getString("name"), o.getString("url"),
                o.optString("user").ifEmpty { null },
                o.optString("pw").ifEmpty { null }?.let { Secrets.decrypt(it) },
            )
        }
    }.onFailure { Log.w(TAG, "Catalogs: couldn't read the saved list", it) }.getOrDefault(emptyList())

    private fun save() {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().put("id", c.id).put("name", c.name).put("url", c.url)
                    .put("user", c.user ?: "").put("pw", c.password?.let { Secrets.encrypt(it) } ?: ""),
            )
        }
        prefs.edit().putString("catalogs", arr.toString()).apply()
    }

    /**
     * Check [url] is an OPDS catalog (with the sign-in, if any) and save it. Returns an error
     * message, or null when added.
     */
    suspend fun add(name: String, url: String, user: String?, password: String?, id: String? = null): UiText? {
        val (c, feed) = try {
            val (u, urlUser, urlPassword) = address(url)
            check(
                Catalog(
                    id?.takeIf { wanted -> list.none { it.id == wanted } } ?: UUID.randomUUID().toString(), name.trim(), u,
                    user?.trim()?.ifEmpty { null } ?: urlUser, password?.ifEmpty { null } ?: urlPassword,
                ),
            )
        } catch (e: IOException) {
            return e.said ?: ui(R.string.catalog_not_opened)
        }
        withContext(Dispatchers.Main) {
            list += c
            save()
            cameBack(list.last())
            app.follows.catalogAdded(list.last())
            app.online.added(list.last())
        }
        Log.i(TAG, "Catalogs: added '${c.host}' (${feed.entries.size} entries on its first page)")
        return null
    }

    /**
     * Check what the form of [was] says like [add], and put it in its place, with the same id: its downloads, its series and their
     * places stay. [password] empty: the saved one, see [CatalogEdit.signIn]. Returns an error message (nothing has changed then),
     * or null when saved.
     */
    suspend fun update(was: Catalog, name: String, url: String, user: String, password: String): UiText? {
        val (now, _) = try {
            val (u, urlUser, urlPassword) = address(url)
            val signIn = CatalogEdit.signIn(was, u, user, password, urlUser, urlPassword)
            if (signIn.again) return ui(R.string.catalogs_password_again)
            val next = Catalog(was.id, name.trim(), u, signIn.user, signIn.password)
            // Only the name is new: nothing to ask the server. (An empty name is taken from it.)
            if (next.name.isNotEmpty() && next.asks(was)) next to null else check(next)
        } catch (e: IOException) {
            return e.said ?: ui(R.string.catalog_not_opened)
        }
        withContext(Dispatchers.Main) {
            val at = list.indexOfFirst { it.id == was.id }
            if (at < 0) return@withContext // removed meanwhile
            val before = list[at]
            list[at] = now
            save()
            if (!now.asks(before)) {
                // What the old address, or the old sign-in, was answered.
                digests.remove(digestKey(before))
                thumbs.clear()
                app.serverInfo.results.remove(now.id)
                if (app.catalogVisit?.catalog == now.id) app.catalogVisit = null
                app.online.changed(now)
            }
            app.follows.catalogChanged(before, now)
        }
        Log.i(TAG, "Catalogs: changed '${now.host}'")
        return null
    }

    /** The address [url] as typed, without the sign-in it may have, and that sign-in. Throws what is wrong with it. */
    private fun address(url: String): Triple<String, String?, String?> {
        // Plain http:// only for a catalog on the home network (Suwayomi, Kavita, Komga…).
        val trimmed = url.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) &&
            !Opds.isLocalHost(runCatching { URL(trimmed).host }.getOrNull())
        ) throw SaidException(HTTPS_ONLY)
        val typed = normalize(url) ?: throw said(R.string.catalog_enter_address)
        // "https://name:password@server/opds": the sign-in is kept like the fields' (the password
        // encrypted), and the saved address is without it.
        return Opds.splitSignIn(typed)
    }

    /** Opens [asked]: the catalog to save, with its OPDS address and a name, and its first page. Throws when there is none. */
    private suspend fun check(asked: Catalog): Pair<Catalog, Opds.Feed> {
        val u = asked.url
        var c = asked.copy(name = asked.name.ifEmpty { URL(u).host.removePrefix("www.") })
        // Over plain http the sign-in only goes to an IP address (never sent in the clear to a
        // name the network in use could point anywhere): say so instead of saving it unused.
        if (c.user != null && c.password != null && !signInAllowed(u)) throw SaidException(HTTP_SIGN_IN)
        val feed = try {
            feed(c, u)
        } catch (e: IOException) {
            // Only the server's address (Suwayomi: http://192.168.1.20:4567): try its OPDS path.
            val bare = URL(u).path.trimEnd('/').isEmpty()
            var found: Pair<String, Opds.Feed>? = null
            if (bare) for (path in listOf(SUWAYOMI_PATH, CALIBRE_PATH)) {
                val a = u.trimEnd('/') + path
                found = runCatching { a to feed(c.copy(url = a), a) }.getOrNull()
                if (found != null) break
            }
            val (alt, f) = found ?: throw e
            c = c.copy(url = alt)
            f
        }
        return c.copy(name = asked.name.ifEmpty { feed.title.ifBlank { c.name } }) to feed
    }

    /** Is [c] still saved with the same address and sign-in? Else an answer to it comes too late. */
    internal fun isCurrent(c: Catalog): Boolean = list.any { it.asks(c) }

    /**
     * [c] was removed before, and is added again: what was downloaded from it is its own again (its automatic downloads would never
     * go on, [sourceOf] being an id nothing has any more).
     */
    private fun cameBack(c: Catalog) = synchronized(prefs) {
        val all = prefs.all
        val print = printOf(c)
        val before = all.filter { (k, v) -> k.startsWith(GONE) && v == print }.keys.mapTo(HashSet()) { it.removePrefix(GONE) }
        if (before.isEmpty()) return@synchronized
        prefs.edit().apply {
            OnlineLogic.movedSources(all.filterKeys { it.startsWith("src_") }, before, c.id).forEach { (k, v) -> putString(k, v) }
            OnlineLogic.backRows(all, before, c.id).forEach { (old, line) ->
                line?.let { putString(it.first, it.second) }
                remove(old)
            }
            before.forEach { remove(GONE + it) }
        }.apply()
        app.online.moved(before, c.id)
    }

    /** What tells the catalog [c] again once it is removed: neither its address nor its sign-in can be read in it. */
    private fun printOf(c: Catalog): String = catalogPrint(c.url, c.user)

    fun remove(c: Catalog) {
        list.removeAll { it.id == c.id }
        save()
        app.online.forget(c.id)
        app.streams.forget(c.id)
        app.follows.forget(c.id)
        // Its remembered downloads go too (the books stay in the library): put aside, in case it is added again.
        prefs.edit().apply {
            OnlineLogic.leftRows(prefs.all, c.id).forEach { (k, v) -> putString(k, v) }
            prefs.all.keys.filter { it.startsWith("file_${c.id}_") || it.startsWith("got_${c.id}_") }.forEach(::remove)
            putString(GONE + c.id, printOf(c))
        }.apply()
        Log.i(TAG, "Catalogs: removed '${c.host}'")
    }

    // ---- network ---------------------------------------------------------------------------------

    /** The last Digest challenge of each catalog that asks for one, by its [digestKey]: never one of another address it had. */
    private val digests = java.util.concurrent.ConcurrentHashMap<String, DigestAuth>()

    private fun digestKey(c: Catalog) = c.id + "|" + c.url

    /** One feed page (OPDS 1 or 2). */
    suspend fun feed(c: Catalog, url: String): Opds.Feed = withContext(Dispatchers.IO) { readFeed(c, url) }

    private fun readFeed(c: Catalog, url: String, call: PageCall? = null): Opds.Feed {
        val (body, finalUrl) = get(c, url, MAX_FEED, "application/atom+xml, application/opds+json, application/json;q=0.9, */*;q=0.5", call)
        return try {
            val words = ThorApp.instance.words
            Opds.parse(body, finalUrl, Opds.Fallback(words.getString(R.string.untitled), words.getString(R.string.more), words.getString(R.string.filters_catalog)))
        } catch (e: Exception) {
            Log.w(TAG, "Catalogs: invalid catalog (${e.javaClass.simpleName})")
            throw Refused(ui(R.string.not_a_catalog))
        }
    }

    /** Asks [c] about its books, one request at a time by whoever holds it. */
    internal fun asking(c: Catalog): CatalogAsk = object : CatalogAsk {
        override suspend fun feed(url: String) = givenUp { readFeed(c, url, it) }
        override suspend fun template(root: Opds.Feed) = root.searchTemplate ?: root.searchDescription?.let { d ->
            val (body, url) = givenUp { get(c, d, MAX_FEED, "application/opensearchdescription+xml, */*;q=0.5", it) }
            runCatching { Opds.searchTemplate(body, url) }.getOrNull()
        }
        override suspend fun text(url: String) = givenUp { String(get(c, url, MAX_FEED, "application/json, */*;q=0.5", it).first, Charsets.UTF_8) }
        override suspend fun picture(url: String) = givenUp { get(c, url, MAX_COVER, "image/*", it).first }
        override suspend fun fresh(url: String) = givenUp { call ->
            if (!sameOrigin(c.url, url)) throw IOException()
            open(c, url, "application/json", call, fresh = true).use {
                String(dev.thorreader.app.io.Limits.readCapped(it.stream, MAX_FEED, "a catalog answer"), Charsets.UTF_8)
            }
        }

        override suspend fun post(url: String, json: String) = givenUp { call ->
            val u = secure(url, c)
            if (u != url || !sameOrigin(c.url, u) || json.length > MAX_FEED) throw IOException()
            val bytes = json.toByteArray()
            if (bytes.size > MAX_FEED) throw IOException()
            val signed = c.user != null && c.password != null && signInAllowed(u)
            postJson(bytes, signed) { challenge ->
                if (call.cancelled) throw IOException()
                if (challenge != null) digests[digestKey(c)] = challenge
                connection(c, u, "application/json", call, signed, "POST", challenge ?: digests[digestKey(c)])
            }
        }
    }

    /** [block] off the main thread; its connection is closed as soon as the coroutine is cancelled. */
    private suspend fun <T> givenUp(block: (PageCall) -> T): T {
        val call = PageCall()
        return try {
            coroutineScope {
                val watch = launch(Dispatchers.IO) { try { awaitCancellation() } finally { call.cancel() } }
                withContext(Dispatchers.IO) { block(call) }.also { watch.cancel() }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive() // (the connection closed by us is no failure)
            throw e
        }
    }

    /** The search template of [feed] (fetching its OpenSearch description if needed), or null. */
    suspend fun searchTemplate(c: Catalog, feed: Opds.Feed): String? = feed.searchTemplate ?: feed.searchDescription?.let { d ->
        withContext(Dispatchers.IO) {
            runCatching { get(c, d, MAX_FEED, "application/opensearchdescription+xml, */*;q=0.5").let { (b, u) -> Opds.searchTemplate(b, u) } }.getOrNull()
        }
    }

    /** 12 MB of them, in KB. */
    private val thumbs = CoverCache<Bitmap>(12 * 1024) { it.allocationByteCount / 1024 }

    /** Memory is short: drop the catalog covers (fetched again when shown). */
    fun trimThumbnails() = thumbs.clear()

    /**
     * The cover of a catalog row: its own picture, else - a Suwayomi series whose server can't
     * serve its cover (its thumbnails folder missing: "HTTP 500") - the first page of its first
     * volume (asking for that volume's details first makes the server fetch its pages), asked for [tries] times.
     */
    suspend fun cover(c: Catalog, e: Opds.Entry, widthPx: Int, tries: Int = 4): Bitmap? {
        e.thumbnail?.let { u -> thumbnail(c, u, widthPx)?.let { return it } }
        val (base, id) = suwayomi(e) ?: return null
        val page = firstPage(base, id)
        thumbs.get(page, widthPx)?.let { return it }
        runCatching { feed(c, "$base/api/opds/v1.2/series/$id/chapter/1/metadata") }
        // The server may still be fetching that volume's pages from its source: a few tries.
        repeat(tries) { attempt ->
            if (attempt > 0) kotlinx.coroutines.delay(1500L * attempt)
            thumbnail(c, page, widthPx)?.let { return it }
        }
        return null
    }

    /**
     * After [cover] found nothing: waits until another part of the app has loaded that picture. The server
     * is not asked again and again: at most once, when the one that came is too small for [widthPx].
     */
    internal suspend fun lateCover(c: Catalog, e: Opds.Entry, widthPx: Int): LateCover<Bitmap>? {
        val urls = listOfNotNull(e.thumbnail, suwayomi(e)?.let { (base, id) -> firstPage(base, id) })
        if (urls.isEmpty()) return null
        val (url, picture) = thumbs.await(urls)
        return thumbnail(c, url, widthPx)?.let { LateCover(it, true) } ?: LateCover(picture, false)
    }

    /** [cover] once more, with a single try: the user is back, the server may be too. A few at a time, a screen of covers can be missing. */
    suspend fun coverAgain(c: Catalog, e: Opds.Entry, widthPx: Int): Bitmap? = again.withPermit { cover(c, e, widthPx, tries = 1) }

    private val again = Semaphore(3)

    /** A Suwayomi series: its server's address and its number there. */
    private fun suwayomi(e: Opds.Entry): Pair<String, String>? {
        val id = e.id.removePrefix("urn:suwayomi:manga:").takeIf { e.id.startsWith("urn:suwayomi:manga:") && it.all(Char::isDigit) } ?: return null
        val base = e.navigation?.href?.substringBefore("/api/opds/")?.takeIf { it.startsWith("http") } ?: return null
        return base to id
    }

    private fun firstPage(base: String, id: String) = "$base/api/v1/manga/$id/chapter/1/page/0"

    /** The cover [url] if it is in memory already, at least [widthPx] wide. Asks for nothing. */
    fun keptThumbnail(url: String, widthPx: Int): Bitmap? = thumbs.get(url, widthPx)

    /** A cover thumbnail (for a place [widthPx] wide), cached in memory; null if it can't be loaded. */
    suspend fun thumbnail(c: Catalog, url: String, widthPx: Int): Bitmap? {
        thumbs.get(url, widthPx)?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val (bytes, _) = get(c, url, MAX_THUMB, "image/*")
                // Size-checked (no image bombs from a catalog), decoded at the shown size.
                dev.thorreader.app.io.SafeImages.decode(bytes, widthPx * 2)
                    ?: throw IOException("not a picture it can show (${bytes.size} bytes)")
            }.onFailure { Log.w(TAG, "Catalogs: cover from '${c.host}' not shown: ${it.message}") }
                .getOrNull()?.also { thumbs.put(url, widthPx, it) }
        }
    }

    /**
     * Download [link] of [entry] into Download/Thor Reader and add it to the library. [progress]
     * gets 0..1 (or -1 when the size is unknown). Returns null when done, else an error message.
     * [source]: the online series it is part of.
     * [waiting]: its row on the Downloads screen, if it has one already; cancelled there, nothing is downloaded.
     */
    suspend fun download(
        c: Catalog, entry: Opds.Entry, link: Opds.Link, series: String? = null,
        after: (suspend () -> Unit)? = null, source: String? = null, waiting: Downloads.Job? = null, progress: (Float) -> Unit,
    ): UiText? = withContext(Dispatchers.IO) {
        // Never twice: still in the library from an earlier download, or being downloaded right
        // now (the catalog window and auto-download can ask for the same chapter at once). The
        // check and the start are one step under [startLock].
        val key = c.id + "|" + entry.baseId
        val mine = CompletableDeferred<UiText?>()
        val running = startLock.withLock {
            inFlight[key] ?: run {
                if (inLibrary(c, entry)) return@withContext ALREADY
                inFlight[key] = mine
                null
            }
        }
        if (running != null) {
            // The same file is on its way: its result, and no second copy.
            val r = running.await()
            return@withContext if (r == null) ALREADY else r
        }
        var result: UiText? = ui(R.string.download_failed)
        try {
            val name = Opds.downloadName(entry, link, series)
            // On the Downloads screen, the badge and the notification, from start to end.
            val job = app.downloads.start(key, name.fileName.substringBeforeLast('.'), c.name, Downloads.Picture.of(c, entry), waiting) { row ->
                app.scope.launch {
                    // (Its catalog may have another address since.)
                    val now = list.toList().firstOrNull { it.id == c.id } ?: c
                    val move = CatalogMove(c.url, now.url)
                    val again = download(now, move.entry(entry), move.link(link), series, after, source, row, progress)
                    app.downloads.retried(key, again.takeIf { it != ALREADY })
                }
            }
            if (job == null) {
                result = CANCELLED
                return@withContext result
            }
            val err = fetch(c, entry, link, name, after, source, job) { done, total ->
                app.downloads.progress(job, done, total)
                progress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
            }
            app.downloads.finish(job, err)
            result = if (job.cancelled) CANCELLED else err
            result
        } finally {
            inFlight.remove(key, mine)
            mine.complete(result)
        }
    }

    /** Downloads under way, by catalog | entry: see [download]. */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<UiText?>>()
    private val startLock = Mutex()

    private suspend fun fetch(
        c: Catalog, entry: Opds.Entry, link: Opds.Link, download: Opds.DownloadName,
        after: (suspend () -> Unit)?, source: String?, job: Downloads.Job, bytes: (Long, Long) -> Unit,
    ): UiText? = withContext(Dispatchers.IO) {
        val name = download.fileName
        val resolver = app.contentResolver
        var target: Uri? = null
        try {
            if (link.rel == Opds.PSE_STREAM) {
                val saved = streamToCbz(c, link, name, job, bytes)
                Log.i(TAG, "Catalogs: saved '$name' page by page from '${c.host}'; adding to the library")
                remember(c, entry, saved)
                source?.let { recordSource(c, saved.toString(), it) }
                app.importer.importFiles(listOf(saved), inPlace(c, entry, saved, source, after), app.serverInfo.stepFor(c, entry), download.comic)
                return@withContext null
            }
            var hops = 0
            var opened = open(c, link.href, "*/*")
            // Some servers (the Internet Archive's cache) answer with a redirect written as
            // JSON - {"status_code": 302, "_headers": {"location": …}} - instead of a real one.
            // Anything else is the file itself: that same answer is read below (one request).
            while ("json" in (opened.conn.contentType ?: "").lowercase()) {
                val wrapped = opened.use { (_, stream) ->
                    val j = runCatching { JSONObject(String(dev.thorreader.app.io.Limits.readCapped(stream, 64L shl 10, "a catalog answer"), Charsets.UTF_8)) }.getOrNull()
                    val loc = j?.takeIf { it.optInt("status_code") in 300..399 }?.optJSONObject("_headers")?.optString("location")
                    loc?.takeIf { it.startsWith("http") } ?: throw SaidException(NOT_A_BOOK)
                }
                if (++hops > 3) throw SaidException(NOT_A_BOOK)
                Log.d(TAG, "Catalogs: a JSON-wrapped redirect; following it")
                opened = open(c, wrapped, "*/*")
            }
            opened.use { (conn, stream) ->
                val total = conn.contentLengthLong
                if (total > MAX_BOOK) throw said(R.string.file_too_large_size, megabytes(total))
                // A page or an error message instead of the file (some catalogs list items they can't serve).
                val got = (conn.contentType ?: "").lowercase()
                if (listOf("json", "html", "xml").any { it in got } && Opds.extensionFor(link) !in setOf("html", "htm", "fb2")) {
                    throw SaidException(NOT_A_BOOK)
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/Thor Reader")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw said(R.string.cant_save_downloads)
                target = uri
                resolver.openOutputStream(uri)?.use { out ->
                    val buf = ByteArray(64 * 1024)
                    val head = java.io.ByteArrayOutputStream(Opds.HEAD)
                    var done = 0L
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_BOOK) throw said(R.string.file_too_large)
                        if (job.cancelled) throw SaidException(CANCELLED)
                        out.write(buf, 0, n)
                        if (head.size() < Opds.HEAD) head.write(buf, 0, minOf(n, Opds.HEAD - head.size()))
                        bytes(done, total)
                    }
                    // (Some servers send their error or sign-in page as if it were the file.)
                    if (done < 1024 || !Opds.canBe(name.substringAfterLast('.'), head.toByteArray())) throw SaidException(NOT_A_BOOK)
                } ?: throw said(R.string.cant_save_downloads)
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            Log.i(TAG, "Catalogs: downloaded '$name' from '${c.host}'; adding to the library")
            remember(c, entry, target!!)
            source?.let { recordSource(c, target.toString(), it) }
            app.importer.importFiles(listOf(target!!), inPlace(c, entry, target!!, source, after), app.serverInfo.stepFor(c, entry), download.comic)
            null
        } catch (e: IOException) {
            target?.let { runCatching { resolver.delete(it, null, null) } }
            Log.w(TAG, "Catalogs: download of '$name' failed: ${e.message}")
            e.said ?: ui(R.string.download_failed)
        } catch (e: kotlinx.coroutines.CancellationException) {
            target?.let { runCatching { resolver.delete(it, null, null) } }
            throw e
        } catch (e: Exception) {
            // A bug or an odd answer: an error on the row, never a crash of the app.
            target?.let { runCatching { resolver.delete(it, null, null) } }
            Log.e(TAG, "Catalogs: download of '$name' failed unexpectedly", e)
            ui(R.string.download_failed_code, e.javaClass.simpleName)
        }
    }

    /** A download arriving during a restore always wins over a saved row. */
    private fun remember(c: Catalog, entry: Opds.Entry, uri: Uri) = synchronized(prefs) {
        prefs.edit().putString("file_${c.id}_${entry.baseId}", uri.toString()).apply()
    }

    /** Once the file [uri] of [entry] is in the library: its [series], [after], then the place the chapter had if it was read online. */
    private fun inPlace(c: Catalog, entry: Opds.Entry, uri: Uri, series: String?, after: (suspend () -> Unit)?): suspend () -> Unit = {
        series?.let { app.online.joinSeries(c, it, uri.toString()) }
        after?.invoke()
        app.follows.downloaded(c, SeenChapter(entry, listOfNotNull(series, StreamLogic.seriesOf(entry, null))), uri.toString())
    }

    /**
     * A chapter only offered page by page (OPDS-PSE): every page fetched in turn and stored in a
     * CBZ in Download/Thor Reader. The server (Suwayomi) gets each page from its source as asked.
     */
    private fun streamToCbz(c: Catalog, link: Opds.Link, name: String, job: Downloads.Job, bytes: (Long, Long) -> Unit): Uri {
        val count = (link.pseCount ?: 0).coerceAtMost(MAX_PAGES)
        if (count <= 0) throw SaidException(NOT_A_BOOK)
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Thor Reader")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw said(R.string.cant_save_downloads)
        try {
            resolver.openOutputStream(uri)?.use { out ->
                java.util.zip.ZipOutputStream(out).use { zip ->
                    zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION) // pictures: already compressed
                    var total = 0L
                    for (i in 0 until count) {
                        val (page, type) = try {
                            page(c, Opds.pageUrl(link.href, i))
                        } catch (e: IOException) {
                            throw said(R.string.download_page_failed, i + 1, count, e.said ?: ui(R.string.cant_be_reached), cause = e)
                        }
                        if (job.cancelled) throw SaidException(CANCELLED)
                        total += page.size
                        if (total > MAX_BOOK) throw said(R.string.chapter_too_large)
                        val ext = when {
                            "png" in type -> "png"
                            "webp" in type -> "webp"
                            "gif" in type -> "gif"
                            "avif" in type -> "avif"
                            else -> "jpg"
                        }
                        zip.putNextEntry(java.util.zip.ZipEntry("%04d.%s".format(Locale.ROOT, i + 1, ext)))
                        zip.write(page)
                        zip.closeEntry()
                        // The size: an estimate from the pages so far.
                        job.estimated = i + 1 < count
                        bytes(total, total * count / (i + 1))
                    }
                }
            } ?: throw said(R.string.cant_save_downloads)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            // Failed or stopped halfway: no half-written chapter left in Downloads.
            runCatching { resolver.delete(uri, null, null) }
            Log.w(TAG, "Catalogs: saving '$name' page by page stopped: ${e.message}")
            throw e
        }
    }

    /** A request for one page that can be given up from another thread. */
    internal class PageCall {
        @Volatile private var conn: HttpURLConnection? = null
        @Volatile var cancelled = false
            private set

        fun on(c: HttpURLConnection) {
            conn = c
            if (cancelled) c.disconnect()
        }

        /** (Closes the connection: not on the main thread.) */
        fun cancel() {
            cancelled = true
            conn?.let { runCatching { it.disconnect() } }
        }
    }

    /** The picture of one page of a chapter that is read without being saved. Not on the main thread. */
    internal fun streamedPage(c: Catalog, url: String, call: PageCall): ByteArray = page(c, url, call).first

    /** One streamed page (tried twice: the server may still be fetching it from its source). */
    private fun page(c: Catalog, url: String, call: PageCall? = null): Pair<ByteArray, String> {
        var last: IOException? = null
        repeat(2) { attempt ->
            try {
                return open(c, url, "image/*", call).use { (conn, stream) ->
                    val type = (conn.contentType ?: "").lowercase()
                    if (!type.startsWith("image/")) throw said(R.string.not_a_page_picture)
                    try {
                        dev.thorreader.app.io.Limits.readCapped(stream, MAX_PAGE, "a page") to type
                    } catch (e: IOException) {
                        // (Shown on the page: no technical words.)
                        throw if (call == null || e is dev.thorreader.app.io.TooLargeException) e else said(R.string.http_connection_lost, c.host, cause = e)
                    }
                }
            } catch (e: IOException) {
                last = e
                if (call?.cancelled == true) throw e
                if (attempt == 0) Thread.sleep(1500)
            }
            if (call?.cancelled == true) throw SaidException(CANCELLED)
        }
        throw last ?: SaidException(NOT_A_BOOK)
    }

    /** The file [entry] was downloaded to from [c], if it was (whether still in the library or not). */
    fun downloadedUri(c: Catalog, entry: Opds.Entry): String? =
        listOf(entry.baseId, entry.id, entry.baseId + ":metadata").firstNotNullOfOrNull { prefs.getString("file_${c.id}_$it", null) }

    /** The same for a chapter known by its [baseId]. */
    fun downloadedUri(catalogId: String, baseId: String): String? =
        prefs.getString("file_${catalogId}_$baseId", null) ?: prefs.getString("file_${catalogId}_$baseId:metadata", null)

    /** What the file [uri] was downloaded as: the catalog's id and the chapter's ([Opds.Entry.baseId]). */
    fun rowsOf(uri: String): List<Pair<String, String>> = prefs.all.filter { (k, v) -> v == uri && k.startsWith("file_") }.keys.mapNotNull { k ->
        list.toList().firstOrNull { k.startsWith("file_${it.id}_") }?.let { it.id to k.removePrefix("file_${it.id}_").removeSuffix(":metadata") }
    }

    /** Every file downloaded from a saved catalog: its uri -> the catalogs and the ids it has there ([Opds.Entry.baseId]). Not on the main thread. */
    fun downloads(): Map<String, List<Pair<Catalog, String>>> {
        val saved = list.toList()
        val out = HashMap<String, MutableList<Pair<Catalog, String>>>()
        for ((k, v) in prefs.all) {
            if (v !is String || !k.startsWith("file_")) continue
            val c = saved.firstOrNull { k.startsWith("file_${it.id}_") } ?: continue
            out.getOrPut(v) { ArrayList(1) } += c to k.removePrefix("file_${c.id}_").removeSuffix(":metadata")
        }
        return out
    }

    /**
     * Remember that the file [uri] is a chapter of the online series [onlineTitle] of [c]: it
     * stays part of it whatever the library later calls its series.
     */
    fun recordSource(c: Catalog, uri: String, onlineTitle: String) {
        val v = c.id + "|" + dev.thorreader.app.engine.OnlineLogic.compact(Opds.cleanTitle(onlineTitle))
        if (prefs.getString("src_$uri", null) != v) prefs.edit().putString("src_$uri", v).apply()
    }

    /** Was the file [uri] downloaded from a catalog (so the app may remove it)? */
    fun isDownload(uri: String): Boolean = prefs.getString("src_$uri", null) != null ||
        prefs.all.any { (k, v) -> k.startsWith("file_") && v == uri }

    /**
     * Is the file [uri], that can't be opened, surely deleted? Only for one this app downloaded, with the storage there: never for one of a
     * folder or a memory card, nor one in Android's trash, or found again under its [name]. In doubt, false. Not on the main thread.
     */
    fun surelyDeleted(uri: String, name: String): Boolean {
        val u = Uri.parse(uri)
        if (!isDownload(uri) || u.authority != MediaStore.AUTHORITY || Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) return false
        val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!folder.isDirectory || java.io.File(folder, "Thor Reader/$name").exists()) return false
        val all = android.os.Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return runCatching {
            app.contentResolver.query(u, arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.IS_TRASHED), all, null)?.use { q ->
                !q.moveToFirst() || (q.getInt(1) == 0 && q.getString(0)?.let { java.io.File(it).exists() } == false)
            }
        }.getOrNull() ?: false
    }

    /** The online series a library file came from: "catalog id|series", or null. */
    fun sourceOf(uri: String): String? = prefs.getString("src_$uri", null)

    /** Is [entry] (downloaded from [c] before) still in the library? */
    suspend fun inLibrary(c: Catalog, entry: Opds.Entry): Boolean {
        // A Suwayomi chapter is the same in its list and on its details page (":metadata").
        val uri = downloadedUri(c, entry) ?: return false
        return withContext(Dispatchers.IO) { app.db.books().countWithUri(uri) > 0 }
    }

    private class Open(val conn: HttpURLConnection, val stream: InputStream) : AutoCloseable {
        operator fun component1() = conn
        operator fun component2() = stream
        override fun close() {
            runCatching { stream.close() }
            conn.disconnect()
        }
    }

    private fun get(c: Catalog, url: String, cap: Long, accept: String, call: PageCall? = null): Pair<ByteArray, String> =
        open(c, url, accept, call).use { o -> dev.thorreader.app.io.Limits.readCapped(o.stream, cap, "a catalog answer") to o.conn.url.toString() }

    private fun connection(
        c: Catalog, u: String, accept: String, call: PageCall?, signed: Boolean, method: String, digest: DigestAuth? = digests[digestKey(c)],
    ) = (URL(u).openConnection() as HttpURLConnection).apply {
        call?.on(this)
        instanceFollowRedirects = false
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", dev.thorreader.app.metadata.Http.USER_AGENT)
        setRequestProperty("Accept", accept)
        if (signed && c.user != null && c.password != null && url.host.equals(c.host, ignoreCase = true)) {
            val token = digest?.header(c.user, c.password, url.file.ifEmpty { "/" }, method = method)
                ?: ("Basic " + Base64.encodeToString("${c.user}:${c.password}".toByteArray(), Base64.NO_WRAP))
            setRequestProperty("Authorization", token)
        }
    }

    /**
     * Open [url] (redirects followed here, at most 5). The catalog's sign-in (HTTP Basic) is only
     * sent to the catalog's own host: over HTTPS, or over plain http only to a private IP address
     * (see [signInAllowed]); to a home-network name over http it is held back.
     */
    private fun open(c: Catalog, url: String, accept: String, call: PageCall? = null, fresh: Boolean = false): Open {
        var u = secure(url, c)
        var withheld = false
        var answered = false
        var bare = false
        repeat(8) {
            var basic = false
            val conn = try {
                val own = c.user != null && c.password != null && URL(u).host.equals(c.host, ignoreCase = true)
                val signed = own && signInAllowed(u)
                if (own && !signed) withheld = true
                basic = signed && !bare && digests[digestKey(c)] == null
                connection(c, u, accept, call, signed && !(bare && digests[digestKey(c)] == null), "GET").apply {
                    if (fresh) {
                        useCaches = false
                        setRequestProperty("Cache-Control", "no-cache")
                    }
                }
            } catch (e: IOException) {
                throw said(R.string.http_no_connection, c.host)
            }
            val code = try {
                conn.responseCode
            } catch (e: UnknownHostException) {
                conn.disconnect()
                throw said(R.string.http_no_network, c.host)
            } catch (e: SocketTimeoutException) {
                conn.disconnect()
                throw said(R.string.http_timeout, c.host)
            } catch (e: javax.net.ssl.SSLException) {
                conn.disconnect()
                throw said(R.string.http_not_secure, c.host)
            } catch (e: IOException) {
                conn.disconnect()
                throw said(R.string.http_no_connection, c.host)
            }
            when {
                code in 300..399 -> {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (fresh) throw IOException()
                    val to = Opds.resolve(u, loc ?: throw said(R.string.http_broken_redirect, c.host))
                    Log.d(TAG, "Catalogs: $code redirect to ${runCatching { URL(to).host }.getOrDefault("?")}")
                    u = try {
                        secure(to, c)
                    } catch (e: IOException) {
                        throw said(R.string.http_redirect_not_https, c.host)
                    }
                }
                code == 401 || code == 403 -> {
                    // A Digest server (Calibre): answer its challenge, once (again when its number has expired).
                    val challenge = if (code == 401 && !answered && !withheld && c.user != null && c.password != null &&
                        URL(u).host.equals(c.host, ignoreCase = true)
                    ) {
                        conn.challenge()
                    } else null
                    conn.disconnect()
                    if (challenge != null) {
                        digests[digestKey(c)] = challenge
                        answered = true
                        return@repeat
                    }
                    throw SignInRefused(
                        when {
                            withheld -> HTTP_SIGN_IN
                            c.user == null -> ui(R.string.catalog_needs_sign_in)
                            else -> ui(R.string.catalog_wrong_sign_in)
                        },
                    )
                }
                // Calibre over http only takes Digest, and refuses Basic with 400 and no challenge: ask again with no sign-in, once, to get it.
                code == 400 && basic -> {
                    conn.disconnect()
                    bare = true
                }
                code >= 400 -> {
                    conn.disconnect()
                    val text = when {
                        code == 404 || code == 410 -> R.string.http_gone
                        code >= 500 -> HAD_A_PROBLEM_LATER
                        else -> R.string.http_answered
                    }
                    val said = ui(text, c.host, code)
                    val named = ui(text, c.name, code)
                    // 502 to 504: a gateway, the server behind it doesn't answer.
                    throw if (code in 502..504) Unanswered(said, named) else Refused(said, gone = code == 404 || code == 410, named)
                }
                else -> return Open(conn, conn.inputStream)
            }
        }
        throw said(R.string.http_too_many_redirects, c.host)
    }

    /**
     * HTTPS only (an http:// address is tried over https), except a catalog on the user's own
     * network (a home Suwayomi, Kavita, Komga…), which may use plain http, but only to addresses
     * on that same network.
     */
    private fun secure(url: String, c: Catalog?): String {
        val local = url.startsWith("http://") && Opds.isLocalHost(runCatching { URL(url).host }.getOrNull())
        val catalogLocal = c == null || (c.url.startsWith("http://") && Opds.isLocalHost(c.host))
        return if (local && catalogLocal) url else dev.thorreader.app.metadata.Http.requireHttps(url)
    }

    /**
     * May the sign-in go with a request to [url]? Always over https. Over plain http only to an
     * IP address on the user's own network (a name like nas.lan / *.local is resolved by
     * whatever network the device is on, a café's too), or a Tailscale address while
     * Tailscale is on (its traffic is encrypted).
     */
    private fun signInAllowed(url: String): Boolean {
        val u = runCatching { URL(url) }.getOrNull() ?: return false
        if (u.protocol.equals("https", ignoreCase = true)) return true
        if (!u.protocol.equals("http", ignoreCase = true)) return false
        return Opds.signInOverHttpAllowed(u.host, tailscaleUp = Opds.isTailscaleIp(u.host) && tailscaleUp())
    }

    /** Is Tailscale on: a VPN interface (tun…) with a 100.64/10 address of its own? */
    private fun tailscaleUp(): Boolean = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { ni ->
            ni.isUp && (ni.name.startsWith("tun") || "tailscale" in ni.name.lowercase()) &&
                ni.inetAddresses.toList().any { a -> a is java.net.Inet4Address && Opds.isTailscaleIp(a.hostAddress) }
        }
    }.getOrDefault(false)

    private fun normalize(url: String): String? {
        val t = url.trim()
        if (t.isEmpty() || t == "https://" || t == "http://") return null
        // No scheme: http for an address on the home network (Suwayomi's default), else https.
        val full = when {
            "://" in t -> t
            Opds.isLocalHost(runCatching { URL("http://$t").host }.getOrNull()) -> "http://$t"
            else -> "https://$t"
        }
        return runCatching { secure(full, null).also { URL(it) } }.getOrNull()
    }

    companion object {
        internal fun catalogPrint(url: String, user: String?) =
            dev.thorreader.app.engine.OnlineAddress.safeId(url.trimEnd('/') + "\n" + user.orEmpty())

        /** Before the id of a catalog that was removed: how to tell it again ([printOf]). */
        private const val GONE = "gone_"

        /** Free catalogs offered with one tap (OPDS 1 and OPDS 2). */
        val FREE = listOf(
            "Project Gutenberg" to "https://www.gutenberg.org/ebooks.opds/",
            "Internet Archive" to "https://archive.org/services/opds",
        )

        private const val CALIBRE_PATH = "/opds"
        val HTTPS_ONLY = ui(R.string.https_only)
        val HTTP_SIGN_IN = ui(R.string.http_sign_in)
        val ALREADY = ui(R.string.already_in_library)
        val CANCELLED = ui(R.string.was_cancelled)

        /** Ends with an advice, which is not said beside a button that tries again: [besideRetry]. */
        private val HAD_A_PROBLEM_LATER = R.string.http_problem_later

        /** [error] as it is said next to "Try again" or "Retry". */
        internal fun besideRetry(error: UiText): UiText = when {
            error !is UiText.Res -> error
            error.id == HAD_A_PROBLEM_LATER -> error.copy(id = R.string.http_problem)
            // (The reason inside "Page 3 of 24: …".)
            else -> error.copy(args = error.args.map { if (it is UiText) besideRetry(it) else it })
        }

        private val NOT_A_BOOK = ui(R.string.not_a_book)
        private const val MAX_FEED = 8L shl 20
        private const val MAX_THUMB = 3L shl 20
        private const val MAX_COVER = 10L shl 20
        internal const val MAX_BOOK = 500L shl 20
        private const val MAX_PAGE = 30L shl 20
        internal const val MAX_PAGES = 2000
        const val SUWAYOMI_PATH = "/api/opds/v1.2"
    }
}

/** Small secrets (catalog passwords) encrypted with a key that never leaves the Android Keystore. */
private object Secrets {
    private const val ALIAS = "thorreader_catalogs"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(enc: String): String? = runCatching {
        val all = Base64.decode(enc, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, all, 0, 12)) }
        String(c.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
    }.getOrNull()
}
