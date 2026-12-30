package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import dev.thorreader.app.engine.CoverPalette

/** Main thread only. The mesh colours tint a white pixel and fade only along the outer strip. */
internal object FluidPainter {
    private val white = Bitmap.createBitmap(intArrayOf(-1), 1, 1, Bitmap.Config.ARGB_8888)
    private val grain = makeGrainPaint(FluidMath.GRAIN)
    private val colors = IntArray(3 * FluidMath.ROW)
    private val vertices = FloatArray(colors.size * 2)

    fun draw(c: Canvas, w: Float, h: Float, density: Float, phase: Float, from: CoverPalette, to: CoverPalette, fade: Float) {
        c.drawColor(AuroraArgb.INK_BASE)
        for (i in 0 until FluidMath.COUNT) {
            val target = FluidMath.color(i, to)
            val color = if (fade < 1f) AmbientMath.mix(FluidMath.color(i, from), target, fade) else target
            colors.fill(color, 0, 2 * FluidMath.ROW)
            colors.fill(color and 0xFFFFFF, 2 * FluidMath.ROW)
            FluidMath.mesh(i, phase, w, h, density, vertices)
            c.drawBitmapMesh(white, FluidMath.STEPS, 2, vertices, 0, colors, 0, null)
        }
        c.drawRect(0f, 0f, w, h, grain)
        c.drawColor(FluidMath.VEIL)
    }
}
