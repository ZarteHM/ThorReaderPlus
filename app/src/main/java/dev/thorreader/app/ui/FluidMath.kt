package dev.thorreader.app.ui

import dev.thorreader.app.engine.CoverPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Four overlapping pools. Coordinates follow the screen after rotation. */
internal object FluidMath {
    const val COUNT = 4
    const val PERIOD = 69.0 // divides AmbientMath.CYCLE
    const val GRAIN = 0.04f
    const val VEIL = 0x8C000000.toInt()
    const val STEPS = 80
    const val ROW = STEPS + 1
    private val x = floatArrayOf(.23f, .78f, .68f, .16f)
    private val y = floatArrayOf(.23f, .21f, .82f, .83f)
    private val rx = floatArrayOf(.56f, .39f, .51f, .33f)
    private val ry = floatArrayOf(.51f, .45f, .41f, .37f)
    private val angle = DoubleArray(ROW) { 2 * PI * (it % STEPS) / STEPS }
    private val ux = FloatArray(ROW) { cos(angle[it]).toFloat() }
    private val uy = FloatArray(ROW) { sin(angle[it]).toFloat() }

    // Expand the waves once so only the phase needs trigonometry during a frame.
    private val cosT = FloatArray(ROW) { (.21 * sin(3 * angle[it]) + .13 * cos(2 * angle[it])).toFloat() }
    private val sinT = FloatArray(ROW) { (.21 * cos(3 * angle[it]) + .13 * sin(2 * angle[it])).toFloat() }
    private val cos2T = FloatArray(ROW) { (.065 * sin(5 * angle[it])).toFloat() }
    private val sin2T = FloatArray(ROW) { (-.065 * cos(5 * angle[it])).toFloat() }

    fun color(i: Int, p: CoverPalette): Int {
        val c = when (i) {
            0 -> p.bg1
            1 -> p.bg2
            2 -> p.bg3
            else -> AmbientMath.mix(p.bg1, p.bg2, .38f)
        }
        return AmbientMath.mix(AuroraArgb.INK_BASE, c, if (i == 3) .58f else .88f)
    }

    /** Three rows of (x, y) pairs: centre, solid rim and transparent rim. The last spoke closes the first. */
    fun mesh(i: Int, phase: Float, w: Float, h: Float, density: Float, out: FloatArray) {
        val t = PI + (phase % PERIOD) * (2 * PI / PERIOD) + i * 1.7
        val s = sin(t).toFloat()
        val c = cos(t).toFloat()
        val s2 = 2 * s * c
        val c2 = c * c - s * s
        val cx = (x[i] + .083f * s) * w
        val cy = (y[i] + .074f * cos(t + i).toFloat()) * h
        val edge = 9f * density
        for (j in 0..STEPS) {
            val r = 1f + cosT[j] * c + sinT[j] * s + cos2T[j] * c2 + sin2T[j] * s2
            val dx = ux[j] * rx[i] * w * r
            val dy = uy[j] * ry[i] * h * r
            val k = 1f + edge / hypot(dx, dy).coerceAtLeast(1f)
            val centre = j * 2
            val inner = centre + 2 * ROW
            val outer = inner + 2 * ROW
            out[centre] = cx
            out[centre + 1] = cy
            out[inner] = cx + dx
            out[inner + 1] = cy + dy
            out[outer] = cx + dx * k
            out[outer + 1] = cy + dy * k
        }
    }
}
