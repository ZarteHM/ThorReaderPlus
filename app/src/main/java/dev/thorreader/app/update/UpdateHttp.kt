package dev.thorreader.app.update

import dev.thorreader.app.io.Limits
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest

/** [waitMs]: how long the server asked to wait ([UpdateFail.LIMIT]). */
class UpdateException(val reason: UpdateFail, detail: String, val waitMs: Long = 0L) : IOException(detail)

/**
 * The two requests of an update: the list of releases, and the APK. Blocking: never on the main
 * thread. One object per job; [abort] ends it from another thread. Redirects are followed by hand,
 * so that each address is checked by [server] before it is asked. Nothing is sent but the request:
 * the User-Agent is fixed, because Android's own names the device and its build.
 */
class UpdateHttp(private val server: UpdateServer) {
    @Volatile private var aborted = false
    @Volatile private var current: HttpURLConnection? = null

    fun abort() {
        aborted = true
        current?.disconnect()
    }

    /** GitHub's answer, as it came. */
    fun releases(): String {
        val conn = try {
            open(server.releases, "application/vnd.github+json")
        } catch (e: UpdateException) {
            throw e
        } catch (e: UnknownHostException) {
            throw UpdateException(UpdateFail.OFFLINE, "no such host")
        } catch (e: IOException) {
            throw UpdateException(UpdateFail.SERVER, e.toString())
        }
        try {
            return conn.inputStream.use { String(Limits.readCapped(it, MAX_LIST, "the list of versions"), Charsets.UTF_8) }
        } catch (e: IOException) {
            throw UpdateException(UpdateFail.SERVER, e.toString())
        } finally {
            conn.disconnect()
        }
    }

    /** The APK of [r] into [to]. [progress]: bytes so far, after each block read. */
    fun download(r: Release, to: File, progress: (Long) -> Unit) {
        val max = if (r.size > 0) r.size else UpdateLogic.MAX_APK
        if (max > UpdateLogic.MAX_APK) throw UpdateException(UpdateFail.BAD_FILE, "too large: $max bytes")
        val conn = try {
            open(r.url, "application/octet-stream")
        } catch (e: IOException) {
            throw UpdateException(UpdateFail.DOWNLOAD, e.message ?: e.toString())
        }
        try {
            val length = conn.contentLengthLong
            if (length > max || (length >= 0 && r.size > 0 && length != r.size)) {
                throw UpdateException(UpdateFail.BAD_FILE, "$length bytes announced, $max expected")
            }
            var total = 0L
            conn.inputStream.use { input ->
                disk { to.outputStream() }.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (aborted) throw UpdateException(UpdateFail.DOWNLOAD, "cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > max) throw UpdateException(UpdateFail.BAD_FILE, "more than $max bytes")
                        disk { out.write(buf, 0, n) }
                        progress(total)
                    }
                }
            }
            if (r.size > 0 && total != r.size) throw UpdateException(UpdateFail.DOWNLOAD, "broke off at $total of ${r.size} bytes")
        } catch (e: UpdateException) {
            throw e
        } catch (e: IOException) {
            throw UpdateException(UpdateFail.DOWNLOAD, e.toString())
        } finally {
            conn.disconnect()
        }
    }

    /** Writing fails when the storage is full. */
    private inline fun <T> disk(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw UpdateException(UpdateFail.SPACE, e.toString())
    }

    private fun open(address: String, accept: String): HttpURLConnection {
        var uri: URI = server.check(address) ?: throw UpdateException(UpdateFail.SERVER, "address refused")
        repeat(MAX_HOPS) {
            val conn = uri.toURL().openConnection() as HttpURLConnection
            current = conn
            if (aborted) throw UpdateException(UpdateFail.DOWNLOAD, "cancelled")
            var keep = false
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 20_000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", accept)
                conn.setRequestProperty("Accept-Encoding", "identity") // the real size, not a compressed one
                val code = conn.responseCode
                when (code) {
                    200 -> {
                        keep = true
                        return conn
                    }
                    301, 302, 303, 307, 308 -> {
                        val next = conn.getHeaderField("Location").orEmpty()
                        // The address itself isn't logged: a download link is signed.
                        uri = server.check(next, uri) ?: throw UpdateException(UpdateFail.SERVER, "redirect refused")
                    }
                    else -> {
                        val wait = UpdateLogic.limitWait(
                            code, conn.getHeaderField("X-RateLimit-Remaining"), conn.getHeaderField("X-RateLimit-Reset"),
                            conn.getHeaderField("Retry-After"), System.currentTimeMillis(),
                        )
                        if (wait != null) throw UpdateException(UpdateFail.LIMIT, "HTTP $code", wait)
                        throw UpdateException(UpdateFail.SERVER, "HTTP $code")
                    }
                }
            } finally {
                if (!keep) conn.disconnect()
            }
        }
        throw UpdateException(UpdateFail.SERVER, "too many redirects")
    }

    companion object {
        const val USER_AGENT = "ThorReaderPlus"
        private const val MAX_LIST = 4L shl 20
        private const val MAX_HOPS = 5

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        }
    }
}
