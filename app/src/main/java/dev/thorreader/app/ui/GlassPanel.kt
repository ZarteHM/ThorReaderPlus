package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.CoverPalette
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.roundToInt

/** What a glass panel is laid on (PLAN.md "Visual style"). */
enum class GlassKind {
    /** Over the library: the background shows again, in the same place, and hides what is between. Opaque. */
    Frosted,
    /** Over a page or by the keyboard: nearly opaque dark grey. */
    Opaque,
    /** Over a Paper or Sepia page: warm dark grey. */
    Warm,
    /** [Opaque] with a little of the open book's colours: over a Night page or a comic. */
    AmbientOpaque,
}

/** How many [glassPanel] pop-ups are open: the background doesn't drift meanwhile. */
internal object GlassPopups {
    var open by mutableIntStateOf(0)
}

/** Glass as plain numbers (no Android, unit-tested). */
object GlassMath {
    const val GRAIN_SIZE = 128
    const val GRAIN_ALPHA = 0.05f
    const val AMBIENT_ALPHA = 0.35f

    /** The grain: white with a random alpha, always the same. */
    fun grain(): IntArray {
        val r = java.util.Random(7)
        return IntArray(GRAIN_SIZE * GRAIN_SIZE) { (r.nextInt(256) shl 24) or 0xFFFFFF }
    }

    /**
     * Where the bright edge has faded to nothing: a gradient from the top right corner to this point
     * lights the top and right edges and reaches 0 at the other two corners.
     */
    fun highlightEnd(w: Float, h: Float): Pair<Float, Float> {
        val k = w * w / (w * w + h * h).coerceAtLeast(1f)
        return k * w to k * h
    }

    /** The tint at ([x], [y]), 0..1 of a [w] x [h] panel: from the top right corner to the bottom left one. */
    private fun tintAt(x: Float, y: Float, w: Float, h: Float, k: Float): Int {
        val t = ((1 - x) * w * w + y * h * h) / (w * w + h * h)
        return AmbientMath.faded(AmbientMath.mix(AuroraArgb.GLASS_TINT_TOP, AuroraArgb.GLASS_TINT_BOTTOM, t), k)
    }

    private val averageGrain = AmbientMath.faded(0xFFFFFFFF.toInt(), GRAIN_ALPHA / 2)

    /** What a [GlassKind.Frosted] panel shows over [background], for the tests (the app draws it with shaders). */
    fun frostedAt(background: Int, x: Float, y: Float, w: Float, h: Float): Int =
        AuroraArgb.over(averageGrain, AuroraArgb.over(tintAt(x, y, w, h, 1f), AuroraArgb.over(AuroraArgb.GLASS_VEIL, background)))

    /** The same for the reader's glass ([GlassKind.Warm] or [GlassKind.AmbientOpaque]) over [page]. */
    fun readerAt(page: Int, p: CoverPalette, warm: Boolean, x: Float, y: Float, w: Float, h: Float): Int {
        var c = AuroraArgb.over(if (warm) AuroraArgb.GLASS_WARM else AuroraArgb.GLASS_OPAQUE, page)
        if (!warm) c = AuroraArgb.over(AmbientMath.faded(AmbientMath.colorAt(p, x, y, w, h), AMBIENT_ALPHA), c)
        return AuroraArgb.over(averageGrain, AuroraArgb.over(tintAt(x, y, w, h, if (warm) 0.5f else 1f), c))
    }
}

/** Where a panel lies on the background: read while drawing, written only when it moves. */
private data class GlassPlace(val x: Float, val y: Float, val turn: Float, val w: Float, val h: Float) {
    companion object {
        /** Through the screen, so it also works for a pop-up (its own window) and in the turned modes. */
        fun of(panel: LayoutCoordinates, host: LayoutCoordinates?): GlassPlace? {
            if (host == null || !host.isAttached || !panel.isAttached || host.size.width <= 0) return null
            val o = host.screenToLocal(panel.localToScreen(Offset.Zero))
            val side = host.screenToLocal(panel.localToScreen(Offset(100f, 0f)))
            if (o.x.isNaN() || o.y.isNaN() || side.x.isNaN() || side.y.isNaN()) return null
            // Quarter turns only.
            val turn = (atan2(side.y - o.y, side.x - o.x) * 2 / PI).roundToInt() * 90f
            return GlassPlace(o.x, o.y, turn, host.size.width.toFloat(), host.size.height.toFloat())
        }
    }
}

