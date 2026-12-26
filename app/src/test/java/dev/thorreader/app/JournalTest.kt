package dev.thorreader.app

import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupJson
import dev.thorreader.app.journal.JournalData
import dev.thorreader.app.journal.ReadingClock
import dev.thorreader.app.journal.readingTime
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class JournalTest {
    private val data = JournalData()
        .add(10, "a|1", "A", millis = 60_000, pages = 3)
        .add(10, "a|1", "A", millis = 30_000, pages = 1, finished = true)
        .add(12, "b|2", "B", pages = 5, finished = true)

    @Test fun addsUpByDayAndBook() {
        assertEquals(90_000, data.total(10, 10).millis)
        assertEquals(9, data.total().pages)
        assertEquals(2, data.total().finished)
        assertEquals(0, data.total(11, 11).pages)
        assertEquals(listOf(12L to "B", 10L to "A"), data.finished(10))
    }

    @Test fun survivesItsFile() = assertEquals(data, JournalData.parse(data.toJson()))

    @Test fun mergingTwiceChangesNothing() {
        val once = JournalData().add(10, "a|1", "A", millis = 10_000).merge(data)
        assertEquals(once, once.merge(data))
        assertEquals(90_000, once.total(10, 10).millis)
    }

    @Test fun silenceDoesNotCount() {
        val clock = ReadingClock()
        assertEquals(0, clock.tick(1_000))
        assertEquals(2_000, clock.tick(3_000))
        assertEquals(0, clock.tick(3_000 + ReadingClock.IDLE_MS + 1))
        assertEquals(500, clock.stop(3_000 + ReadingClock.IDLE_MS + 501))
        assertEquals(0, clock.stop(999_999))
        assertEquals(0, clock.tick(1_000_000))
    }

    @Test fun goesThroughABackup() {
        val backup = BackupData("x", 1, emptyList(), journal = data)
        assertEquals(data, BackupJson.read(BackupJson.write(backup)).journal)
    }

    @Test fun times() {
        assertEquals("0 min", readingTime(59_000))
        assertEquals("3 h 05 min", readingTime(185 * 60_000L))
    }
}
