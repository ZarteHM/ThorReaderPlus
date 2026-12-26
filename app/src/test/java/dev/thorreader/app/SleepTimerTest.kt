package dev.thorreader.app

import dev.thorreader.app.listen.Clip
import dev.thorreader.app.listen.SleepChoice
import dev.thorreader.app.listen.SleepTimer
import dev.thorreader.app.ui.AuroraArgb
import dev.thorreader.app.ui.DIMMED
import dev.thorreader.app.ui.barColor
import dev.thorreader.app.ui.dimmedTime
import dev.thorreader.app.ui.sleepHelp
import androidx.compose.ui.graphics.toArgb
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sleep timer of read-aloud books: the count, the fade, the end of a chapter. */
class SleepTimerTest {
    private val min = 60_000L

    @Test
    fun offCountsNothing() {
        val t = SleepTimer()
        t.run(0)
        assertEquals(SleepChoice.OFF, t.choice)
        assertNull(t.left(10 * min))
        t.choose(SleepChoice.CHAPTER, 0)
        assertNull(t.left(10 * min))
    }

    @Test
    fun onlyTheTimeListenedToCounts() {
        val t = SleepTimer()
        t.choose(SleepChoice.M30, 0)
        assertEquals(30 * min, t.left(7 * min)) // not playing yet
        t.run(10 * min)
        assertEquals(28 * min, t.left(12 * min))
        t.hold(12 * min)
        assertEquals(28 * min, t.left(17 * min)) // five minutes of pause
        t.hold(18 * min) // paused twice
        t.run(20 * min)
        t.run(21 * min) // a new speed: it was running already
        assertEquals(26 * min, t.left(22 * min))
        assertEquals(0L, t.left(500 * min))
    }

    @Test
    fun aChoiceStartsFromItsWholeLength() {
        val t = SleepTimer()
        t.choose(SleepChoice.M15, 0)
        t.run(0)
        t.choose(SleepChoice.M15, 14 * min)
        assertEquals(15 * min, t.left(14 * min))
        assertEquals(14 * min, t.left(15 * min)) // still running
        // Ended: set again while silent, it waits for the sound.
        t.hold(29 * min)
        assertEquals(0L, t.left(29 * min))
        t.choose(SleepChoice.M15, 29 * min)
        assertEquals(15 * min, t.left(100 * min))
        t.choose(SleepChoice.OFF, 100 * min)
        assertNull(t.left(100 * min))
    }

    @Test
    fun minutesAreRoundedUp() {
        assertEquals(30, SleepTimer.minutes(30 * min))
        assertEquals(28, SleepTimer.minutes(27 * min + 1))
        assertEquals(1, SleepTimer.minutes(3_000))
        assertEquals(1, SleepTimer.minutes(0))
    }

    @Test
    fun fadeOverTheLastTenSeconds() {
        assertEquals(1f, SleepTimer.volume(60_000), 0f)
        assertEquals(1f, SleepTimer.volume(10_000), 0f)
        assertEquals(0.5f, SleepTimer.volume(5_000), 0.001f)
        assertEquals(0f, SleepTimer.volume(0), 0f)
        assertEquals(500L, SleepTimer.nextLook(10_500)) // right to its start
        assertEquals(250L, SleepTimer.nextLook(10_000))
        assertEquals(100L, SleepTimer.nextLook(100))
    }

    @Test
    fun helpInTheMenu() {
        assertNull(sleepHelp(SleepChoice.OFF, 0))
        assertEquals("Stops in 28 min", sleepHelp(SleepChoice.M30, 28))
        assertEquals("Stops at the end of this chapter", sleepHelp(SleepChoice.CHAPTER, 0))
    }

    private fun clip(chapter: String, audio: String, from: Long, to: Long) = Clip(chapter, "$from", audio, from, to)

    private val clips = listOf(
        clip("1", "a", 0, 4_000),
        clip("1", "a", 4_500, 9_000), // half a second of silence before it
        clip("1", "b", 1_000, 3_000), // another file
        clip("2", "b", 3_000, 6_000), // the next chapter in the same file
        clip("3", "c", 0, -1),
        clip("4", "d", 0, 1_000),
    )

    @Test
    fun whereAChapterEnds() {
        assertEquals(3, SleepTimer.nextChapter(clips, 0))
        assertEquals(4, SleepTimer.nextChapter(clips, 3))
        assertNull(SleepTimer.nextChapter(clips, 5))
        assertFalse(SleepTimer.endsChapter(clips, 1))
        assertTrue(SleepTimer.endsChapter(clips, 2))
        assertFalse("the end of the book is not a chapter's end", SleepTimer.endsChapter(clips, 5))
    }

    @Test
    fun aPauseDuringTheFadeSkipsNothing() {
        // The fade started on clip 1, clip 2 is playing.
        assertEquals(1, SleepTimer.startAgain(clips, 2, 1, chapterHeard = false))
        assertEquals("heard to its end", 3, SleepTimer.startAgain(clips, 2, 1, chapterHeard = true))
        assertEquals("no fade: its end wasn't known", 5, SleepTimer.startAgain(clips, 4, -1, chapterHeard = true))
        assertEquals(2, SleepTimer.startAgain(clips, 2, -1, chapterHeard = false))
    }

    @Test
    fun timeLeftInTheChapter() {
        val far = 1_000_000L
        assertEquals(8_000L + 2_000L, SleepTimer.chapterLeft(clips, 0, 1_000, 9_000, far))
        assertEquals(1_000L, SleepTimer.chapterLeft(clips, 2, 2_000, 6_000, far))
        assertEquals(0L, SleepTimer.chapterLeft(clips, 2, 3_500, 6_000, far))
        // Until the end of the file: known only once that file is open.
        assertEquals(7_000L, SleepTimer.chapterLeft(clips, 4, 3_000, 10_000, far))
        assertNull(SleepTimer.chapterLeft(clips, 4, 3_000, 0, far))
        // The last chapter: "End of audio" comes by itself.
        assertNull(SleepTimer.chapterLeft(clips, 5, 0, 1_000, far))
        // Far from the end: no need to add it all up.
        assertEquals(4_000L, SleepTimer.chapterLeft(clips, 0, 0, 9_000, 3_000))
    }

    /** The time left reads on the dimmed bar, over the page of each theme. */
    @Test
    fun theTimeLeftReadsOnTheDimmedBar() {
        for (theme in PageTheme.entries) {
            val bar = barColor(theme).let { it.copy(alpha = it.alpha * DIMMED) }.toArgb()
            val ratio = AccentMath.contrast(dimmedTime(theme).toArgb(), AuroraArgb.over(bar, theme.paper.toArgb()))
            assertTrue("$theme: $ratio", ratio >= 4.5)
        }
    }
}
