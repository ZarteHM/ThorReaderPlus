package dev.thorreader.app.opds

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.room.withTransaction
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.CalibreEdit
import dev.thorreader.app.engine.CalibreServer
import dev.thorreader.app.engine.CalibreServer.Place
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.SendRules
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.metadata.ServerRules.with
import dev.thorreader.app.ui
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface SendAsk {
    suspend fun feed(url: String): Opds.Feed
    suspend fun fresh(url: String): String
    suspend fun post(url: String, json: String)
}

internal class Destination(val catalog: Catalog, val uuid: String, val known: Place?, val ask: SendAsk) {
    private suspend fun read(p: Place): CalibreEdit? {
        val url = CalibreServer.booksUrl(p, listOf(uuid))
        val text = ask.fresh(url)
        return runCatching { CalibreEdit.read(p, uuid, text) }.getOrElse { throw Unsupported() }
    }

    /** Prefer the library in the saved download link. Without it, refuse a uuid found in two libraries. */
    suspend fun find(): CalibreEdit? {
        val places = known?.let(::listOf) ?: CalibreServer.placesIn(ask.feed(catalog.url))
        if (places.isEmpty() || places.size > 6) throw Unsupported()
        var found: CalibreEdit? = null
        for (p in places) {
            if (!sameOrigin(catalog.url, p.base) || p.library in listOf(".", "..") || p.library.any { it in "/\\" }) throw Unsupported()
            val r = read(p) ?: continue
            if (found != null) throw Unsupported()
            found = r
        }
        return found
    }

    suspend fun again(r: CalibreEdit) = read(r.place)

    class Unsupported : IOException()
}

