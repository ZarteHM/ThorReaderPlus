package dev.thorreader.app.backup

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The `.thorbackup` file: a zip of `backup.json` and the pictures under `covers/`. */
object BackupZip {
    const val EXTENSION = "thorbackup"
    private const val JSON = "backup.json"
    private const val MAX_JSON = 64L shl 20
    private const val MAX_IMAGE = 20L shl 20
    private const val MAX_IMAGES_TOTAL = 1L shl 30

    private val IMAGE_NAME = Regex("""covers/[A-Za-z0-9_-]{1,100}\.jpg""")

    /** Only flat names under covers/: an entry can never be written elsewhere. */
    fun isImageName(name: String) = IMAGE_NAME.matches(name)

    /** Why a file was refused. Nothing is changed in any of these cases. */
    enum class Refusal { NOT_A_BACKUP, DAMAGED, NEWER, UNREADABLE }

    class Refused(val why: Refusal, cause: Throwable? = null) : Exception(why.name, cause)

    /** [images]: entry name -> the file to put there (a missing or oversized one is left out). */
    fun write(out: OutputStream, data: BackupData, images: Map<String, File>) {
        val kept = images.filter { (name, f) -> isImageName(name) && f.isFile && f.length() in 1..MAX_IMAGE }
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(JSON))
            zip.write(BackupJson.write(data).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            kept.forEach { (name, f) ->
                zip.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Read and check the whole of [file], unpacking its pictures into [imagesDir] (under their
     * entry names). A damaged picture is left aside; anything else wrong refuses the file.
     */
    fun read(file: File, imagesDir: File): BackupData {
        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            // It starts like a zip but its table is gone: cut short.
            throw Refused(if (startsAsZip(file)) Refusal.DAMAGED else Refusal.NOT_A_BACKUP, e)
        } catch (e: IOException) {
            throw Refused(Refusal.UNREADABLE, e)
        }
        zip.use {
            val entry = zip.getEntry(JSON) ?: throw Refused(Refusal.NOT_A_BACKUP)
            val data = try {
                BackupJson.read(String(bytes(zip, entry, MAX_JSON), Charsets.UTF_8))
            } catch (e: BackupJson.NotABackup) {
                throw Refused(Refusal.NOT_A_BACKUP, e)
            } catch (e: BackupJson.Newer) {
                throw Refused(Refusal.NEWER, e)
            } catch (e: Exception) {
                throw Refused(Refusal.DAMAGED, e)
            } catch (e: StackOverflowError) { // absurdly nested JSON
                throw Refused(Refusal.DAMAGED, e)
            }
            var total = 0L
            for (e in zip.entries()) {
                if (e.isDirectory || !isImageName(e.name)) continue
                val picture = try {
                    bytes(zip, e, MAX_IMAGE)
                } catch (x: IOException) {
                    continue
                }
                total += picture.size
                if (total > MAX_IMAGES_TOTAL) throw Refused(Refusal.DAMAGED)
                val to = File(imagesDir, e.name)
                to.parentFile?.mkdirs()
                to.writeBytes(picture) // no space left: the caller says so
            }
            return data
        }
    }

    /** The entry's content, at most [max] bytes and matching its CRC. */
    private fun bytes(zip: ZipFile, e: ZipEntry, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val crc = CRC32()
        zip.getInputStream(e).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > max) throw ZipException("${e.name} is too large")
                crc.update(buffer, 0, n)
                out.write(buffer, 0, n)
            }
        }
        if (e.crc >= 0 && crc.value != e.crc) throw ZipException("${e.name} is damaged")
        return out.toByteArray()
    }

    private fun startsAsZip(file: File) = runCatching {
        file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
    }.getOrDefault(false)
}
