package dev.thorreader.app.engine

import android.graphics.ColorMatrixColorFilter
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R

/** How strong "Contrast" and "Warm filter" are. */
enum class Strength(@StringRes val label: Int) { OFF(R.string.off), LOW(R.string.strength_low), MEDIUM(R.string.strength_medium), HIGH(R.string.strength_high) }

/** The colour matrices of the pages (4 rows of 5, colours 0..255). Pure (unit-tested in PageColorsTest). */
object PageMatrix {
    private val CONTRAST = floatArrayOf(1f, 1.15f, 1.3f, 1.5f)
    private val GREEN = floatArrayOf(1f, 0.95f, 0.9f, 0.85f)
    private val BLUE = floatArrayOf(1f, 0.85f, 0.7f, 0.55f)

    fun green(s: Strength) = GREEN[s.ordinal]
    fun blue(s: Strength) = BLUE[s.ordinal]

    private fun identity() = FloatArray(20).also { for (i in 0..3) it[i * 6] = 1f }

    /** Darker darks and lighter lights, around the middle grey. */
    fun contrast(s: Strength): FloatArray = identity().also {
        val k = CONTRAST[s.ordinal]
        for (i in 0..2) {
            it[i * 6] = k
            it[i * 5 + 4] = 127.5f * (1 - k)
        }
    }

    /** [m], then less green and blue. Black stays black. */
    fun warmed(m: FloatArray, s: Strength): FloatArray = m.copyOf().also {
        for (i in 5..9) it[i] *= green(s)
        for (i in 10..14) it[i] *= blue(s)
    }

    fun warm(s: Strength): FloatArray = warmed(identity(), s)

    /** What [m] makes of the colour [argb]. */
    fun apply(m: FloatArray, argb: Int): Int {
        val r = argb shr 16 and 255
        val g = argb shr 8 and 255
        val b = argb and 255
        fun row(i: Int) = Math.round((m[i] * r + m[i + 1] * g + m[i + 2] * b + m[i + 4]).coerceIn(0f, 255f))
        return (argb and 0xFF000000.toInt()) or (row(0) shl 16) or (row(5) shl 8) or row(10)
    }
}

/**
 * The colours pages are drawn in: a book's theme, or a comic's contrast, with the warm filter. Every place
 * that draws a page uses these, each made once and kept, so nothing is made while drawing.
 */
class PageColors private constructor(
    /** Null: the picture as it is. */
    val matrix: FloatArray?,
    /** Behind and around the pages. */
    val paper: Color,
    /**
     * Unspecified, or multiplied over the picture once drawn. A strong contrast makes white "whiter than
     * white" inside one matrix, and a warm filter in the same matrix would then hardly show on it.
     */
    val tint: Color,
    cover: PageColors?,
) {
    /** For a picture that keeps its own colours whatever the theme (a cover in Night). */
    val cover: PageColors = cover ?: this
    val filter: ColorFilter? by lazy { matrix?.let { ColorFilter.colorMatrix(ColorMatrix(it)) } }
    val paint: ColorMatrixColorFilter? by lazy { matrix?.let { ColorMatrixColorFilter(it) } }
    val tinted: Boolean = tint != Color.Unspecified

    /** The colour [argb] as a page of these colours shows it. */
    fun shade(argb: Int): Int {
        val c = matrix?.let { PageMatrix.apply(it, argb) } ?: argb
        if (!tinted) return c
        fun part(shift: Int, by: Float) = Math.round((c shr shift and 255) * by) shl shift
        return (c and 0xFFFF0000.toInt()) or part(8, tint.green) or part(0, tint.blue)
    }

    companion object {
        private val warmth = Strength.entries.map { if (it == Strength.OFF) Color.Unspecified else Color(1f, PageMatrix.green(it), PageMatrix.blue(it)) }
        private val pictures = Strength.entries.map { contrast ->
            Strength.entries.map { warm ->
                val both = contrast != Strength.OFF && warm != Strength.OFF
                val matrix = when {
                    contrast != Strength.OFF -> PageMatrix.contrast(contrast)
                    warm != Strength.OFF -> PageMatrix.warm(warm)
                    else -> null
                }
                PageColors(matrix, Color.Black, if (both) warmth(warm) else Color.Unspecified, null)
            }
        }
        private val texts = PageTheme.entries.map { t ->
            Strength.entries.map { warm ->
                if (warm == Strength.OFF) PageColors(t.colorMatrix.values, t.paper, Color.Unspecified, picture(Strength.OFF, warm))
                else PageColors(
                    PageMatrix.warmed(t.colorMatrix.values, warm),
                    Color(t.paper.red, t.paper.green * PageMatrix.green(warm), t.paper.blue * PageMatrix.blue(warm)),
                    Color.Unspecified, picture(Strength.OFF, warm),
                )
            }
        }

        /** The warm filter alone, multiplied over what is read beside the pages (a note). Unspecified: off. */
        fun warmth(warm: Strength): Color = warmth[warm.ordinal]

        /** Comics and PDF. */
        fun picture(contrast: Strength, warm: Strength): PageColors = pictures[contrast.ordinal][warm.ordinal]

        /** Books. */
        fun text(theme: PageTheme, warm: Strength): PageColors = texts[theme.ordinal][warm.ordinal]
    }
}