/** One book at a time. All commands and state changes run on the main thread. */
class ServerSend internal constructor(
    private val scope: CoroutineScope,
    private val offline: () -> Boolean,
    private val destination: (Book) -> Destination?,
    private val current: suspend (Long) -> Book?,
    private val save: suspend (Book, CalibreEdit, Set<String>) -> Unit,
) {
    internal constructor(app: ThorApp) : this(
        app.scope, { app.online.offline }, { book -> target(app, book) }, { app.db.books().get(it) },
        { sent, after, verified ->
            app.db.withTransaction {
                val dao = app.db.books()
                val now = dao.get(sent.id) ?: return@withTransaction
                val saved = SendRules.saved(now, sent, after, verified)
                if (saved != now) {
                    // A change of case keeps the same shelf, reading place and direction key.
                    check(seriesKey(saved.series) == seriesKey(now.series))
                    dao.saveMeta(saved)
                }
            }
        },
    )

    enum class Step { READING, PREVIEW, CHECKING, SENDING, DONE }
    enum class End { ALL, PART, NONE, UNVERIFIED, OFFLINE, UNREACHED, SIGN_IN, NO_WRITE, UNSUPPORTED, MISSING, SAME, ERROR }

    /** [field] uses the names of Book.editedFields. An empty string means no value. */
    data class Row(
        val field: String, val server: String, val thor: String, val checked: Boolean,
        val enabled: Boolean, val conflict: Boolean, val warning: UiText?,
        val serverTags: List<String> = emptyList(),
    )

    /** [conflicts] includes fields that have ceased to differ. [sent] only holds fields verified by reading them back. */
    data class Progress(
        val bookId: Long, val step: Step, val rows: List<Row> = emptyList(),
        val conflicts: Set<String> = emptySet(), val localChanged: Boolean = false,
        val end: End? = null, val sent: Set<String> = emptySet(), val why: UiText? = null,
        val title: String = "",
    ) {
        val canConfirm get() = step == Step.PREVIEW && rows.any { it.checked }
        val canClose get() = step != Step.SENDING
    }

    var now by mutableStateOf<Progress?>(null)
        private set

    private class Preview(val to: Destination, val book: Book, val remote: CalibreEdit)
    private var preview: Preview? = null
    private var job: Job? = null

    /** No network. A uuid alone does not establish that the catalog supports writing. */
    fun hasDestination(book: Book) = destination(book) != null
    fun count(book: Book): Int = SendRules.possible(book).size.takeIf { it > 0 && hasDestination(book) } ?: 0
    fun canSend(book: Book) = count(book) > 0

    /** Before the preview, only name Calibre if its download link is still in the saved catalog. */
    fun isCalibre(book: Book) = destination(book)?.known != null

    fun prepare(book: Book) {
        if (now != null) return
        now = Progress(book.id, Step.READING, title = book.title)
        run {
            val to = destination(book) ?: return@run done(End.UNSUPPORTED)
            val r = withContext(Dispatchers.Default) { to.find() } ?: return@run done(End.MISSING)
            val b = current(book.id)?.takeIf { it.uri == book.uri } ?: return@run done(End.MISSING, ui(R.string.send_missing_here))
            currentCoroutineContext().ensureActive()
            show(Preview(to, b, r))
        }
    }

    private fun show(p: Preview, conflicts: Set<String> = emptySet(), changed: Boolean = false) {
        val b = p.book
        val remote = SendRules.local(b, p.remote)
        val rows = SendRules.differences(b, p.remote).map { f ->
            val value = SendRules.display(b, f)
            val checked = if (changed) false else now?.rows?.find { it.field == f }?.checked ?: (value.isNotEmpty())
            val warning = if (f == "description" && p.remote.formatted) ui(R.string.send_formatting) else null
            // A tag can itself contain a separator. Keep the original list for the warning.
            val tags = if (f == "genres") p.remote.tags else emptyList()
            Row(f, SendRules.display(remote, f), value, checked && f !in conflicts, true, f in conflicts, warning, tags)
        }
        preview = p
        now = Progress(b.id, Step.PREVIEW, enabled(p, rows), conflicts, changed, title = b.title)
        if (rows.isEmpty()) done(End.SAME)
    }

    private fun enabled(p: Preview, rows: List<Row>): List<Row> {
        val allow = seriesKey(p.book.series) == seriesKey(p.remote.series) || rows.any { it.field == "series" && it.checked }
        return rows.map { if (it.field == "number") it.copy(enabled = allow, checked = allow && it.checked) else it }
    }

    fun toggle(field: String) {
        val state = now?.takeIf { it.step == Step.PREVIEW } ?: return
        val rows = state.rows.map { if (it.enabled && it.field == field) it.copy(checked = !it.checked) else it }
        now = state.copy(rows = enabled(preview!!, rows))
    }

    fun confirm() {
        val state = now?.takeIf { it.canConfirm } ?: return
        val p = preview ?: return
        val selected = state.rows.filter { it.checked }.mapTo(linkedSetOf()) { it.field }
        now = state.copy(step = Step.CHECKING)
        run {
            val r = withContext(Dispatchers.Default) { p.to.again(p.remote) }
            val b = current(p.book.id)
            currentCoroutineContext().ensureActive()
            if (b == null || b.uri != p.book.uri || r == null) {
                val rows = state.rows.map { it.copy(server = "", checked = false, enabled = false, conflict = it.field in selected) }
                now = state.copy(step = Step.CHECKING, rows = rows, conflicts = selected)
                return@run if (b == null || b.uri != p.book.uri) done(End.MISSING, ui(R.string.send_missing_here)) else done(End.MISSING)
            }
            val to = destination(b)
            if (to == null || to.catalog != p.to.catalog || to.uuid != p.to.uuid || to.known != null && to.known != r.place) return@run done(End.UNSUPPORTED)
            val changed = !ServerRules.same(b, p.book) || b.editedFields != p.book.editedFields || b.serverFields != p.book.serverFields ||
                b.with("type", p.book) != b || b.coverPath != p.book.coverPath || b.isbn != p.book.isbn || b.storyArc != p.book.storyArc
            val conflicts = selected.filterTo(linkedSetOf()) { r.id != p.remote.id || r.raw(it) != p.remote.raw(it) }
            if (changed || conflicts.isNotEmpty()) return@run show(Preview(to, b, r), conflicts, changed)
            if (offline()) return@run done(End.OFFLINE)
            val body = SendRules.body(b, r, selected)
            currentCoroutineContext().ensureActive()
            now = state.copy(step = Step.SENDING)
            withContext(NonCancellable) { send(to, b, r, selected, body) }
        }
    }

    private suspend fun send(to: Destination, b: Book, r: CalibreEdit, selected: Set<String>, body: String) {
        val failure = runCatching { to.ask.post(r.url, body) }.exceptionOrNull()
        val after = runCatching { withContext(Dispatchers.Default) { to.again(r) } }.getOrNull()
        if (failure is WriteRefused) return done(End.NO_WRITE)
        if (failure is SignInRefused) return done(End.SIGN_IN, failure.said)
        if (after == null || after.id != r.id) return done(End.UNVERIFIED)
        val remote = SendRules.local(b, after)
        val verified = selected.filterTo(linkedSetOf()) { f ->
            SendRules.same(b, remote, f) || f == "series" && r.series != after.series && seriesKey(b.series) == seriesKey(after.series)
        }
        if (verified.isNotEmpty()) try {
            save(b, after, verified)
        } catch (_: Exception) {
            return done(End.ERROR, sent = verified)
        }
        done(when (verified.size) {
            0 -> End.NONE
            selected.size -> End.ALL
            else -> End.PART
        }, sent = verified)
    }

    fun close() {
        if (now?.canClose != true) return
        job?.cancel()
        preview = null
        now = null
    }

    private fun run(work: suspend () -> Unit) {
        job = scope.launch {
            try {
                if (offline()) done(End.OFFLINE) else work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                when {
                    e is SignInRefused -> done(End.SIGN_IN, e.said)
                    e is Destination.Unsupported || e is Refused && e.gone -> done(End.UNSUPPORTED)
                    e is IOException -> done(End.UNREACHED, ui(R.string.cant_be_reached))
                    else -> done(End.ERROR)
                }
            }
        }
    }

    private fun done(end: End, why: UiText? = when (end) {
        End.UNSUPPORTED -> ui(R.string.send_unsupported)
        End.NO_WRITE -> ui(R.string.send_no_write)
        End.UNVERIFIED -> ui(R.string.send_unverified)
        End.OFFLINE -> ui(R.string.offline)
        End.MISSING -> ui(R.string.server_one_missing)
        End.SAME -> ui(R.string.server_one_same)
        else -> null
    }, sent: Set<String> = emptySet()) {
        preview = null
        now = now?.copy(step = Step.DONE, end = end, why = why, sent = sent)
    }

    private companion object {
        fun target(app: ThorApp, book: Book): Destination? {
            val rows = app.catalogs.rowsOf(book.uri).distinct()
            val (id, baseId) = ServerLookup.sure(rows).singleOrNull()?.takeIf { rows.size == 1 } ?: return null
            val c = app.catalogs.list.singleOrNull { it.id == id } ?: return null
            val uuid = CalibreServer.uuidOf(baseId) ?: return null
            val cached = app.online.entries[id].orEmpty()
            if (cached.any { it.details?.server == Opds.Server.CALIBRE_WEB }) return null
            val entries = cached.filter { it.baseId == baseId }
            if (entries.any { it.links.any(CalibreServer::isWeb) }) return null
            val known = entries.mapNotNull(CalibreServer::placeOf).distinct()
            if (known.size > 1) return null
            return Destination(c, uuid, known.singleOrNull(), app.catalogs.asking(c))
        }
    }
}
