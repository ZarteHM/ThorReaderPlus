package dev.thorreader.app.backup

import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import dev.thorreader.app.ThorApp
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One temporary file. Hold the lock through verification and recording the result. */
internal object BackupWriter {
    private val lock = Mutex()

    suspend fun <T> exclusive(action: suspend () -> T): T = lock.withLock { action() }

    /** Called inside [exclusive]. An automatic check can stop before even making the zip. */
    suspend fun write(
        app: ThorApp,
        needed: (BackupData, Map<String, File>) -> Boolean = { _, _ -> true },
        destination: (BackupData) -> Uri,
    ): Pair<BackupData, Long>? {
        val temp = File(app.cacheDir, "backup.tmp")
        try {
            val (data, images) = app.backup.collect()
            if (!needed(data, images)) return null
            temp.outputStream().use { BackupZip.write(it, data, images) }
            currentCoroutineContext().ensureActive()
            val uri = destination(data)
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: error("no stream")
            out.use { o ->
                temp.inputStream().use { it.copyTo(o) }
                // Onto the card itself, as far as it can: it may be pulled out right after.
                (o as? FileOutputStream)?.let { f -> runCatching { f.fd.sync() } }
            }
            // Read back: "saved" is only said of a file that is really there.
            check(checksum(app.contentResolver.openInputStream(uri) ?: error("no stream")) == checksum(temp.inputStream())) {
                "the copy differs"
            }
            currentCoroutineContext().ensureActive()
            return data to temp.length()
        } finally {
            temp.delete()
        }
    }

    private fun checksum(input: java.io.InputStream): Pair<Long, Long> = input.use {
        val crc = CRC32()
        var size = 0L
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            crc.update(buffer, 0, n)
            size += n
        }
        size to crc.value
    }

    fun full(e: Throwable): Boolean = generateSequence(e) { it.cause }
        .any { it is ErrnoException && it.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true }
}
