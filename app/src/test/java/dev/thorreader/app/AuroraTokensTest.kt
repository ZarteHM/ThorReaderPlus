package dev.thorreader.app

import dev.thorreader.app.ui.AuroraArgb
import dev.thorreader.app.ui.FocusBands
import dev.thorreader.app.ui.FocusRing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L0: the colour tokens read well, and the focus ring's bands fit together. */
class AuroraTokensTest {
    /** The lightest background the chrome can get (an aurora at L 0.38 under its veil): luminance ~0.06. */
    private val worstBackground = 0xFF464646.toInt()

    @Test
    fun worstBackgroundIsAsDescribed() {
        assertTrue(AccentMath.luminance(worstBackground) in 0.05..0.065)
    }

    @Test
    fun textInksReadOnTheWorstBackground() {
        for (ink in listOf(AuroraArgb.INK_PRIMARY, AuroraArgb.INK_SECONDARY, AuroraArgb.INK_TERTIARY)) {
            val c = AccentMath.contrast(AuroraArgb.over(ink, worstBackground), worstBackground)
            assertTrue("ink ${Integer.toHexString(ink)}: $c", c >= 4.5)
        }
        // Icons only need 3:1.
        val icon = AccentMath.contrast(AuroraArgb.over(AuroraArgb.INK_ICON, worstBackground), worstBackground)
        assertTrue(icon >= 3.0)
    }

    @Test
    fun tertiaryTextReadsOnTheLightestRow() {
        val row = AuroraArgb.LIGHTEST_ROW
        assertTrue(AccentMath.contrast(AuroraArgb.over(AuroraArgb.INK_TERTIARY, row), row) >= 4.5)
    }

    @Test
    fun inksReadOnBlack() {
        for (ink in listOf(AuroraArgb.INK_PRIMARY, AuroraArgb.INK_SECONDARY, AuroraArgb.INK_TERTIARY, AuroraArgb.INK_WARNING)) {
            assertTrue(AccentMath.contrast(AuroraArgb.over(ink, AuroraArgb.INK_BASE), AuroraArgb.INK_BASE) >= 4.5)
        }
    }

    @Test
    fun chosenChipAndSwitchAreMonochromeAndReadable() {
        assertTrue(AccentMath.contrast(AuroraArgb.CHIP_ON_TEXT, AuroraArgb.CHIP_ON) >= 4.5)
        val trackOn = AuroraArgb.over(AuroraArgb.SWITCH_TRACK_ON, AuroraArgb.INK_BASE)
        assertTrue(AccentMath.contrast(AuroraArgb.SWITCH_THUMB_ON, trackOn) >= 3.0)
        // Grey only: red = green = blue.
        for (c in listOf(AuroraArgb.CHIP_ON, AuroraArgb.SWITCH_TRACK_ON, AuroraArgb.SWITCH_TRACK_OFF, AuroraArgb.SWITCH_THUMB_OFF)) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            assertTrue(r == g && g == b)
        }
    }

    @Test
    fun focusRingIsVisibleOnWhiteAndOnBlack() {
        // The white ring stands out from the dark gap next to it, whatever is behind the gap.
        for (behind in listOf(0xFFFFFFFF.toInt(), 0xFFF2F2F2.toInt(), AuroraArgb.INK_BASE, worstBackground)) {
            val gap = AuroraArgb.over(AuroraArgb.FOCUS_GAP, behind)
            assertTrue(AccentMath.contrast(AuroraArgb.FOCUS_RING, gap) >= 1.9)
        }
        // On a black screen, the ring itself is at full contrast.
        assertEquals(21.0, AccentMath.contrast(AuroraArgb.FOCUS_RING, AuroraArgb.INK_BASE), 0.01)
    }

    @Test
    fun focusBandsTouchWithoutGapsOrOverlaps() {
        for (ring in listOf(FocusRing.Outside, FocusRing.Inside, FocusRing.InsideLight)) {
            val bands = FocusBands.of(ring).sortedBy { it.from }
            for (i in 1 until bands.size) assertEquals("$ring", bands[i - 1].to, bands[i].from, 0.001f)
            // Exactly one 2 dp white ring.
            val rings = bands.filter { it.paint == FocusBands.Paint.Ring }
            assertEquals(1, rings.size)
            assertEquals(2f, rings[0].to - rings[0].from, 0.001f)
        }
        // Outside: 3 dp gap, ring from 3 to 5 dp, 4 dp halo from 5 to 9 dp.
        val out = FocusBands.of(FocusRing.Outside)
        assertTrue(out.all { it.from >= 0f })
        assertEquals(3f, out.first { it.paint == FocusBands.Paint.Ring }.from, 0.001f)
        assertEquals(4f, out.first { it.paint == FocusBands.Paint.Halo }.let { it.to - it.from }, 0.001f)
        // Inside: never past the shape's edge (so a clip can't cut it), no halo over the content.
        val inside = FocusBands.of(FocusRing.Inside)
        assertTrue(inside.all { it.to <= 0f })
        assertTrue(inside.none { it.paint == FocusBands.Paint.Halo })
        // On a light chip: the ring on the edge, then 2 dp of solid black before the chip's own colour.
        val light = FocusBands.of(FocusRing.InsideLight).associateBy { it.paint }
        assertEquals(setOf(FocusBands.Paint.Ring, FocusBands.Paint.SolidGap), light.keys)
        assertEquals(0f, light.getValue(FocusBands.Paint.Ring).to, 0.001f)
        assertEquals(2f, light.getValue(FocusBands.Paint.SolidGap).let { it.to - it.from }, 0.001f)
        assertTrue(FocusBands.of(FocusRing.None).isEmpty())
        // The white ring is drawn last, on top.
        for (ring in listOf(FocusRing.Outside, FocusRing.Inside, FocusRing.InsideLight)) assertEquals(FocusBands.Paint.Ring, FocusBands.of(ring).last().paint)
    }

    @Test
    fun overCompositesStraightAlpha() {
        assertEquals(0xFF000000.toInt(), AuroraArgb.over(0x00FFFFFF, AuroraArgb.INK_BASE))
        assertEquals(0xFFFFFFFF.toInt(), AuroraArgb.over(0xFFFFFFFF.toInt(), AuroraArgb.INK_BASE))
        // White at 5 % on black: 13 of 255.
        assertEquals(0xFF0D0D0D.toInt(), AuroraArgb.over(AuroraArgb.SURFACE_ROW, AuroraArgb.INK_BASE))
    }

    @Test
    fun theFocusRingShowsOnEveryFill() {
        // White, chosen chips / a black and white cover's accent, pastels, the Gold theme colour: the light ring.
        for (c in listOf(0xFFFFFFFF, 0xFFF2F2F2, 0xFFF6C8D0, 0xFFCDE8C0, 0xFFE8C14A)) {
            assertEquals(java.lang.Long.toHexString(c), FocusRing.InsideLight, FocusBands.ringOn(c.toInt()))
        }
        // Orange, red, blue, black: white shows by itself.
        for (c in listOf(0xFFE0A050, 0xFFE5574F, 0xFF4F8FE5, 0xFF000000)) {
            assertEquals(java.lang.Long.toHexString(c), FocusRing.Inside, FocusBands.ringOn(c.toInt()))
        }
        // The switch is at 2:1, for every grey.
        for (v in 0..255) {
            val fill = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            val white = AccentMath.contrast(AuroraArgb.FOCUS_RING, fill)
            assertEquals("grey $v", white < 2.0, FocusBands.ringOn(fill) == FocusRing.InsideLight)
        }
    }
}
