package dev.thorreader.app.opds

import dev.thorreader.app.R
import dev.thorreader.app.ui
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class WriteRefused : IOException()

internal fun sameOrigin(catalog: String, address: String): Boolean {
    val a = URL(catalog)
    val b = URL(address)
    return b.userInfo == null && a.protocol == b.protocol && a.host.equals(b.host, true) &&
        (if (a.port < 0) a.defaultPort else a.port) == (if (b.port < 0) b.defaultPort else b.port)
}

internal fun HttpURLConnection.challenge(): DigestAuth? =
    headerFields.entries.filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
        .flatMap { it.value }.firstNotNullOfOrNull { DigestAuth.of(it) }

/** No redirects or transport retries. Only a fresh Digest challenge can cause a second request.
 * The answer may be large and cannot tell us what was saved. Read no body at all. */
internal fun postJson(body: ByteArray, signed: Boolean, connect: (DigestAuth?) -> HttpURLConnection) {
    var digest: DigestAuth? = null
    while (true) {
        val conn = connect(digest)
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body) }
            when (conn.responseCode) {
                in 200..299 -> return
                403 -> throw WriteRefused()
                401 -> digest = (if (signed && digest == null) conn.challenge() else null)
                    ?: throw SignInRefused(ui(if (signed) R.string.catalog_wrong_sign_in else R.string.catalog_needs_sign_in))
                else -> throw IOException()
            }
        } finally {
            conn.disconnect()
        }
    }
}
