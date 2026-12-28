package dev.thorreader.app.opds

import java.security.MessageDigest

/**
 * HTTP Digest sign-in (RFC 7616), what Calibre's content server asks for over plain http by
 * default. The password itself is never sent. Pure (unit-tested).
 */
internal class DigestAuth private constructor(
    private val realm: String,
    private val nonce: String,
    private val opaque: String?,
    private val algorithm: String?,
    private val qop: Boolean,
) {
    private var count = 0

    /** The Authorization header for [uri] (path and query). */
    @Synchronized
    fun header(user: String, password: String, uri: String, cnonce: String = newCnonce(), method: String = "GET"): String {
        val name = if (algorithm?.uppercase()?.startsWith("SHA-256") == true) "SHA-256" else "MD5"
        fun h(s: String) = MessageDigest.getInstance(name).digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        var a1 = h("$user:$realm:$password")
        if (algorithm?.lowercase()?.endsWith("-sess") == true) a1 = h("$a1:$nonce:$cnonce")
        val a2 = h("$method:$uri")
        val nc = "%08x".format(java.util.Locale.ROOT, ++count)
        val response = if (qop) h("$a1:$nonce:$nc:$cnonce:auth:$a2") else h("$a1:$nonce:$a2")
        return buildString {
            append("Digest username=${quoted(user)}, realm=${quoted(realm)}, nonce=${quoted(nonce)}, uri=${quoted(uri)}")
            append(", response=\"$response\"")
            if (algorithm != null) append(", algorithm=$algorithm")
            if (opaque != null) append(", opaque=${quoted(opaque)}")
            if (qop) append(", qop=auth, nc=$nc, cnonce=\"$cnonce\"")
        }
    }

    private fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    companion object {
        private val PARAM = Regex("""([A-Za-z-]+)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^\s,]+))""")

        /** The challenge of a WWW-Authenticate [header], or null when it isn't a Digest one it can answer. */
        fun of(header: String): DigestAuth? {
            val start = header.indexOf("Digest ", ignoreCase = true).takeIf { it >= 0 } ?: return null
            val p = PARAM.findAll(header.substring(start + 7)).associate { m ->
                m.groupValues[1].lowercase() to (m.groups[2]?.value?.replace(Regex("""\\(.)"""), "$1") ?: m.groupValues[3])
            }
            val algorithm = p["algorithm"]
            if (algorithm != null && algorithm.uppercase().removeSuffix("-SESS") !in listOf("MD5", "SHA-256")) return null
            val qop = p["qop"]?.split(',')?.map { it.trim() }
            if (qop != null && "auth" !in qop) return null
            return DigestAuth(p["realm"] ?: return null, p["nonce"] ?: return null, p["opaque"], algorithm, qop != null)
        }

        private fun newCnonce(): String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
    }
}
