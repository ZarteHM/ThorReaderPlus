package dev.thorreader.app

import dev.thorreader.app.journal.JournalData
import dev.thorreader.app.journal.JournalEntry
import dev.thorreader.app.journal.MonthGrid
import dev.thorreader.app.journal.ReadingClock
import dev.thorreader.app.journal.Streak
import dev.thorreader.app.journal.YearReview
import dev.thorreader.app.journal.chosenDay
import dev.thorreader.app.journal.day
import dev.thorreader.app.journal.firstDay
import dev.thorreader.app.journal.heat
import dev.thorreader.app.journal.read
import dev.thorreader.app.journal.until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

class JournalStatsTest {
    private val minute = 60_000L
    private fun d(text: String) = LocalDate.parse(text).toEpochDay()

    private fun read(vararg days: String, millis: Long = 20 * minute) =
        days.fold(JournalData()) { j, day -> j.add(d(day), "a|1", "A", millis = millis, pages = 2) }

    @Test fun aStreakWaitsForToday() {
        val before = read("2026-12-22", "2026-12-23", "2026-12-24")
        assertEquals(Streak(3, 3, readToday = false), Streak.of(before, d("2026-12-25")))
        val after = before.add(d("2026-12-25"), "a|1", "A", millis = minute)
        assertEquals(Streak(4, 4, readToday = true), Streak.of(after, d("2026-12-25")))
        // A whole day without reading ends it; the longest stays.
        assertEquals(Streak(0, 3, readToday = false), Streak.of(before, d("2026-12-26")))
    }

    @Test fun aMissedDayStartsAgain() {
        val j = read("2026-03-01", "2026-03-02", "2026-03-03", "2026-03-05")
        assertEquals(Streak(1, 3, readToday = true), Streak.of(j, d("2026-03-05")))
    }

    @Test fun streaksGoOverMonthsYearsAndLeapDays() {
        assertEquals(4, Streak.of(read("2026-10-30", "2026-10-31", "2026-11-01", "2026-11-02"), d("2026-11-02")).current)
        assertEquals(3, Streak.of(read("2025-12-31", "2026-01-01", "2026-01-02"), d("2026-01-02")).current)
        assertEquals(3, Streak.of(read("2028-02-28", "2028-02-29", "2028-03-01"), d("2028-03-01")).current)
        // Not a leap year: 28 February and 1 March follow each other.
        assertEquals(2, Streak.of(read("2026-02-28", "2026-03-01"), d("2026-03-01")).current)
    }

    @Test fun aGlanceIsNotADayOfReading() {
        val today = d("2026-05-05")
        assertFalse(JournalData().add(today, "a|1", "A", millis = minute - 1).day(today).read)
        assertTrue(JournalData().add(today, "a|1", "A", millis = minute).day(today).read)
        assertTrue(JournalData().add(today, "a|1", "A", pages = 1).day(today).read)
        assertTrue(JournalData().add(today, "a|1", "A", finished = true).day(today).read)
        // Two books of 30 s make a minute.
        val two = JournalData().add(today, "a|1", "A", millis = minute / 2).add(today, "b|1", "B", millis = minute / 2)
        assertTrue(two.day(today).read)
        assertEquals(0, Streak.of(JournalData().add(today, "a|1", "A", millis = 5_000), today).current)
    }

    @Test fun heatGoesByTime() {
        val day = d("2026-05-05")
        fun heat(millis: Long, pages: Int = 0) = JournalData().add(day, "a|1", "A", millis = millis, pages = pages).day(day).heat
        assertEquals(0, heat(59_999))
        assertEquals(1, heat(0, pages = 1))
        assertEquals(1, heat(15 * minute - 1))
        assertEquals(2, heat(15 * minute))
        assertEquals(2, heat(60 * minute - 1))
        assertEquals(3, heat(60 * minute))
    }

