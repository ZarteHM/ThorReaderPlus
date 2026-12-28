package dev.thorreader.app

import dev.thorreader.app.opds.DigestAuth
import dev.thorreader.app.opds.SignInRefused
import dev.thorreader.app.opds.WriteRefused
import dev.thorreader.app.opds.postJson
import dev.thorreader.app.opds.sameOrigin
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class CatalogPostTest {
    private val challenge = """Digest realm="testrealm@host.com", qop="auth,auth-int", nonce="dcd98b7102dd2f0e8b11d0f600bfb0c093"""".trim()
    private val bytes = """{"title":"été"}""".toByteArray()

    private class Reply(val code: Int, val header: String) : HttpURLConnection(URL("https://example.invalid")) {
        val sent = ByteArrayOutputStream()
        val fixed get() = fixedContentLength
        override fun connect() = error("No network")
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getOutputStream() = sent
        override fun getHeaderFields() = mapOf("www-authenticate" to listOf(header), "Location" to listOf("/other"))
        override fun getResponseCode(): Int = when (code) {
            -1 -> throw IOException()
            -2 -> throw SocketTimeoutException()
            else -> code
        }
    }

    @Test
    fun onlyOneDigestChallengeCanRepeatThePost() {
        val first = Reply(401, challenge)
        val second = Reply(200, "")
        val attempts = mutableListOf<DigestAuth?>()
        postJson(bytes, true) { attempts.add(it); if (it == null) first else second }
        assertEquals(2, attempts.size)
        val auth = attempts.last()!!.header("Mufasa", "Circle Of Life", "/dir/index.html", "0a4f113b", "POST")
        assertTrue(auth, "440c5a7b9ed304fecd2ddd39c9c7b726" in auth)
        for (c in listOf(first, second)) {
            assertFalse(c.instanceFollowRedirects)
            assertEquals("POST", c.requestMethod)
            assertEquals("application/json", c.getRequestProperty("Content-Type"))
            assertEquals(bytes.size, c.fixed)
            assertArrayEquals(bytes, c.sent.toByteArray())
        }
        var n = 0
        assertThrows(SignInRefused::class.java) { postJson(bytes, true) { n++; Reply(401, challenge) } }
        assertEquals(2, n)
    }

    @Test
    fun noRetryOnDisconnectTimeoutRedirectOrServerError() {
        for (code in listOf(-1, -2, 301, 302, 307, 308, 401, 403, 500, 503)) {
            var n = 0
            val error = assertThrows(IOException::class.java) {
                postJson(bytes, true) { n++; Reply(code, if (code == 401) "Basic" else challenge) }
            }
            assertEquals(1, n)
            assertEquals(code == 403, error is WriteRefused)
            assertEquals(code == 401, error is SignInRefused)
        }
        assertThrows(WriteRefused::class.java) { postJson(bytes, false) { Reply(403, "") } }
        assertTrue(sameOrigin("https://h/opds", "https://H:443/books"))
        for (url in listOf("https://h:444", "http://h", "https://h@bad", "https://bad@h")) assertFalse(sameOrigin("https://h", url))
    }
}
