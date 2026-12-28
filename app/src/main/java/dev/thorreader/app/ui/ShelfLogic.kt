package dev.thorreader.app.ui

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.io.NaturalOrder

/** What is on the reader's shelves: plain functions, unit-tested (ShelvesTest). */
object ShelfLogic {
    /** The key of [b]'s series, as its stack in the library has it. [known]: the library's manga series. */
    fun seriesOf(b: Book, known: Set<String>): String? = seriesKey(b.series) ?: seriesKey(MangaShelf.unitOf(b, known)?.series)

    /** The [books] on [shelf], by themselves or with their series, each once. */
    fun booksOn(shelf: HeldShelf, books: List<Book>, known: Set<String>): List<Book> =
        books.filter { it.id in shelf.books || shelf.series.isNotEmpty() && seriesOf(it, known) in shelf.series }

    /** The shelves by name, and how many of [books] each has. [empty]: those with none of them too. */
    fun groups(shelves: List<HeldShelf>, books: List<Book>, known: Set<String>, ascending: Boolean, empty: Boolean): List<Pair<String, Int>> {
        val series = books.map { it.id to seriesOf(it, known) }
        return groups(shelves, ascending, empty) { s -> series.count { (id, key) -> id in s.books || key != null && key in s.series } }
    }

    /** The same with what each has given by [count]. */
    fun groups(shelves: List<HeldShelf>, ascending: Boolean, empty: Boolean, count: (HeldShelf) -> Int): List<Pair<String, Int>> =
        shelves.map { s -> s.shelf.name to count(s) }
            .filter { empty || it.second > 0 }
            .sortedWith { a, b -> NaturalOrder.compare(a.first, b.first) * if (ascending) 1 else -1 }

    /**
     * Series (by key) that have no book any more, all of those they had being in one same other series now. [before] and
     * [after]: the series of each book. [arrived]: books that came while their series was here without them, and that series:
     * they take nothing of it along.
     */
    fun moved(before: Map<Long, String?>, after: Map<Long, String?>, arrived: Map<Long, String> = emptyMap()): Map<String, String> {
        val now = after.values.toHashSet()
        val had = before.entries.filter { it.value != null && it.value !in now && arrived[it.key] != it.value }.groupBy({ it.value!! }, { after[it.key] })
        return buildMap { had.forEach { (key, to) -> to.distinct().singleOrNull()?.let { put(key, it) } } }
    }

    /**
     * Those of [moved] that only changed their name: all the books of the new one come from the old one, and none went elsewhere.
     * (A book put right joins another series, which has its own settings.) [origin]: the series each book was in before, for those
     * whose books were changed one after the other.
     */
    fun renamed(moved: Map<String, String>, before: Map<Long, String?>, after: Map<Long, String?>, origin: Map<Long, String>): Map<String, String> =
        moved.filter { (from, to) ->
            after.all { (id, key) -> if (key == to) before[id] == from || before[id] == to && origin[id] == from else origin[id] != from || key == from }
        }

    /**
     * The direction of a book that has just come and goes from one series to another: the one it took from the first ([from]) as it was
     * added isn't its [own]. [to]: that of the second. Null: none chosen.
     */
    fun directionOf(own: Boolean?, from: Boolean?, to: Boolean?): Boolean? = if (own == null || own == from) to else own

    /** The books that had no series and are alone in theirs now. [before], [after]: the key of each one's own series. */
    fun named(before: Map<Long, String?>, after: Map<Long, String?>): Map<Long, String> {
        val count = after.values.groupingBy { it }.eachCount()
        return buildMap { after.forEach { (id, key) -> if (key != null && id in before && before[id] == null && count[key] == 1) put(id, key) } }
    }

    /** A shelf's line in the "Shelves" panel. */
    enum class Mark { OFF, ON, WITH_SERIES }

    /** [bookId] null, or [whole]: about the series [key]. */
    fun markOf(shelf: HeldShelf, bookId: Long?, key: String?, whole: Boolean): Mark {
        val series = key != null && key in shelf.series
        return when {
            whole || bookId == null -> if (series) Mark.ON else Mark.OFF
            series -> Mark.WITH_SERIES
            else -> if (bookId in shelf.books) Mark.ON else Mark.OFF
        }
    }
}
