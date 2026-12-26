package dev.thorreader.app.listen

import android.content.Context
import android.media.MediaDataSource
import android.util.Log
import dev.thorreader.app.TAG
import dev.thorreader.app.io.Limits
import dev.thorreader.app.io.SafFile
import dev.thorreader.app.io.SafeXml
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * The audio side of a read-aloud EPUB: its clips and its audio files. Always the user's own file,
 * never the repaired copy. Audio is never read whole into memory: a file stored as it is in the
 * EPUB (the usual case) is played from there, a compressed one is first unpacked to the cache,
 * piece by piece. Not for the main thread.
 */
class OverlayBook private constructor(
    private val context: Context, private val file: SafFile, private val zip: ZipFile, private val smils: List<String>, private val name: String,
) : Closeable {

    /** All the clips of the book, in reading order. SMIL files that can't be read are left out. */
    fun clips(): List<Clip> = smils.flatMap { path ->
        runCatching {
            val e = zip.getEntry(path) ?: throw FileNotFoundException(path)
            Overlays.clips(zip.getInputStream(e).use { Limits.readCapped(it, Limits.MAX_XML, "a chapter") }, path)
        }.onFailure { Log.w(TAG, "Read-aloud: can't read $path (${it.message})") }.getOrDefault(emptyList())
    }

    /** The audio file [path], ready to be played from any place. [FileNotFoundException]: not in the book. */
    fun audio(path: String): MediaDataSource {
        val e = zip.getEntry(path) ?: throw FileNotFoundException(path)
        if (e.method == ZipArchiveEntry.STORED && !e.generalPurposeBit.usesEncryption()) {
            zip.getRawInputStream(e)?.close() // makes the zip reader find where the data starts
            if (e.dataOffset > 0) return ChannelSource(file.channel, e.dataOffset, e.size, null)
        }
        val f = unpacked(path, e)
        val input = FileInputStream(f)
        return ChannelSource(input.channel, 0, f.length(), input)
    }

    /** Unpacks [path] ahead of time if it has to be (the next chapter's audio). */
    fun prepare(path: String) {
        val e = zip.getEntry(path) ?: return
        if (e.method != ZipArchiveEntry.STORED) unpacked(path, e)
    }

    @Synchronized
    private fun unpacked(path: String, e: ZipArchiveEntry): File {
        val dir = File(context.cacheDir, "listen").apply { mkdirs() }
        val f = File(dir, "$name-${"%08x".format(java.util.Locale.ROOT, path.hashCode())}-${e.crc}.audio")
        if (f.exists() && f.length() == e.size) {
            f.setLastModified(System.currentTimeMillis())
            return f
        }
        // This one, the one before and the one after are enough.
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
        if (e.size > MAX_AUDIO || e.size > dir.usableSpace - SPARE) throw IOException("Not enough space for the audio")
        val t0 = System.currentTimeMillis()
        val tmp = File(dir, "${f.name}.tmp")
        try {
            zip.getInputStream(e).use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var n = 0L
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        n += r
                        if (n > MAX_AUDIO) throw IOException("Audio file too large")
                        out.write(buf, 0, r)
                    }
                }
            }
            if (!tmp.renameTo(f)) throw IOException("Can't keep the unpacked audio")
        } finally {
            tmp.delete()
        }
        Log.i(TAG, "Read-aloud: unpacked $path (${f.length() / 1024} KB) in ${System.currentTimeMillis() - t0} ms")
        return f
    }

    override fun close() {
        runCatching { zip.close() }
        file.close()
    }

    companion object {
        private const val MAX_AUDIO = 2L shl 30
        private const val SPARE = 200L shl 20

        /** Opens [file] (and closes it with the book), or null if it has no Media Overlays. */
        fun open(context: Context, file: SafFile, name: String): OverlayBook? {
            var zip: ZipFile? = null
            try {
                val z = ZipFile.builder().setSeekableByteChannel(file.newChannel()).get().also { zip = it }
                fun read(path: String) = z.getEntry(path)?.let { e -> z.getInputStream(e).use { Limits.readCapped(it, Limits.MAX_XML, "an entry") } }
                val opfPath = read("META-INF/container.xml")?.let(Overlays::packagePath)
                val opf = opfPath?.let(::read)
                val smils = if (opf == null || !Overlays.hasAudio(opf)) emptyList() else Overlays.smilPaths(opf, opfPath)
                if (smils.isNotEmpty()) return OverlayBook(context, file, z, smils, name)
            } catch (t: Exception) {
                Log.w(TAG, "Read-aloud: can't tell if the book has audio (${t.message})")
            }
            runCatching { zip?.close() }
            file.close()
            return null
        }
    }
}

/** [size] bytes of [ch] from [start] on, read as the player asks for them. */
private class ChannelSource(private val ch: FileChannel, private val start: Long, private val size: Long, private val owner: Closeable?) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= size) return -1
        if (count == 0) return 0
        val n = minOf(count.toLong(), size - position).toInt()
        return try {
            ch.read(ByteBuffer.wrap(buffer, offset, n), start + position)
        } catch (e: IOException) {
            -1
        }
    }

    override fun getSize(): Long = size
    override fun close() {
        owner?.close()
    }
}
