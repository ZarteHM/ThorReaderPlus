package dev.thorreader.app

import android.view.KeyEvent
import dev.thorreader.app.engine.*
import dev.thorreader.app.ui.*
import org.junit.Assert.*
import org.junit.Test

class ReaderControlsTest {
    @Test fun uprightUsesTheRotatedTopAlone() {
        val mode = ReadingMode.TOP_UPRIGHT
        assertEquals(mode, ReadingMode.BOTTOM.next())
        assertEquals(ReadingMode.BOOK, mode.next())
        assertTrue(mode.isSideways && mode.isTopOnly && !mode.isBook)
        assertEquals(90f, mode.contentRotation)
        for (rtl in listOf(true, false)) {
            val cfg = LayoutConfig.build(mode, rtl, ScreenMetrics.DEFAULT, 12f, 1, true, bottomFontPt = 9f)
            assertEquals(listOf(SlotSize(1080, 1920)), cfg.slots)
            assertEquals(cfg.slots.single(), cfg.wideSlot)
            assertEquals(12f, cfg.fontPt)
            val p = Pagination(cfg, paginateFixed(3, { it == 1 }, { null }, cfg), 1)
            assertEquals(3, p.views.size)
            assertTrue(screenPages(p, 1, mode, Screen.BOTTOM).isEmpty())
            assertEquals(Part.WHOLE, (screenPages(p, 1, mode, Screen.TOP).single().first as FixedUnit).part)
        }
        for (key in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
            assertEquals(DPad.physical(key, ReadingMode.BOOK), DPad.physical(key, mode))
        }
        assertEquals(Turn.NEXT, ShoulderButtons.turn(true, mode, true, true))
    }

    @Test fun stickReleasesBeforeChangingDirectionAndDoesNotRepeat() {
        val keys = mutableListOf<Pair<Int, Boolean>>()
        val stick = RightStick { code, down -> keys.add(code to down) }
        stick.move(0.49f, 0f)
        stick.move(0.5f, 0f)
        stick.move(0.31f, 0f)
        stick.move(0.6f, -0.8f)
        stick.move(0f, -0.3f)
        stick.move(-1f, 0f)
        stick.release()
        stick.release()
        val expected = listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(expected.flatMap { listOf(it to true, it to false) }, keys)
    }

    @Test fun pinchRoundsFromTheInitialSize() {
        assertEquals(6, pinchedPoints(10f, 0.1f))
        assertEquals(13, pinchedPoints(10f, 1.25f))
        assertEquals(24, pinchedPoints(12f, 3f))
    }

    @Test fun scrollZoomSnapsAndKeepsThePointUnderTheFingers() {
        assertEquals(1f, wholePage(1080, 800))
        val whole = wholePage(1080, 2160)
        assertEquals(0.5f, whole)
        assertEquals(whole, snapZoom(0.2f, whole))
        assertEquals(whole, snapZoom(0.52f, whole))
        assertEquals(1f, snapZoom(0.96f, whole))
        assertEquals(1.4f, snapZoom(1.4f, whole))
        assertEquals(3f, snapZoom(4f, whole))
        assertEquals(100, zoomOffset(200, 0.5f, 0f, 0f))
        assertEquals(550, zoomOffset(200, 2f, 250f, 350f))
        val zoom = ScrollZoom(1f)
        zoom.choose = { zoom.selected = it }
        for (step in listOf(ScrollPreset.WHOLE, ScrollPreset.DOUBLE, ScrollPreset.WIDTH)) {
            zoom.cycle()
            assertEquals(step, zoom.selected)
        }
    }
}
