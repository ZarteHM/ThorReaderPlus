package dev.thorreader.app.opds

/**
 * Pictures by address, up to [max] in all ([size] of each, same unit); the ones not used for longest go first.
 * The same cover is asked for at several sizes: one loaded for a large place serves a small one, never the other
 * way round. Any thread. Pure, unit-tested.
 */
internal class CoverCache<T : Any>(private val max: Int, private val size: (T) -> Int) {
    private class Kept<T>(val width: Int, val picture: T)

    private val kept = LinkedHashMap<String, Kept<T>>(16, 0.75f, true)
    private var total = 0

    /** The picture of [url] if it was loaded for a place at least [width] wide. */
    @Synchronized
    fun get(url: String, width: Int): T? = kept[url]?.takeIf { it.width >= width }?.picture

    /** [picture] was loaded for a place [width] wide. A larger one that came meanwhile stays. */
    @Synchronized
    fun put(url: String, width: Int, picture: T) {
        val before = kept[url]
        if (before != null) {
            if (before.width > width) return
            total -= size(before.picture)
        }
        kept[url] = Kept(width, picture)
        total += size(picture)
        val oldest = kept.entries.iterator()
        while (total > max && oldest.hasNext()) {
            total -= size(oldest.next().value.picture)
            oldest.remove()
        }
    }

    @Synchronized
    fun clear() {
        kept.clear()
        total = 0
    }
}
