package dev.thorreader.app.journal

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

// What the Journal tab shows, worked out from the journal's days. Pure: days are epoch days, which already are
// local dates, so a change of clocks or of time zone never makes one longer, shorter or missing.

/** Less than this in a day, with no page and no finished book, was only opening a book. */
private const val READ_MS = 60_000L

/** Whether this is a day of reading. */
val JournalTotal.read: Boolean get() = millis >= READ_MS || pages > 0 || finished > 0

/** Whether this is worth a line: a book that was only opened isn't. */
val JournalEntry.read: Boolean get() = millis >= READ_MS || pages > 0 || finished

/** How light a day is in the calendar: 0 (nothing read) to 3 (an hour and more). */
val JournalTotal.heat: Int
    get() = when {
        !read -> 0
        millis < 15 * 60_000L -> 1
        millis < 60 * 60_000L -> 2
        else -> 3
    }

/** One day, without going through the others. */
fun JournalData.day(day: Long): JournalTotal {
    val books = days[day] ?: return JournalTotal()
    return JournalTotal(books.values.sumOf { it.millis }, books.values.sumOf { it.pages }, books.values.count { it.finished })
}

/** The journal up to [today]: a day after it (the clock was wrong), or before 1970 (a damaged backup), is left out. */
fun JournalData.until(today: Long): JournalData =
    if (days.keys.all { it in 0..today }) this else JournalData(days.filterKeys { it in 0..today })

/** Days read one after the other. */
data class Streak(val current: Int = 0, val longest: Int = 0, val readToday: Boolean = false) {
    companion object {
        /** [current] ends today, or yesterday while nothing was read today. */
        fun of(data: JournalData, today: Long): Streak {
            val read = data.readDays(0, today)
            val on = read.toHashSet()
            val last = if (today in on) today else today - 1
            return Streak(generateSequence(last) { it - 1 }.takeWhile { it in on }.count(), longestRun(read), today in on)
        }
    }
}

/** The days of reading from [from] to [to], both included, the oldest first. */
private fun JournalData.readDays(from: Long, to: Long): List<Long> =
    days.keys.filter { it in from..to && day(it).read }.sorted()

/** The most days in a row in [sorted]. */
private fun longestRun(sorted: List<Long>): Int {
    var best = 0
    var run = 0
    var before: Long? = null
    for (d in sorted) {
        run = if (before != null && d == before + 1) run + 1 else 1
        if (run > best) best = run
        before = d
    }
    return best
}

/** A month as a grid of weeks that start on [firstDay]. */
data class MonthGrid(val month: YearMonth, val firstDay: DayOfWeek) {
    val first: Long = month.atDay(1).toEpochDay()
    val last: Long = month.atEndOfMonth().toEpochDay()

    /** Empty cells before the 1st. */
    val blanks: Int = Math.floorMod(month.atDay(1).dayOfWeek.value - firstDay.value, 7)

    /** Rows of 7 cells: an epoch day, or null outside the month. */
    val weeks: List<List<Long?>> = (List<Long?>(blanks) { null } + (first..last))
        .chunked(7).map { week -> week + List(7 - week.size) { null } }

    /** The days' order in a week. */
    val weekDays: List<DayOfWeek> = List(7) { firstDay.plus(it.toLong()) }
}

/** The day to choose when [month] comes up: the last one read, else the 1st. */
fun JournalData.chosenDay(month: YearMonth): Long {
    val first = month.atDay(1).toEpochDay()
    return (month.atEndOfMonth().toEpochDay() downTo first).firstOrNull { day(it).read } ?: first
}

/** The oldest day in the journal, or [today]. */
fun JournalData.firstDay(today: Long): LocalDate = LocalDate.ofEpochDay(days.keys.minOrNull() ?: today)

/** What a year was. */
data class YearReview(
    val year: Int,
    val total: JournalTotal = JournalTotal(),
    val daysRead: Int = 0,
    /** Time read in each month, January first. */
    val months: List<Long> = List(12) { 0L },
    /** 1 to 12; null when no time was counted. */
    val bestMonth: Int? = null,
    val longestStreak: Int = 0,
    /** The book with the most time, and its time. */
    val mostRead: Pair<String, Long>? = null,
    /** Finished books, the newest first: day and title. */
    val finished: List<Pair<Long, String>> = emptyList(),
) {
    companion object {
        fun of(data: JournalData, year: Int): YearReview {
            val from = LocalDate.of(year, 1, 1).toEpochDay()
            val to = LocalDate.of(year, 12, 31).toEpochDay()
            val inYear = JournalData(data.days.filterKeys { it in from..to })
            if (inYear.days.isEmpty()) return YearReview(year)
            val months = LongArray(12)
            val books = HashMap<String, Pair<String, Long>>()
            // The oldest day first: a book is shown under its latest title.
            for (day in inYear.days.keys.sorted()) {
                months[LocalDate.ofEpochDay(day).monthValue - 1] += inYear.day(day).millis
                for ((key, e) in inYear.days.getValue(day)) books[key] = e.title to (books[key]?.second ?: 0L) + e.millis
            }
            val read = inYear.readDays(from, to)
            return YearReview(
                year = year,
                total = inYear.total(),
                daysRead = read.size,
                months = months.toList(),
                bestMonth = months.indices.maxByOrNull { months[it] }?.takeIf { months[it] >= READ_MS }?.plus(1),
                longestStreak = longestRun(read),
                mostRead = books.values.maxByOrNull { it.second }?.takeIf { it.second >= READ_MS },
                finished = inYear.finished(Int.MAX_VALUE),
            )
        }
    }
}