    @Test fun daysAfterTodayAreIgnored() {
        val today = d("2026-12-25")
        val j = read("2026-12-24", "2026-12-25", "2026-12-26", "2027-01-01")
        val known = j.until(today)
        assertEquals(setOf(d("2026-12-24"), today), known.days.keys)
        assertEquals(Streak(2, 2, readToday = true), Streak.of(j, today))
        assertEquals(2, YearReview.of(known, 2026).daysRead)
        // A damaged backup may hold any number.
        assertTrue(JournalData().add(Long.MIN_VALUE, "a|1", "A", pages = 1).add(Long.MAX_VALUE, "a|1", "A", pages = 1).until(today).days.isEmpty())
        // Nothing to leave out: the same journal.
        assertTrue(known.until(today) === known)
    }

    @Test fun anEmptyJournal() {
        val today = d("2026-12-25")
        assertEquals(Streak(0, 0, readToday = false), Streak.of(JournalData(), today))
        assertEquals(YearReview(2026), YearReview.of(JournalData(), 2026))
        assertEquals(LocalDate.of(2026, 12, 25), JournalData().firstDay(today))
        assertEquals(d("2026-12-01"), JournalData().chosenDay(YearMonth.of(2026, 12)))
    }

    /** The days written around a change of clocks (23 h and 25 h long) still follow each other. */
    @Test fun clockChangesDoNotBreakAStreak() {
        for ((zone, change) in listOf(
            "Europe/Paris" to "2026-03-29", "Europe/Paris" to "2026-10-25",
            "America/New_York" to "2026-03-08", "America/New_York" to "2026-11-01",
            // Midnight itself doesn't exist that day.
            "America/Santiago" to "2026-09-06",
        )) {
            val z = ZoneId.of(zone)
            val day = LocalDate.parse(change)
            assertTrue(zone, Duration.between(day.atStartOfDay(z), day.plusDays(1).atStartOfDay(z)) != Duration.ofDays(1))
            // Read at 23:30 the day before, 12:00 that day, 00:10 the day after.
            val times = listOf(LocalDateTime.of(day.minusDays(1), java.time.LocalTime.of(23, 30)), day.atTime(12, 0), day.plusDays(1).atTime(0, 10))
            val days = times.map { LocalDate.ofInstant(it.atZone(z).toInstant(), z).toEpochDay() }
            val j = days.fold(JournalData()) { data, e -> data.add(e, "a|1", "A", millis = minute) }
            assertEquals("$zone $change", Streak(3, 3, readToday = true), Streak.of(j, days.last()))
            assertTrue(MonthGrid(YearMonth.from(day), DayOfWeek.MONDAY).weeks.flatten().containsAll(listOf(day.toEpochDay())))
        }
    }

    @Test fun aMonthInWeeks() {
        // 1 December 2026 is a Tuesday.
        val monday = MonthGrid(YearMonth.of(2026, 12), DayOfWeek.MONDAY)
        assertEquals(1, monday.blanks)
        assertEquals(5, monday.weeks.size)
        assertTrue(monday.weeks.all { it.size == 7 })
        assertEquals((d("2026-12-01")..d("2026-12-31")).toList(), monday.weeks.flatten().filterNotNull())
        assertEquals(DayOfWeek.SUNDAY, monday.weekDays.last())
        val sunday = MonthGrid(YearMonth.of(2026, 12), DayOfWeek.SUNDAY)
        assertEquals(2, sunday.blanks)
        assertEquals(DayOfWeek.SUNDAY, sunday.weekDays.first())
        assertEquals(6, MonthGrid(YearMonth.of(2026, 12), DayOfWeek.SATURDAY).weekDays.last().value.plus(1))
        // February: 29 days in a leap year, exactly four weeks when it starts on the first day.
        assertEquals(29, MonthGrid(YearMonth.of(2028, 2), DayOfWeek.MONDAY).weeks.flatten().count { it != null })
        val short = MonthGrid(YearMonth.of(2026, 2), DayOfWeek.SUNDAY)
        assertEquals(0, short.blanks)
        assertEquals(4, short.weeks.size)
        // Every cell is under its own day of the week.
        for (first in DayOfWeek.entries) for (m in 1..12) {
            val g = MonthGrid(YearMonth.of(2027, m), first)
            g.weeks.forEach { w -> w.forEachIndexed { i, day -> if (day != null) assertEquals(g.weekDays[i], LocalDate.ofEpochDay(day).dayOfWeek) } }
        }
    }

