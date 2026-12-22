package dev.thorreader.app

import dev.thorreader.app.engine.PanelBox
import dev.thorreader.app.engine.PanelDetector
import org.junit.Assert.assertEquals
import org.junit.Test

/** T17: the panels of a page. */
class PanelDetectorTest {
    private val w = 600
    private val h = 900

    private fun page(paper: Int, vararg panels: IntArray): IntArray {
        val px = IntArray(w * h) { paper }
        for ((l, t, r, b) in panels) for (y in t until b) for (x in l until r) px[y * w + x] = if ((x + y) % 7 < 3) 90 else 170
        return px
    }

    private fun corners(boxes: List<PanelBox>) = boxes.map { (it.left * w).toInt() to (it.top * h).toInt() }

    private val three = arrayOf(intArrayOf(20, 20, 580, 280), intArrayOf(20, 300, 290, 880), intArrayOf(310, 300, 580, 880))

    @Test
    fun rowsThenColumnsInReadingOrder() {
        assertEquals(listOf(20 to 20, 20 to 300, 310 to 300), corners(PanelDetector.detect(page(255, *three), w, h, rtl = false)))
        assertEquals(listOf(20 to 20, 310 to 300, 20 to 300), corners(PanelDetector.detect(page(255, *three), w, h, rtl = true)))
    }

    @Test
    fun blackGutters() {
        assertEquals(3, PanelDetector.detect(page(0, *three), w, h, rtl = false).size)
    }

    @Test
    fun nothingToCutIsTheWholePage() {
        assertEquals(listOf(PanelBox.WHOLE), PanelDetector.detect(page(255, intArrayOf(20, 20, 580, 880)), w, h, rtl = false))
        assertEquals(listOf(PanelBox.WHOLE), PanelDetector.detect(page(255), w, h, rtl = false))
    }
}
