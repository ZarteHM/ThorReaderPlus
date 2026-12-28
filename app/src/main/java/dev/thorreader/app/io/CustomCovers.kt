package dev.thorreader.app.io

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.data.Book
import java.io.File
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The user's own pictures for a book's front cover, spine and back cover (Edit info), picked from
 * internal storage or the SD card. Copied into the app's files (covers/custom), so the book file
 * and its original cover are never touched: resetting just deletes the copy, and the original
 * cover / generated spine / back come back.
 *
 * Front: used wherever the cover is shown (library, Edit info, Inspect, open / close animation).
 * Spine and back: Inspect only.
 */
object CustomCovers {
    enum class Part(@StringRes val label: Int, val file: String) {
        FRONT(R.string.part_front, "front"),
        SPINE(R.string.part_spine, "spine"),
        BACK(R.string.part_back, "back"),
    }

    /** Longest side kept (plenty for the full-screen cover and Inspect's textures). */
    private const val MAX_SIDE = 2000

    /** (book id, part) -> its picture. A state map: covers on screen update when it changes. */
    private val files = mutableStateMapOf<Pair<Long, Part>, File>()
    private var loaded = false

    private fun dir(context: Context) = File(context.filesDir, "covers/custom")

    /** A series' pictures ("<series key hash>-<part>-<time>.jpg"), for every book of it. */
    private val seriesFiles = mutableStateMapOf<Pair<String, Part>, File>()

    private fun seriesDir(context: Context) = File(context.filesDir, "covers/series")

    private fun seriesId(series: String?): String? =
        dev.thorreader.app.data.seriesKey(series)?.let { dev.thorreader.app.metadata.Http.sha1(it).take(16) }

    fun anySeries(): Boolean = seriesFiles.isNotEmpty()
    fun hasSeries(key: String): Boolean = seriesId(key)?.let { id -> Part.entries.any { (id to it) in seriesFiles } } ?: false

    /** These series (keys) have another name now: their pictures are copied, not over one it has. */
    suspend fun carrySeries(context: Context, moves: Map<String, String>) {
        for ((from, to) in moves) for (part in Part.entries) {
            val old = seriesId(from)?.let { seriesFiles[it to part] } ?: continue
            val id = seriesId(to) ?: continue
            if ((id to part) in seriesFiles) continue
            val copy = File(seriesDir(context), "$id-${part.file}-${System.currentTimeMillis()}.jpg")
            val ok = withContext(Dispatchers.IO) { runCatching { old.copyTo(copy) }.onFailure { copy.delete() }.isSuccess }
            if (!ok) continue
            // (One may have been chosen meanwhile.)
            withContext(Dispatchers.Main) { if ((id to part) in seriesFiles) copy.delete() else seriesFiles[id to part] = copy }
        }
    }

    /** Read what is on disk, once. File names: "<book id>-<part>-<time>.jpg". */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        seriesDir(context).listFiles()?.forEach { f ->
            val bits = f.nameWithoutExtension.split('-')
            val id = bits.getOrNull(0) ?: return@forEach
            val part = Part.entries.firstOrNull { it.file == bits.getOrNull(1) } ?: return@forEach
            val old = seriesFiles[id to part]
            if (old == null || old.lastModified() < f.lastModified()) {
                old?.delete()
                seriesFiles[id to part] = f
            } else {
                f.delete()
            }
        }
        dir(context).listFiles()?.forEach { f ->
            val bits = f.nameWithoutExtension.split('-')
            val id = bits.getOrNull(0)?.toLongOrNull() ?: return@forEach
            val part = Part.entries.firstOrNull { it.file == bits.getOrNull(1) } ?: return@forEach
            val old = files[id to part]
            if (old == null || old.lastModified() < f.lastModified()) {
                old?.delete()
                files[id to part] = f
            } else {
                f.delete()
            }
        }
    }

    /**
     * The picture set for this part, or null. The map is kept in step with the disk (load, set,
     * reset, remove), so no file check here: this runs in every cover drawn, on the main thread.
     * A file deleted behind our back simply fails to decode and the normal cover shows.
     */
    fun file(bookId: Long, part: Part): File? = files[bookId to part]

    fun has(bookId: Long, part: Part): Boolean = file(bookId, part) != null

    /** The picture set for the whole [series] as [part], if any. */
    fun seriesFile(series: String?, part: Part): File? = seriesId(series)?.let { seriesFiles[it to part] }?.takeIf { it.exists() }

    /** [book]'s back cover chosen by the user: its own, else its series' (or null). */
    fun backFor(book: Book): File? = file(book.id, Part.BACK) ?: seriesFile(book.series, Part.BACK)

    /** The front cover to show: the user's picture, else the book's own cover (or null). */
    fun frontPath(book: Book): String? = file(book.id, Part.FRONT)?.path ?: book.coverPath

    /**
     * Copy the picture at [uri] in as [part] of [bookId] (photos are turned upright, large ones
     * scaled down). False if it can't be read as an image.
     */
    suspend fun set(context: Context, bookId: Long, part: Part, uri: Uri): Boolean {
        val out = save(context, dir(context), "$bookId", part, uri) ?: return false
        withContext(Dispatchers.Main) {
            files.put(bookId to part, out)?.takeIf { it != out }?.delete()
        }
        Log.i(TAG, "Custom ${part.file} set for book $bookId (${out.length() / 1024} KB)")
        return true
    }

    /** The picture at [uri] as [part] of every book of [series] (each book's own still wins). */
    suspend fun setForSeries(context: Context, series: String, part: Part, uri: Uri): Boolean {
        val id = seriesId(series) ?: return false
        val out = save(context, seriesDir(context), id, part, uri) ?: return false
        withContext(Dispatchers.Main) {
            seriesFiles.put(id to part, out)?.takeIf { it != out }?.delete()
        }
        Log.i(TAG, "Custom ${part.file} set for series '$series' (${out.length() / 1024} KB)")
        return true
    }

    fun resetSeries(series: String?, part: Part) {
        val id = seriesId(series) ?: return
        seriesFiles.remove(id to part)?.delete()
        Log.i(TAG, "Series ${part.file} reset for '$series'")
    }

    /** Decode [uri] (upright, scaled down) and save it in [d] as "<name>-<part>-<time>.jpg". */
    private suspend fun save(context: Context, d: File, name: String, part: Part, uri: Uri): File? = withContext(Dispatchers.IO) {
        load(context)
        val bmp = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                val side = max(info.size.width, info.size.height)
                if (side > MAX_SIDE) {
                    val k = MAX_SIDE.toFloat() / side
                    d.setTargetSize((info.size.width * k).toInt().coerceAtLeast(1), (info.size.height * k).toInt().coerceAtLeast(1))
                }
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.onFailure { Log.w(TAG, "Custom ${part.file} for $name: not a readable image", it) }.getOrNull()
            ?: return@withContext null
        d.mkdirs()
        val out = File(d, "$name-${part.file}-${System.currentTimeMillis()}.jpg")
        val ok = runCatching { out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }.getOrDefault(false)
        bmp.recycle()
        if (!ok) {
            out.delete()
            return@withContext null
        }
        out
    }

    /** Back to the original cover / the generated spine or back. */
    fun reset(bookId: Long, part: Part) {
        files.remove(bookId to part)?.delete()
        Log.i(TAG, "Custom ${part.file} reset for book $bookId")
    }

    /** The book was removed from the library: drop its pictures. */
    fun removeAll(bookId: Long) {
        Part.entries.forEach { p -> files.remove(bookId to p)?.delete() }
    }
}
