package dev.thorreader.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import dev.thorreader.app.TAG
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.io.CustomCovers
import dev.thorreader.app.io.SafeImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Library books' palettes on disk: "<book id>-<the cover's last change>.pal" in [dir], one per
 * book. Anything missing, cut short, damaged or from another version reads as null (it is worked
 * out again); a palette that can't be saved is only worked out again next time.
 */
class PaletteStore(private val dir: File) {
    private fun file(bookId: Long, stamp: Long) = File(dir, "$bookId-$stamp.pal")

    private fun filesOf(bookId: Long): List<File> = dir.listFiles { _, name -> name.startsWith("$bookId-") }.orEmpty().toList()

    fun read(bookId: Long, stamp: Long): CoverPalette? = runCatching {
        val f = file(bookId, stamp)
        if (f.length() != CoverPalette.BYTES.toLong()) null else CoverPalette.fromBytes(f.readBytes())
    }.getOrNull()

    /** Saves [p]; the palette of the book's earlier cover goes. */
    fun write(bookId: Long, stamp: Long, p: CoverPalette) {
        runCatching {
            dir.mkdirs()
            val f = file(bookId, stamp)
            f.writeBytes(p.toBytes())
            filesOf(bookId).forEach { if (it != f) it.delete() }
        }
    }

    fun remove(bookId: Long) {
        runCatching { filesOf(bookId).forEach { it.delete() } }
    }
}

/**
 * The palettes of covers ([CoverPalette]), worked out off the main thread, at most two at a time,
 * and kept: in memory, and on disk for library books.
 */
class PaletteCache(context: Context) {
    private val store by lazy { PaletteStore(File(context.filesDir, "palettes")) }
    private val memory = LruCache<String, CoverPalette>(300)
    private val slots = Semaphore(2)

    /**
     * The palette of [book]'s cover (the user's own picture first). Never fails: no cover, or one
     * that can't be read, gives [CoverPalette.NEUTRAL]. A caller that stops waiting before the
     * work starts cancels it; once started, it is finished and kept.
     */
    suspend fun of(book: Book): CoverPalette {
        val path = CustomCovers.frontPath(book) ?: return CoverPalette.NEUTRAL
        return withContext(Dispatchers.Default) {
            val stamp = File(path).lastModified()
            val key = "$path@$stamp"
            memory.get(key) ?: slots.withPermit {
                // (Below 0: a series read from its catalog, which nothing would take off the disk.)
                val own = book.id >= 0
                memory.get(key) ?: ((if (own) store.read(book.id, stamp) else null) ?: compute(book.title) {
                    SafeImages.decodeFile(path, DECODE_SIDE)
                }?.also { if (own) store.write(book.id, stamp, it) } ?: CoverPalette.NEUTRAL).also { memory.put(key, it) }
            }
        }
    }

    /** The palette of a catalog's cover, already on screen ([cover]); [key]: its address. In memory only. */
    suspend fun ofOnline(key: String, title: String, cover: Bitmap): CoverPalette = memory.get(key) ?: withContext(Dispatchers.Default) {
        slots.withPermit { memory.get(key) ?: (compute(title) { cover } ?: CoverPalette.NEUTRAL).also { memory.put(key, it) } }
    }

    /** The book was removed from the library. */
    fun remove(bookId: Long) = store.remove(bookId)

    /** Null if there is no picture to read. */
    private fun compute(title: String, load: () -> Bitmap?): CoverPalette? {
        val start = SystemClock.elapsedRealtime()
        val p = runCatching { load()?.let { CoverPalette.from(pixels(it), CoverPalette.GRID_W, CoverPalette.GRID_H) } }.getOrNull()
        Log.i(TAG, "Palette: '$title' in ${SystemClock.elapsedRealtime() - start} ms (${(p ?: CoverPalette.NEUTRAL).kind})")
        return p
    }

    private fun pixels(b: Bitmap): IntArray {
        val w = CoverPalette.GRID_W
        val h = CoverPalette.GRID_H
        val small = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== b) small.recycle()
        return px
    }

    private companion object {
        /** Longest side decoded: a cover comes out about 64 px wide. */
        const val DECODE_SIDE = 96
    }
}