internal fun makeGrainPaint(opacity: Float): Paint {
    val n = GlassMath.GRAIN_SIZE
    val b = Bitmap.createBitmap(GlassMath.grain(), n, n, Bitmap.Config.ARGB_8888)
    return Paint().apply {
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        alpha = (opacity * 255).roundToInt()
    }
}

private val grainPaint by lazy { makeGrainPaint(GlassMath.GRAIN_ALPHA) }

/**
 * Frosted glass, without any blur: what is under it, a tint lit from the top right, a fine grain, a
 * thin edge and a brighter one at the top right. Clips to [shape]. Takes the place of a panel's
 * clip + background + border, with the same size.
 *
 * [popup]: it opens over something, so the background stops drifting while it shows.
 * [shadow]: off for a small menu in its own window, which would cut it.
 */
fun Modifier.glassPanel(kind: GlassKind, shape: Shape, popup: Boolean = true, shadow: Boolean = popup): Modifier = composed {
    val app = ThorApp.instance
    if (popup) DisposableEffect(Unit) {
        GlassPopups.open++
        onDispose { GlassPopups.open-- }
    }
    var place by remember { mutableStateOf<GlassPlace?>(null) }
    this
        .then(if (shadow) Modifier.shadow(24.dp, shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
        .then(if (kind == GlassKind.Frosted) Modifier.onGloballyPositioned { place = GlassPlace.of(it, app.ambient.host) } else Modifier)
        .clip(shape)
        .drawWithCache {
            val w = size.width
            val h = size.height
            // Lit from the top right corner; half as much on the warm glass.
            val k = if (kind == GlassKind.Warm) 0.5f else 1f
            val tint = Paint(Paint.DITHER_FLAG).apply {
                shader = LinearGradient(
                    w, 0f, 0f, h,
                    AmbientMath.faded(AuroraArgb.GLASS_TINT_TOP, k), AmbientMath.faded(AuroraArgb.GLASS_TINT_BOTTOM, k), Shader.TileMode.CLAMP,
                )
            }
            val line = 1.dp.toPx()
            val edge = shape.createOutline(Size((w - line).coerceAtLeast(0f), (h - line).coerceAtLeast(0f)), layoutDirection, this)
            val stroke = Stroke(line)
            val (ex, ey) = GlassMath.highlightEnd(w, h)
            val highlight = Brush.linearGradient(listOf(Glass.Highlight, Glass.Highlight.copy(alpha = 0f)), Offset(w, 0f), Offset(ex, ey))
            onDrawWithContent {
                drawIntoCanvas {
                    val c = it.nativeCanvas
                    val at = place
                    if (kind == GlassKind.Frosted && at != null) {
                        c.save()
                        c.rotate(-at.turn)
                        c.translate(-at.x, -at.y)
                        AmbientPainter.draw(c, at.w, at.h, app, density)
                        c.restore()
                        c.drawColor(AuroraArgb.GLASS_VEIL)
                    } else {
                        // (No background to show: solid, so nothing behind disturbs the text.)
                        if (kind == GlassKind.Frosted) c.drawColor(AuroraArgb.INK_BASE)
                        c.drawColor(if (kind == GlassKind.Warm) AuroraArgb.GLASS_WARM else AuroraArgb.GLASS_OPAQUE)
                        if (kind == GlassKind.AmbientOpaque) AmbientPainter.drawFrozen(c, w, h, app, GlassMath.AMBIENT_ALPHA, density)
                    }
                    c.drawRect(0f, 0f, w, h, tint)
                    c.drawRect(0f, 0f, w, h, grainPaint)
                }
                drawContent()
                translate(line / 2, line / 2) {
                    drawOutline(edge, Glass.Hairline, style = stroke)
                    drawOutline(edge, highlight, style = stroke)
                }
            }
        }
}
