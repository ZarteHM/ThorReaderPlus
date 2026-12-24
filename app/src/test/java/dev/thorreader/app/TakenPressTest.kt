package dev.thorreader.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakenPressTest {
    private val press = TakenPress()

    private fun down(repeat: Int = 0) = press.swallows(true, repeat)
    private fun up() = press.swallows(false, 0)

    @Test
    fun releaseOfATakenPressIsSwallowedOnce() {
        assertFalse(down())
        press.take()
        assertFalse(down(repeat = 1))
        assertTrue(up())
        assertFalse(up())
    }

    @Test
    fun releaseOfAnyOtherPressPasses() {
        assertFalse(down())
        assertFalse(up())
    }

    @Test
    fun aLostReleaseDoesNotSwallowTheNextPress() {
        down()
        press.take()
        assertFalse(down())
        assertFalse(up())
    }
}