    @Test fun aMonthOpensOnItsLastDayRead() {
        val j = read("2026-11-03", "2026-11-20").add(d("2026-11-28"), "a|1", "A", millis = 5_000)
        assertEquals(d("2026-11-20"), j.chosenDay(YearMonth.of(2026, 11)))
        assertEquals(d("2026-10-01"), j.chosenDay(YearMonth.of(2026, 10)))
    }

    @Test fun aYear() {
        val j = JournalData()
            .add(d("2025-12-31"), "a|1", "Old", millis = 500 * minute, pages = 100, finished = true)
            .add(d("2026-01-01"), "a|1", "Old title", millis = 30 * minute, pages = 10)
            .add(d("2026-01-02"), "a|1", "New title", millis = 40 * minute, pages = 10, finished = true)
            .add(d("2026-03-10"), "b|1", "B", millis = 60 * minute, pages = 30)
            .add(d("2026-12-31"), "c|1", "C", millis = 45 * minute, pages = 5, finished = true)
        val y = YearReview.of(j, 2026)
        assertEquals(175 * minute, y.total.millis)
        assertEquals(55, y.total.pages)
        assertEquals(2, y.total.finished)
        assertEquals(4, y.daysRead)
        assertEquals(2, y.longestStreak) // 31 December 2025 is not of this year
        assertEquals(1, y.bestMonth)
        assertEquals("New title" to 70 * minute, y.mostRead)
        assertEquals(listOf(d("2026-12-31") to "C", d("2026-01-02") to "New title"), y.finished)
        assertEquals(YearReview(2024), YearReview.of(j, 2024))
        // Pages only: no best month, no most read.
        val pages = YearReview.of(JournalData().add(d("2026-05-01"), "a|1", "A", pages = 3), 2026)
        assertNull(pages.bestMonth)
        assertNull(pages.mostRead)
        assertEquals(1, pages.daysRead)
    }

    @Test fun aBookOnlyOpenedHasNoLine() {
        assertFalse(JournalEntry("A", millis = 16_000).read)
        assertTrue(JournalEntry("A", millis = minute).read)
        assertTrue(JournalEntry("A", pages = 1).read)
        assertTrue(JournalEntry("A", finished = true).read)
        // Nor is it the most read, next to pages with no time.
        val y = YearReview.of(JournalData().add(d("2026-05-01"), "a|1", "A", millis = 16_000).add(d("2026-05-01"), "b|1", "B", pages = 2), 2026)
        assertNull(y.mostRead)
        assertNull(y.bestMonth)
    }

    /** Listening with the screens off: counted every 10 s, a pause isn't, and the clock starts again with the sound. */
    @Test fun listeningCountsWithoutTheReader() {
        val clock = ReadingClock()
        var heard = 0L
        for (t in 0L..15 * minute step 10_000) heard += clock.tick(t)
        heard += clock.stop(15 * minute + 4_000)
        assertEquals(15 * minute + 4_000, heard)
        heard += clock.tick(18 * minute)
        assertEquals(15 * minute + 4_000, heard)
        heard += clock.tick(18 * minute + 10_000)
        assertEquals(15 * minute + 14_000, heard)
    }

    @Test fun daysMonthsYearsAndTotalsAgree() {
        var j = JournalData()
        val from = d("2024-01-15")
        val today = d("2026-12-25")
        for (day in from..today) if (day % 3 != 0L) j = j.add(day, "b|${day % 7}", "B", millis = (day % 90) * 47_000, pages = (day % 11).toInt(), finished = day % 40 == 0L)
        val all = j.until(today).total()
        val years = (2024..2026).map { YearReview.of(j, it) }
        assertEquals(all.millis, years.sumOf { it.total.millis })
        assertEquals(all.pages, years.sumOf { it.total.pages })
        assertEquals(all.finished, years.sumOf { it.finished.size })
        for (y in years) for (m in 1..12) {
            val cells = MonthGrid(YearMonth.of(y.year, m), DayOfWeek.MONDAY).weeks.flatten().filterNotNull()
            assertEquals(y.months[m - 1], cells.sumOf { j.day(it).millis })
            assertEquals(j.total(cells.first(), cells.last()).pages, cells.sumOf { j.day(it).pages })
        }
    }
}
