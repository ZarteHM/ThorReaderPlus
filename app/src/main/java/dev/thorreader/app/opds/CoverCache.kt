package dev.thorreader.app.opds

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update

/**
 * Pictures by address, up to [max] in all ([size] of each, same unit); the ones not used for longest go first.
 * The same cover is asked for at several sizes: one loaded for a large place serves a small one, never the other
 * way round. Any thread. Pure, unit-tested.
 */
internal class CoverCache<T : Any>(private val max: Int, private val size: (T) -> Int) {
    private class Kept<T>(val width: Int, val picture: T)

    private val kept = LinkedHashMap<String, Kept<T>>(16, 0.75f, true)
    private var total = 0

    /** How many pictures have come. */
    private val came = MutableStateFlow(0)

    /** The picture of [url] if it was loaded for a place at least [width] wide. */
    @Synchronized
    fun get(url: String, width: Int): T? = kept[url]?.takeIf { it.width >= width }?.picture

    /** The first of [urls] that has a picture, of any size, with it: now, or once something else has loaded one. Asks for nothing. */
    suspend fun await(urls: List<String>): Pair<String, T> = came.mapNotNull { any(urls) }.first()

    @Synchronized
    private fun any(urls: List<String>): Pair<String, T>? = urls.firstNotNullOfOrNull { u -> kept[u]?.let { u to it.picture } }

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
        came.update { it + 1 }
    }

    @Synchronized
    fun clear() {
        kept.clear()
        total = 0
    }
}

/** A cover that came after the server had refused it. [sharp]: large enough for its place. */
internal data class LateCover<out T>(val picture: T, val sharp: Boolean)

/**
 * A place whose cover the server refused: [show]s the one another place loads ([late], null: none can come), and
 * asks [again], once, each time [returns] changes from [seen]. Ends when it has one large enough. Nothing is
 * asked in between.
 */
internal suspend fun <T : Any> coverLater(late: suspend () -> LateCover<T>?, returns: Flow<Int>, seen: Int, again: suspend () -> T?, show: (T) -> Unit) {
    var tried = seen
    merge(
        flow { emit(late()) },
        returns.filter { it != tried }.map { n ->
            tried = n
            again()?.let { LateCover(it, true) }
        },
    ).first { got ->
        got?.let { show(it.picture) }
        got?.sharp == true
    }
}
