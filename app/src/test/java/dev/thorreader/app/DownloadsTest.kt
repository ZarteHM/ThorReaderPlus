package dev.thorreader.app

import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.CoverCache
import dev.thorreader.app.opds.LateCover
import dev.thorreader.app.opds.coverLater
import dev.thorreader.app.opds.Downloads
import dev.thorreader.app.opds.Downloads.State
import dev.thorreader.app.opds.OnlineIndex
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadsTest {
    @Test
    fun sizes() {
        assertEquals("512 B", Downloads.size(512))
        assertEquals("340 KB", Downloads.size(340L * 1024))
        assertEquals("1.5 MB", Downloads.size(3L * 512 * 1024).replace(',', '.'))
        assertEquals("2.0 GB", Downloads.size(2L shl 30).replace(',', '.'))
    }

    @Test
    fun statusLines() {
        val j = Downloads.Job("k", "Some Manga - Volume 6", "Suwayomi")
        assertEquals("Waiting…", Downloads.statusLine(j))
        j.state = State.RUNNING
        j.bytes = 12L shl 20
        j.total = 48L shl 20
        j.speed = 3L shl 20
        assertEquals("25 % · 12.0 MB / 48.0 MB · 3.0 MB/s", Downloads.statusLine(j).replace(',', '.'))
        j.total = -1
        j.speed = 0
        assertEquals("12.0 MB", Downloads.statusLine(j).replace(',', '.'))
        j.state = State.DONE
        assertEquals("Done · 12.0 MB", Downloads.statusLine(j).replace(',', '.'))
        j.state = State.FAILED
        j.error = "Page 3 of 200: timed out"
        assertEquals("Failed: Page 3 of 200: timed out", Downloads.statusLine(j))
    }

    /** "Try again later" isn't said beside a button that tries again. */
    @Test
    fun theAdviceGoesWhereTheButtonIs() {
        val error = "10.0.2.2 had a problem (HTTP 500). Try again later."
        assertEquals("10.0.2.2 had a problem (HTTP 500).", Catalogs.besideRetry(error))
        assertEquals("timed out", Catalogs.besideRetry("timed out"))
        val j = Downloads.Job("k", "Some Manga - Volume 6", "Suwayomi")
        j.state = State.FAILED
        j.error = error
        assertEquals("Failed: $error", Downloads.rowLine(j)) // can't be tried again here
        j.retry = {}
        assertEquals("Failed: 10.0.2.2 had a problem (HTTP 500).", Downloads.rowLine(j))
    }

    /** A catalog's list: asked for when it has just been added, then not again for an hour. */
    @Test
    fun aListIsAskedForOnce() {
        val now = 1_800_000_000_000L
        assertTrue("just added", OnlineIndex.stale(null, now))
        assertFalse("the Online shelf, opened after", OnlineIndex.stale(now - 5 * 60_000, now))
        assertTrue(OnlineIndex.stale(now - 60 * 60_000, now))
    }

    /** The Downloads screen's line: nothing that isn't known. */
    @Test
    fun rowLines() {
        val j = Downloads.Job("k", "Some Manga - Volume 6", "Suwayomi")
        fun line() = Downloads.rowLine(j).replace(',', '.')
        assertEquals("Waiting…", line())
        j.state = State.RUNNING
        assertEquals("Starting…", line())
        j.bytes = 12L shl 20
        assertEquals("12.0 MB", line())
        j.speed = 3L shl 19
        assertEquals("12.0 MB · 1.5 MB/s", line())
        j.total = 30L shl 20
        assertEquals("12.0 MB of 30.0 MB · 1.5 MB/s", line())
        j.estimated = true // page by page
        assertEquals("12.0 MB of about 30.0 MB · 1.5 MB/s", line())
        j.state = State.FAILED
        j.error = "timed out"
        assertEquals("Failed: timed out", line())
    }

    // ---- cancelling ----

    private val list = Downloads.JobList()
    private fun job(key: String) = Downloads.Job(key, key, "Suwayomi")
    private fun queue(key: String) = list.queue(key) { job(key) }
    private fun start(key: String, own: Downloads.Job? = null) = list.start(key, own) { job(key) }

    /** Its details were being asked for ("Waiting…"): it doesn't start when they come, and no new row does. */
    @Test
    fun aFileCancelledWhileItGetsReadyStaysCancelled() {
        val a = queue("a")
        val b = queue("b")
        assertTrue(list.cancel(a))
        assertNull(start("a", a))
        assertEquals(State.CANCELLED, a.state)
        assertEquals(listOf("b", "a"), list.jobs.map { it.key })
        // The others go on, in their own rows.
        assertSame(b, start("b", b))
        assertEquals(State.RUNNING, b.state)
        // Its row cleared away before the details came: it doesn't come back either.
        list.jobs.remove(a)
        assertNull(start("a", a))
        assertEquals(listOf("b"), list.jobs.map { it.key })
    }

    @Test
    fun cancelAllStopsTheFilesThatWait() {
        val all = listOf("a", "b", "c").map { queue(it) }
        val running = start("a", all[0])!!
        list.jobs.filter { it.active }.forEach { list.cancel(it) }
        // The running one ends when its download sees it.
        assertEquals(State.RUNNING, running.state)
        assertTrue(running.cancelled)
        assertNull(start("b", all[1]))
        assertNull(start("c", all[2]))
        assertEquals(3, list.jobs.size)
        assertEquals(listOf(State.CANCELLED, State.CANCELLED), all.drop(1).map { it.state })
    }

    /** Retry, then Cancel before it has started again: the same. */
    @Test
    fun aRetryCancelledBeforeItStarts() {
        val a = start("a")!!
        a.state = State.QUEUED // as [Downloads.retry] does
        list.cancel(a)
        assertNull(start("a", a))
        assertEquals(1, list.jobs.size)
    }

    /** Asked for again later by the user, it is a new download, in one row. */
    @Test
    fun aCancelledFileCanBeAskedForAgain() {
        val a = queue("a")
        list.cancel(a)
        val again = queue("a")
        assertNotSame(a, again)
        assertFalse(again.cancelled)
        assertNotNull(start("a", again))
        assertEquals(1, list.jobs.size)
    }

    @Test
    fun cancelledIsNotAFailure() {
        assertNull(OnlineIndex.failure(null))
        assertNull(OnlineIndex.failure(Catalogs.CANCELLED))
        assertNull(OnlineIndex.failure(Catalogs.ALREADY))
        assertEquals("timed out", OnlineIndex.failure("timed out"))
    }

    // ---- covers ----

    @Test
    fun aSmallCoverIsNeverShownLarge() {
        val c = CoverCache<String>(100) { it.length }
        c.put("u", 32, "small")
        assertEquals("small", c.get("u", 32))
        assertEquals("small", c.get("u", 28))
        assertNull(c.get("u", 200))
        c.put("u", 200, "large")
        assertEquals("large", c.get("u", 32))
        // A small one that was on its way doesn't take its place.
        c.put("u", 32, "small")
        assertEquals("large", c.get("u", 200))
    }

    @Test
    fun aCoverLoadedByAnotherPlaceIsToldToTheOneThatWaits() = runBlocking {
        val c = CoverCache<String>(100) { it.length }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { c.await(listOf("cover", "page")) }
        c.put("another", 200, "another")
        yield()
        assertFalse(waiting.isCompleted)
        c.put("page", 32, "small") // of any size: the one that waits decides
        assertEquals("page" to "small", waiting.await())
        // It came between the failure and the wait: at once.
        c.put("cover", 200, "large")
        assertEquals("cover" to "large", c.await(listOf("cover", "page")))
    }

    @Test
    fun aMissingCoverIsAskedForOncePerReturn() = runBlocking {
        val returns = MutableStateFlow(4)
        var asked = 0
        var shown: String? = null
        val place = async(start = CoroutineStart.UNDISPATCHED) {
            coverLater(late = { awaitCancellation() }, returns = returns, seen = 4, again = { if (++asked == 2) "cover" else null }) { shown = it }
        }
        suspend fun settle() = repeat(20) { yield() }
        settle()
        assertEquals("nothing while the user stays", 0, asked)
        returns.value = 5 // still refused
        settle()
        assertEquals(1, asked)
        assertNull(shown)
        returns.value = 6
        place.await()
        assertEquals("cover", shown)
        assertEquals(2, asked)
    }

    @Test
    fun aSmallCoverShowsUntilASharpOneComes() = runBlocking {
        val returns = MutableStateFlow(0)
        val shown = ArrayList<String>()
        val place = async(start = CoroutineStart.UNDISPATCHED) {
            coverLater(late = { LateCover("small", false) }, returns = returns, seen = 0, again = { "large" }) { shown += it }
        }
        repeat(20) { yield() }
        assertEquals(listOf("small"), shown)
        assertFalse(place.isCompleted)
        returns.value = 1
        place.await()
        assertEquals(listOf("small", "large"), shown)
        // One large enough: nothing is asked any more.
        coverLater(late = { LateCover("sharp", true) }, returns = returns, seen = 1, again = { error("asked") }) { shown += it }
        assertEquals("sharp", shown.last())
    }

    @Test
    fun coversTakeNoMoreThanTheirMemory() {
        val c = CoverCache<String>(10) { it.length }
        c.put("a", 1, "aaaa")
        c.put("b", 1, "bbbb")
        c.get("a", 1)
        c.put("c", 1, "cccc")
        assertNull("the one not used for longest", c.get("b", 1))
        assertEquals("aaaa", c.get("a", 1))
        // The same address again takes the place of the first, it doesn't add up.
        repeat(5) { c.put("a", 2 + it, "AAAA") }
        assertEquals("cccc", c.get("c", 1))
        c.put("d", 1, "larger than all of it")
        assertNull(c.get("d", 1))
        c.clear()
        c.put("e", 1, "eeeeeeeeee")
        assertNotNull(c.get("e", 1))
    }

    @Test
    fun summaries() {
        assertEquals("Nothing downloading.", Downloads.summary(0, 0, 0))
        assertEquals("2 running · 3 waiting", Downloads.summary(2, 3, 0))
        assertEquals("1 running · 1.0 MB/s", Downloads.summary(1, 0, 1L shl 20).replace(',', '.'))
    }
}
