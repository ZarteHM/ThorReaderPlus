package dev.thorreader.app.engine

import androidx.annotation.StringRes
import dev.thorreader.app.R

/** "Font" (books): the book's own, or one of the two built into MuPDF. */
enum class TextFont(@StringRes val label: Int, val css: String?) {
    OWN(R.string.text_own, null), SERIF(R.string.font_serif, "serif"), SANS(R.string.font_sans, "sans-serif")
}

/** "Line spacing" (books). */
enum class LineSpacing(@StringRes val label: Int, val css: String?) {
    OWN(R.string.text_own, null), TIGHT(R.string.spacing_tight, "1.2"), RELAXED(R.string.spacing_relaxed, "1.5"), LOOSE(R.string.spacing_loose, "1.8")
}

/** "Alignment" (books). [LEFT] is the side lines start on: the right one in a right-to-left book. */
enum class TextAlignment(@StringRes val label: Int) {
    OWN(R.string.text_own), LEFT(R.string.align_left), JUSTIFIED(R.string.align_justified);

    /** The side the text really goes to: "Left" would be wrong in a right-to-left book. */
    @StringRes
    fun labelIn(rtl: Boolean): Int = if (this == LEFT && rtl) R.string.align_right else label

    fun css(rtl: Boolean): String? = when (this) {
        OWN -> null
        LEFT -> if (rtl) "right" else "left"
        JUSTIFIED -> "justify"
    }
}

/**
 * What the reader changed in the look of one book's text. All "Book's own" ([isOwn]): the book is laid
 * out exactly as if this didn't exist. Pure, unit-tested (BookTextStyleTest).
 */
data class BookTextStyle(
    val font: TextFont = TextFont.OWN,
    val spacing: LineSpacing = LineSpacing.OWN,
    val align: TextAlignment = TextAlignment.OWN,
) {
    val isOwn: Boolean get() = this == OWN

    /** The rules that go after MuPDF's page rules; "" when [isOwn]. */
    fun css(rtl: Boolean): String = buildString {
        font.css?.let {
            append("$TEXT, h1, h2, h3, h4, h5, h6 { font-family: $it !important; } ")
            // Code keeps its font, also in the spans that colour it. (As strong as the rule above, and after it.)
            append("pre *, code *, kbd *, samp * { font-family: inherit !important; } ")
        }
        spacing.css?.let { append("$TEXT { line-height: $it !important; } ") }
        align.css(rtl)?.let { append("p, li, div, blockquote { text-align: $it !important; } ") }
    }

    /** What it adds to the name of a text layout: nothing when [isOwn], so the layouts already on disk stay good. */
    fun layoutSuffix(rtl: Boolean): String = if (isOwn) "" else "-t${font.css ?: ""},${spacing.css ?: ""},${align.css(rtl) ?: ""}"

    /** As kept in the preferences. */
    fun save(): String = "${font.name},${spacing.name},${align.name}"

    companion object {
        val OWN = BookTextStyle()
        private const val TEXT = "body, p, div, span, li, a, blockquote, td, th"

        fun of(font: String?, spacing: String?, align: String?) = BookTextStyle(
            TextFont.entries.firstOrNull { it.name == font } ?: TextFont.OWN,
            LineSpacing.entries.firstOrNull { it.name == spacing } ?: LineSpacing.OWN,
            TextAlignment.entries.firstOrNull { it.name == align } ?: TextAlignment.OWN,
        )

        /** What [save] wrote; anything unknown is "Book's own". */
        fun read(s: String): BookTextStyle = s.split(',').let { of(it.getOrNull(0), it.getOrNull(1), it.getOrNull(2)) }
    }
}
