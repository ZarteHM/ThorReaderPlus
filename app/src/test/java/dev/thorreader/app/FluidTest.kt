package dev.thorreader.app

import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.engine.Lab
import dev.thorreader.app.ui.AmbientMath
import dev.thorreader.app.ui.AmbientMotion
import dev.thorreader.app.ui.AuroraArgb
import dev.thorreader.app.ui.FluidMath
import dev.thorreader.app.ui.GlassMath
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FluidTest {
    private val mesh = FloatArray(6 * FluidMath.ROW)

    @Test
    fun eachPoolStaysOnScreenWithAClosedSoftEdge() {
        for ((w, h) in listOf(468f to 832f, 832f to 468f, 538f to 468f, 468f to 538f)) {
            for (i in 0 until FluidMath.COUNT) for (s in 0..FluidMath.PERIOD.toInt()) {
                FluidMath.mesh(i, s.toFloat(), w, h, 1f, mesh)
                assertTrue(mesh[0] in 0f..w && mesh[1] in 0f..h)
                val stride = 2 * FluidMath.ROW
                for (j in 0..2) {
                    val start = j * stride
                    assertEquals(mesh[start], mesh[start + stride - 2], 0f)
                    assertEquals(mesh[start + 1], mesh[start + stride - 1], 0f)
                }
                for (j in stride until 2 * stride step 2) {
                    val dx = mesh[j + stride] - mesh[j]
                    val dy = mesh[j + stride + 1] - mesh[j + 1]
                    assertEquals(9f, hypot(dx, dy), .001f)
                }
            }
        }
    }

    @Test
    fun bothClocksWrapWithoutAJump() {
        for (i in 0 until FluidMath.COUNT) {
            FluidMath.mesh(i, 0f, 832f, 468f, 1f, mesh)
            val first = mesh.copyOf()
            for (end in listOf(FluidMath.PERIOD, AmbientMath.CYCLE)) {
                FluidMath.mesh(i, end.toFloat(), 832f, 468f, 1f, mesh)
                assertArrayEquals(first, mesh, 0f)
                FluidMath.mesh(i, (end - .01).toFloat(), 832f, 468f, 1f, mesh)
                assertArrayEquals(first, mesh, .5f)
            }
        }
    }

    @Test
    fun switchingBackMidFadeKeepsThePhaseAndStops() {
        val motion = AmbientMotion()
        motion.run()
        repeat(210) { motion.step(.1) }
        assertFalse(motion.active)
        val phase = motion.phase
        motion.settle(false, true)
        repeat(3) { motion.step(.1) }
        assertEquals(.5f, motion.fluidAlpha, .001f)
        motion.settle(true)
        assertEquals(.5f, motion.fluidAlpha, .001f)
        repeat(7) { motion.step(.1) }
        assertEquals(0f, motion.fluidAlpha, 0f)
        assertEquals(0f, motion.drift, 0f)
        assertEquals(phase, motion.phase, 0.0)
        assertFalse(motion.active)
    }

    @Test
    fun leavingFluidFadesToGentleOrStillWithoutRestarting() {
        for (still in listOf(false, true)) {
            val motion = AmbientMotion()
            motion.settle(false, fluid = true)
            motion.freeze()
            motion.settle(still)
            assertEquals(1f, motion.fluidAlpha, 0f)
            repeat(3) { motion.step(.1) }
            assertEquals(.5f, motion.fluidAlpha, .001f)
            repeat(4) { motion.step(.1) }
            assertEquals(0f, motion.fluidAlpha, 0f)
            assertEquals(if (still) 0f else 1f, motion.drift, 0f)
            assertFalse(motion.active)
        }
    }

    @Test
    fun whiteTextReadsEvenAtPeakGrain() {
        val grain = AmbientMath.faded(-1, FluidMath.GRAIN)
        for (hue in 0 until 360 step 15) {
            fun color(l: Double): Int {
                var c = .12
                while (!Lab.lch(l, c, hue.toDouble()).inGamut()) c -= .005
                return Lab.lch(l, c, hue.toDouble()).argb()
            }
            val p = CoverPalette(color(.30), color(.38), color(.28), 0, 0)
            for (i in 0 until FluidMath.COUNT) {
                val bg = AuroraArgb.over(FluidMath.VEIL, AuroraArgb.over(grain, FluidMath.color(i, p)))
                val glass = GlassMath.frostedAt(bg, 1f, 0f, 832f, 468f)
                for (base in listOf(bg, glass)) {
                    val row = AuroraArgb.over(AuroraArgb.SURFACE_ROW, base)
                    for (ink in listOf(AuroraArgb.INK_PRIMARY, AuroraArgb.INK_SECONDARY, AuroraArgb.INK_TERTIARY)) {
                        assertTrue(AccentMath.contrast(AuroraArgb.over(ink, row), row) >= 4.5)
                    }
                }
            }
        }
    }
}
