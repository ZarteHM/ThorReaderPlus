package dev.thorreader.app

import dev.thorreader.app.opds.Downloads
import dev.thorreader.app.opds.Downloads.State
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadsTest {
    @Test
    fun sizes() {
        assertEquals("512 B", Downloads.size(512))
        assertEquals("340 KB", Downloads.size(340L * 1024))
        assertEquals("1.5 MB", Downloads.size(3L * 512 * 1024).replace(',', '.'))
        assertEquals("2.0 GB", Downloads.size(2L shl 30).replace(',', '.'))
    }

    @Test
    fun statusLines() {
        val j = Downloads.Job("k", "Some Manga - Volume 6", "Suwayomi")
        assertEquals("Waiting…", Downloads.statusLine(j))
        j.state = State.RUNNING
        j.bytes = 12L shl 20
        j.total = 48L shl 20
        j.speed = 3L shl 20
        assertEquals("25 % · 12.0 MB / 48.0 MB · 3.0 MB/s", Downloads.statusLine(j).replace(',', '.'))
        j.total = -1
        j.speed = 0
        assertEquals("12.0 MB", Downloads.statusLine(j).replace(',', '.'))
        j.state = State.DONE
        assertEquals("Done · 12.0 MB", Downloads.statusLine(j).replace(',', '.'))
        j.state = State.FAILED
        j.error = "Page 3 of 200: timed out"
        assertEquals("Failed: Page 3 of 200: timed out", Downloads.statusLine(j))
    }
}
