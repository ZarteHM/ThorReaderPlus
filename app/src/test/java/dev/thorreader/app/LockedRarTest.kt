package dev.thorreader.app

import com.github.junrar.Archive
import dev.thorreader.app.engine.bookOpenErrorMessage
import dev.thorreader.app.io.LockedArchiveException
import dev.thorreader.app.io.readRar
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.CRC32
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LockedRarTest {

    /** Signature, then [blocks] of a RAR4 (each given without its CRC). */
    private fun rar4(vararg blocks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00))
        for (b in blocks) {
            val crc = CRC32().apply { update(b) }.value.toInt()
            out.write(crc and 0xFF)
            out.write((crc shr 8) and 0xFF)
            out.write(b)
        }
        return out.toByteArray()
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun assertLocked(rar: ByteArray) {
        val t = runCatching { readRar({ Archive(rar.inputStream()) }) { a -> a.fileHeaders.size } }.exceptionOrNull()
        assertTrue("$t", t is LockedArchiveException)
        assertTrue(bookOpenErrorMessage(t!!, pdf = false).en.startsWith("This comic is password-protected"))
    }

    @Test
    fun rar4WithEncryptedNames() {
        // Main header with the "headers are encrypted" flag (0x0080), then what would be ciphertext.
        assertLocked(rar4(bytes(0x73, 0x80, 0, 13, 0, 0, 0, 0, 0, 0, 0)) + ByteArray(32) { 7 })
    }

    @Test
    fun rar4WithEncryptedFiles() {
        val main = bytes(0x73, 0, 0, 13, 0, 0, 0, 0, 0, 0, 0)
        // File "1.jpg", stored, one byte, with the "password" flag (0x0004) only on the file.
        val file = bytes(
            0x74, 0x04, 0x80, 37, 0, 1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 29, 0x30, 5, 0, 0x20, 0, 0, 0,
        ) + "1.jpg".toByteArray()
        assertLocked(rar4(main, file) + byteArrayOf(0))
    }

    // Made with "rar a -m0 -psecret" and "-hpsecret" on a one-byte file.
    @Test
    fun rar5WithEncryptedFiles() = assertLocked(Base64.getDecoder().decode(DATA_LOCKED))

    @Test
    fun rar5WithEncryptedNames() = assertLocked(Base64.getDecoder().decode(HEADERS_LOCKED))

    @Test
    fun anOpenRarIsRead() {
        val main = bytes(0x73, 0, 0, 13, 0, 0, 0, 0, 0, 0, 0)
        val file = bytes(
            0x74, 0, 0x80, 37, 0, 1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 29, 0x30, 5, 0, 0x20, 0, 0, 0,
        ) + "1.jpg".toByteArray()
        val rar = rar4(main, file) + byteArrayOf(0)
        assertEquals(listOf("1.jpg"), readRar({ Archive(rar.inputStream()) }) { a -> a.fileHeaders.map { it.fileName } })
    }

    private companion object {
        const val DATA_LOCKED = "UmFyIRoHAQAzkrXlCgEFBgAFAQGAgABM+FxyRwIDMZAABIEAIB5k8JiAAAAFMS5qcGcwAQADD+5i8rum0kMkmPIFE8gvI5owYFe5NO5U9oBG1cJxMV10DwxAimHEz8bmK7uuGy7a/uDujalYld0RV5/7RR13VlEDBQQA"
        const val HEADERS_LOCKED = "UmFyIRoHAQBUGSjBIQQAAAEPdxljJRjSguD78xrdsmRES3t0ynF63hahfyXfzZRlAGxUdEHaj1uFe3HZ462JzhK5XAUWKrxEq5xKqMM59qfD7zbUH1m4YAYeSmmJZTl8Bq93kF5y/KDWkGsRZS9GJuhJhjfpdIZk1dqVrf2NsAhHji60irDju177gAETIYlk681q1D8gwhe1wWqlDry05NY0b9MfPTset883Rh/G8D9xl9xoOadX7pYbYSC1LDoEipHnUMCiBO6mUa6obCHG9x61DqLcbfdhfNmIpF79"
    }
}
