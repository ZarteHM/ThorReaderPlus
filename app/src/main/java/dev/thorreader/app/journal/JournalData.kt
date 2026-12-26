package dev.thorreader.app.journal

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.ui
import org.json.JSONObject

/** What was read of one book on one day. */
data class JournalEntry(val title: String, val millis: Long = 0, val pages: Int = 0, val finished: Boolean = false)

/** Totals over some days. */
data class JournalTotal(val millis: Long = 0, val pages: Int = 0, val finished: Int = 0)

/**
 * The reading journal: day (epoch day, local time) -> book key -> entry. Immutable and pure.
 * A book's key is its file name and size, so it survives a restore on another console.
 */
data class JournalData(val days: Map<Long, Map<String, JournalEntry>> = emptyMap()) {

    fun add(day: Long, key: String, title: String, millis: Long = 0, pages: Int = 0, finished: Boolean = false): JournalData {
        val books = days[day].orEmpty()
        val old = books[key]
        val new = JournalEntry(
            title, (old?.millis ?: 0) + millis, (old?.pages ?: 0) + pages, finished || old?.finished == true,
        )
        return JournalData(days + (day to books + (key to new)))
    }

    /** Both journals together; what is in both counts once (the larger), so merging twice changes nothing. */
    fun merge(other: JournalData): JournalData {
        val out = days.toMutableMap()
        other.days.forEach { (day, books) ->
            val merged = out[day].orEmpty().toMutableMap()
            books.forEach { (key, e) ->
                val here = merged[key]
                merged[key] = if (here == null) e else JournalEntry(
                    here.title, maxOf(here.millis, e.millis), maxOf(here.pages, e.pages), here.finished || e.finished,
                )
            }
            out[day] = merged
        }
        return JournalData(out)
    }

    /** The days from [from] to [to], both included. */
    fun total(from: Long = Long.MIN_VALUE, to: Long = Long.MAX_VALUE): JournalTotal {
        val entries = days.filterKeys { it in from..to }.values.flatMap { it.values }
        return JournalTotal(entries.sumOf { it.millis }, entries.sumOf { it.pages }, entries.count { it.finished })
    }

    /** Books finished, newest first: day and title. */
    fun finished(limit: Int): List<Pair<Long, String>> = days.keys.sortedDescending().asSequence()
        .flatMap { day -> days.getValue(day).values.asSequence().filter { it.finished }.map { day to it.title } }
        .take(limit).toList()

    fun toJson(): JSONObject = JSONObject().also { o ->
        days.forEach { (day, books) ->
            o.put(day.toString(), JSONObject().also { b ->
                books.forEach { (key, e) ->
                    b.put(key, JSONObject().put("title", e.title).put("ms", e.millis).put("pages", e.pages).put("finished", e.finished))
                }
            })
        }
    }

    companion object {
        private const val DAY_MS = 24 * 3600_000L

        /** Trusts nothing: the text may come from a backup file. Odd values are left out. */
        fun parse(o: JSONObject?): JournalData {
            if (o == null) return JournalData()
            val days = HashMap<Long, Map<String, JournalEntry>>()
            o.keys().forEach { d ->
                val day = d.toLongOrNull() ?: return@forEach
                val books = o.optJSONObject(d) ?: return@forEach
                val entries = HashMap<String, JournalEntry>()
                books.keys().forEach { key ->
                    val e = books.optJSONObject(key)
                    if (e != null) entries[key] = JournalEntry(
                        e.optString("title").take(1000),
                        e.optLong("ms").coerceIn(0, DAY_MS),
                        e.optInt("pages").coerceIn(0, 1_000_000),
                        e.optBoolean("finished"),
                    )
                }
                if (entries.isNotEmpty()) days[day] = entries
            }
            return JournalData(days)
        }
    }
}

/**
 * Reading time without a timer: the time between two signs of the reader (a touch, a button, a
 * page). A longer silence than [IDLE_MS] means nobody was reading, and counts for nothing.
 */
class ReadingClock {
    private var last: Long? = null

    /** A sign of the reader at [now] (ms): the time to add. */
    fun tick(now: Long): Long {
        val before = last
        last = now
        val d = now - (before ?: return 0)
        return if (d in 0..IDLE_MS) d else 0
    }

    /** The book is left at [now]: the last stretch, and the clock stops. */
    fun stop(now: Long): Long = if (last == null) 0 else tick(now).also { last = null }

    companion object {
        const val IDLE_MS = 5 * 60_000L
    }
}

/** "0 min", "45 min", "3 h 05 min". */
fun readingTime(millis: Long): UiText {
    val minutes = millis / 60_000
    return if (minutes < 60) ui(R.string.minutes, minutes) else ui(R.string.hours_minutes, minutes / 60, minutes % 60)
}
