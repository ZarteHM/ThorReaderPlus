package dev.thorreader.app

import dev.thorreader.app.backup.AutomaticRules
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.Copy
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.OnlineSeries
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomaticBackupTest {
    private val copies = (1..8).map { Copy("content://tree/$it", it.toLong(), 10, 1000) }
    private val book = Book(uri = "", fileName = "a", format = "CBZ", sizeBytes = 1, title = "A", addedAt = 1)
    private val data = BackupData(appVersion = "1", madeAt = 1, books = listOf(BackupBook(book)))

    @Test fun keepFiveAndTheBigOldCopy() {
        val history = copies.take(5) + copies[5].copy(books = 20) + copies[6].copy(books = 19) + copies[7]
        assertEquals(history.takeLast(2), AutomaticRules.rotate(history, emptySet()))
        assertEquals(history, AutomaticRules.decode(AutomaticRules.encode(history)))
    }

    @Test fun removedCopiesDoNotCount() {
        val gone = setOf(copies[1].uri, copies[6].uri)
        assertEquals(listOf(copies.last()), AutomaticRules.rotate(copies, gone))
    }

    @Test fun corruptHistoryCannotAuthorizeDeletion() {
        val text = AutomaticRules.encode(copies)
        for (bad in listOf("broken", text + "broken", text.replace(",\"size\":1000", ""), text.dropLast(1) + ",{}]", AutomaticRules.encode(copies + copies))) {
            assertTrue(AutomaticRules.decode(bad).isEmpty())
        }
    }

    @Test fun aLocalDayCanGoBackwards() {
        val now = Instant.parse("2026-03-29T22:30:00Z").toEpochMilli()
        val today = AutomaticRules.day(now)
        assertNotEquals(AutomaticRules.day(now, ZoneId.of("Europe/Paris")), AutomaticRules.day(now, ZoneId.of("UTC")))
        assertTrue(AutomaticRules.due(now, today + 1, null))
        assertFalse(AutomaticRules.due(now, today, null))
        assertFalse(AutomaticRules.due(now, null, now - 3_599_999))
        assertTrue(AutomaticRules.due(now, null, now - 3_600_000))
        assertTrue(AutomaticRules.due(now, today, now, force = true))
    }

    @Test fun unchangedUnlessRemoved() {
        assertFalse(AutomaticRules.needed(data, "a", "a", true))
        assertTrue(AutomaticRules.needed(data, "a", "a", false))
        assertTrue(AutomaticRules.needed(data, "b", "a", true))
        val empty = data.copy(books = emptyList())
        assertFalse(AutomaticRules.needed(empty, "b", null, false))
        val series = OnlineSeries(9, "c1", "", "", OnlineSeries.BOOK, "b:1", title = "Other", seriesKey = "other", type = "Comics", addedAt = 0)
        val online = empty.copy(online = listOf(HeldSeries(series, emptyList())))
        assertTrue(AutomaticRules.needed(online, "b", null, false))
    }

    @Test fun stableAcrossCollectionOrderAndTimeButSensitiveToPictures() {
        val a = data.copy(settings = mapOf("hidden_series" to linkedSetOf("X", "Y")),
            removedUris = linkedSetOf("a", "b"), seriesDirections = linkedMapOf("Aa" to true, "BB" to false))
        val b = a.copy(madeAt = 3, settings = mapOf("hidden_series" to linkedSetOf("Y", "X")),
            removedUris = linkedSetOf("b", "a"), seriesDirections = linkedMapOf("BB" to false, "Aa" to true))
        val f = AutomaticRules.Picture(3, 10_000)
        val images = mapOf("covers/a.jpg" to f)
        val hash = AutomaticRules.fingerprint(a, images)
        assertEquals(hash, AutomaticRules.fingerprint(b, images))
        assertNotEquals(hash, AutomaticRules.fingerprint(b.copy(settings = emptyMap()), images))
        assertNotEquals(hash, AutomaticRules.fingerprint(b, mapOf("covers/b.jpg" to f)))
        assertNotEquals(hash, AutomaticRules.fingerprint(a, images.mapValues { f.copy(lastModified = 0) }))
        assertNotEquals(hash, AutomaticRules.fingerprint(a, images.mapValues { f.copy(length = 4) }))
    }
}
