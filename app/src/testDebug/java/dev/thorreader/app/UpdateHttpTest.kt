package dev.thorreader.app

import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateEndpoint
import dev.thorreader.app.update.UpdateException
import dev.thorreader.app.update.UpdateFail
import dev.thorreader.app.update.UpdateHttp
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** The two requests of an update, against a real server on this computer (the debug builds' test address). */
class UpdateHttpTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var web: ServerSocket
    private lateinit var base: String
    private val apk = ByteArray(300_000) { (it * 7).toByte() }
    private val pages = ConcurrentHashMap<String, (Asked) -> Unit>()

    /** One request, and what to answer. Every connection has only one. */
    private class Asked(val headers: Map<String, String>, private val out: OutputStream) {
        fun send(code: Int, body: ByteArray, vararg more: String, length: Boolean = true) {
            val head = listOf("HTTP/1.1 $code X", "Connection: close") + more + listOfNotNull("Content-Length: ${body.size}".takeIf { length })
            out.write(head.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())
            out.write(body)
            out.flush()
        }

        fun redirect(to: String) = send(302, ByteArray(0), "Location: $to")
    }

    @Before fun start() {
        web = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        base = "http://127.0.0.1:${web.localPort}"
        thread(isDaemon = true) {
            // accept() throws once the server is closed; a client that hangs up early is part of the tests.
            while (!web.isClosed) runCatching { web.accept() }.getOrNull()?.use { s -> runCatching { answer(s) } }
        }
    }

    private fun answer(s: Socket) {
        val lines = s.getInputStream().bufferedReader()
        val path = lines.readLine().split(' ')[1]
        val headers = generateSequence { lines.readLine()?.ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(": ") }
        val asked = Asked(headers, s.getOutputStream())
        pages[path]?.invoke(asked) ?: asked.send(404, ByteArray(0))
        s.shutdownOutput()
        while (s.getInputStream().read() >= 0) Unit // until the client is done
    }

    @After fun stop() = web.close()

    private fun on(path: String, answer: (Asked) -> Unit) {
        pages[path] = answer
    }

    private fun http() = UpdateHttp(UpdateEndpoint.local("$base/releases")!!)
    private fun release(path: String = "/a.apk", size: Long = apk.size.toLong()) = Release("0.3.1-plus.4", base + path, size, "", "", "")
    private fun fails(block: () -> Unit) = assertThrows(UpdateException::class.java) { block() }.reason

    @Test
    fun theRequestSaysNothingAboutTheDevice() {
        var sent = emptyMap<String, String>()
        on("/releases") { sent = it.headers; it.send(200, "[]".toByteArray()) }
        assertEquals("[]", http().releases())
        assertEquals("ThorReaderPlus", sent["user-agent"])
        assertEquals(setOf("user-agent", "accept", "accept-encoding", "host", "connection"), sent.keys - setOf("cache-control", "pragma"))
    }

    @Test
    fun followsARedirectOnTheSameServerOnly() {
        on("/a.apk") { it.redirect("/b.apk") }
        on("/b.apk") { it.send(200, apk) }
        on("/away.apk") { it.redirect("http://192.168.1.1/b.apk") }
        on("/loop.apk") { it.redirect("/loop.apk") }
        val f = tmp.newFile()
        var last = 0L
        http().download(release(), f) { last = it }
        assertArrayEquals(apk, f.readBytes())
        assertEquals(apk.size.toLong(), last)
        assertEquals(UpdateFail.DOWNLOAD, fails { http().download(release("/away.apk"), f) {} })
        assertEquals(UpdateFail.DOWNLOAD, fails { http().download(release("/loop.apk"), f) {} })
    }

    @Test
    fun aWrongSizeIsRefused() {
        on("/a.apk") { it.send(200, apk) }
        on("/chunked.apk") { it.send(200, apk, length = false) }
        val f = tmp.newFile()
        assertEquals(UpdateFail.BAD_FILE, fails { http().download(release(size = 10), f) {} })
        assertEquals(UpdateFail.BAD_FILE, fails { http().download(release("/chunked.apk", 1000), f) {} })
        assertEquals(UpdateFail.DOWNLOAD, fails { http().download(release("/chunked.apk", apk.size + 1L), f) {} })
        assertEquals(UpdateFail.BAD_FILE, fails { http().download(release(size = 1L shl 40), f) {} })
        http().download(release("/chunked.apk", -1), f) {} // unknown size: allowed, the checksum decides
        assertEquals(apk.size.toLong(), f.length())
    }

    @Test
    fun answersThatAreNotOne() {
        on("/releases") { it.send(403, "{}".toByteArray(), "X-RateLimit-Remaining: 0") }
        val e = assertThrows(UpdateException::class.java) { http().releases() }
        assertEquals(UpdateFail.LIMIT, e.reason)
        assertTrue(e.waitMs > 0)
        pages.remove("/releases")
        assertEquals(UpdateFail.SERVER, fails { http().releases() }) // 404
        val gone = http()
        web.close()
        assertEquals(UpdateFail.SERVER, fails { gone.releases() })
        assertEquals(UpdateFail.DOWNLOAD, fails { gone.download(release(), tmp.newFile()) {} })
    }

    @Test
    fun aCancelledDownloadStops() {
        on("/a.apk") { it.send(200, apk) }
        val http = http()
        var blocks = 0
        fails { http.download(release(), tmp.newFile()) { blocks++; http.abort() } }
        assertEquals(1, blocks)
        fails { http.releases() } // and stays stopped
    }

    @Test
    fun theTestServerIsLocal() {
        for (u in listOf("http://10.0.2.2:8000/r.json", "http://127.0.0.1:9/r", "http://192.168.1.4/r")) assertNotNull(u, UpdateEndpoint.local(u))
        for (u in listOf("http://example.com/r", "https://github.com/r", "file:///r", "")) assertNull(u, UpdateEndpoint.local(u))
        val s = UpdateEndpoint.local("http://10.0.2.2:8000/r.json")!!
        assertNotNull(s.check("http://10.0.2.2:8000/a.apk"))
        assertNull(s.check("http://10.0.2.2:8001/a.apk"))
        assertNull(s.check("https://github.com/a.apk"))
    }
}
