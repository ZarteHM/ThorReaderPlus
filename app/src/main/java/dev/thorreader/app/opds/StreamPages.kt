package dev.thorreader.app.opds

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import dev.thorreader.app.R
import dev.thorreader.app.SaidException
import dev.thorreader.app.TAG
import dev.thorreader.app.Told
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.engine.PageQueue
import dev.thorreader.app.io.ImageArchive
import dev.thorreader.app.io.SafeImages
import dev.thorreader.app.said
import dev.thorreader.app.ui
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The pages of a chapter read from its catalog, got one at a time as they are needed ([PageQueue]) and kept in the cache
 * until the chapter is closed. Main thread, but for [archive]. Nothing here ever waits on the engine's thread.
 */
internal class StreamPages(
    private val catalogs: Catalogs, private val catalog: Catalog, private val link: Opds.Link, context: Context, private val scope: CoroutineScope,
) {
    val count = (link.pseCount ?: 0).coerceAtMost(Catalogs.MAX_PAGES)
    private val queue = PageQueue(count, mutableStateMapOf(), mutableStateMapOf())
    private val dir = File(root(context), UUID.randomUUID().toString())

    /** Told when a page has come. */
    var came: () -> Unit = {}

    /** Told once, when a first page is on screen: the chapter is really being read. */
    var opened: (() -> Unit)? = null

    /** False: no page of it has been on screen yet, so there is no place to keep. */
    val read: Boolean get() = opened == null

    /** Told how the server answers: null when a page came, else why it didn't. */
    var answered: (IOException?) -> Unit = {}
    @Volatile private var lost: IOException? = null

    private fun check() {
        val tell = opened ?: return
        if (queue.shown.none(queue::has)) return
        opened = null
        tell()
    }

    private class Run(val page: Int, val call: Catalogs.PageCall)

    private var running: Run? = null
    private var starting: Job? = null
    private val jobs = HashSet<Job>()
    private var lookedAt = 0L
    private var closed = false

    /** Bytes kept so far (one request at a time, or nearly: the limit needn't be exact). */
    @Volatile private var size = 0L

    fun has(page: Int): Boolean = queue.has(page)
    fun error(page: Int): UiText? = queue.error(page)
    val canRetry: Boolean get() = queue.canRetry

    /** [pages] are on screen: they come first. */
    fun show(pages: List<Int>) {
        if (closed || !queue.show(pages)) return
        check()
        val now = SystemClock.uptimeMillis()
        // (Pages running past under a held button aren't asked for one by one.)
        val fast = now - lookedAt < FAST_MS
        lookedAt = now
        go(if (fast) FAST_MS else 0)
    }

    fun retry() {
        if (!closed && queue.retry()) go()
    }

    /** [page] came, but it can't be drawn. */
    fun broken(page: Int) {
        if (!closed && queue.has(page)) queue.failed(page, NOT_A_PICTURE)
    }

    private fun go(wait: Long = 0) {
        starting?.cancel()
        if (closed) return
        running?.let { r ->
            if (queue.keeps(r.page)) return
            running = null
            scope.launch(Dispatchers.IO) { r.call.cancel() }
        }
        if (wait > 0) starting = scope.launch { delay(wait); next() } else next()
    }

    private fun next() {
        val page = queue.next() ?: return
        val run = Run(page, Catalogs.PageCall())
        running = run
        val job = scope.launch {
            val why = withContext(Dispatchers.IO) { fetch(page, run.call) }
            if (closed) return@launch
            val current = running === run
            if (current) running = null
            // (One no longer waited for that came all the same is kept.)
            if (why == null) queue.came(page) else if (current) queue.failed(page, why)
            if (why == null) answered(null) else if (current) lost?.let(answered)
            if (why == null) {
                came()
                check()
            }
            if (current && running == null) go()
        }
        jobs += job
        job.invokeOnCompletion { scope.launch { jobs -= job } }
    }

    /** Null once [page] is in the cache, else why it isn't. */
    private fun fetch(page: Int, call: Catalogs.PageCall): UiText? = try {
        lost = null
        val bytes = try {
            catalogs.streamedPage(catalog, Opds.pageUrl(link.href, page), call)
        } catch (e: IOException) {
            throw e.also { if (!call.cancelled) lost = it }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        // (Size-checked: no image bombs from a catalog.)
        SafeImages.sampleFor(o.outWidth, o.outHeight, Int.MAX_VALUE) ?: throw SaidException(NOT_A_PICTURE)
        size += bytes.size
        if (size > Catalogs.MAX_BOOK) throw said(R.string.chapter_too_large)
        try {
            dir.mkdirs()
            val part = File.createTempFile("page", null, dir)
            part.writeBytes(bytes)
            if (!part.renameTo(file(page))) throw IOException("rename failed")
        } catch (e: IOException) {
            Log.w(TAG, "Online reading: page ${page + 1} couldn't be kept", e)
            throw said(R.string.page_no_room)
        }
        null
    } catch (e: IOException) {
        if (!call.cancelled) Log.w(TAG, "Online reading: page ${page + 1} from '${catalog.host}': ${e.message}")
        e.said ?: ui(R.string.cant_be_reached)
    } catch (e: Exception) {
        Log.e(TAG, "Online reading: page ${page + 1} failed unexpectedly", e)
        ui(R.string.failed_code, e.javaClass.simpleName)
    } catch (e: OutOfMemoryError) {
        ui(R.string.page_too_big)
    }

    private fun file(page: Int) = File(dir, "$page")

    /** For the engine. Only pages that are here ([has]) are read. */
    val archive = object : ImageArchive {
        override val pages: List<String> = List(count) { "$it" }
        override fun read(page: String): ByteArray = File(dir, page).readBytes()
        override fun open(page: String): java.io.InputStream = File(dir, page).inputStream()
        override fun comicInfo(): ByteArray? = null
        override fun close() = Unit
    }

    /** Stops asking, and forgets every page. */
    fun close() {
        if (closed) return
        closed = true
        starting?.cancel()
        val call = running?.call
        running = null
        val left = jobs.toList()
        scope.launch(Dispatchers.IO + NonCancellable) {
            call?.cancel()
            // (A page just arriving is written first.)
            left.joinAll()
            dir.deleteRecursively()
        }
    }

    companion object {
        private const val FAST_MS = 250L
        private val NOT_A_PICTURE = ui(R.string.not_a_page_picture)

        private fun root(context: Context) = File(context.cacheDir, "stream")

        /** As the app starts: what a chapter left when Android ended the app. */
        fun clear(context: Context) {
            root(context).deleteRecursively()
        }
    }
}
