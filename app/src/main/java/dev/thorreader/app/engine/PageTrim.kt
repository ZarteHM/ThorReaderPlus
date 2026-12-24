package dev.thorreader.app.engine

/**
 * How a comic / PDF page is trimmed with the pages around it. [mate]: the page shown beside it, or -1;
 * [onLeft]: this one is on the left of the two. [sidesOnly]: endless scroll keeps the white above and below.
 */
data class Trim(val mate: Int = -1, val onLeft: Boolean = true, val sidesOnly: Boolean = false) {
    val key: String get() = ":t$mate${if (onLeft) "L" else "R"}${if (sidesOnly) "s" else ""}"
}

/** The plain border on each side of a page, as a part of its width (left, right) or height. [plain]: the page is all one colour. */
data class Margins(val left: Float, val top: Float, val right: Float, val bottom: Float, val plain: Boolean = false) {
    companion object {
        val NONE = Margins(0f, 0f, 0f, 0f)
        val PLAIN = Margins(0f, 0f, 0f, 0f, plain = true)
    }
}

/** A page made small for [PageTrim.find]: of what each cell covers, the darkest and the lightest channel (0..255). */
class PageScan(val w: Int, val h: Int, val dark: ByteArray, val light: ByteArray)

/** Collects a picture's rows (ARGB, see-through = black, as the reader shows it) into a [PageScan]. */
class PageScanner(private val width: Int, height: Int) {
    private val f = (width / GRID).coerceAtLeast(1)
    private val gw = (width + f - 1) / f
    private val gh = (height + f - 1) / f
    private val dark = ByteArray(gw * gh) { -1 }
    private val light = ByteArray(gw * gh)

    fun row(y: Int, pixels: IntArray) {
        val at = y / f * gw
        for (x in 0 until width) {
            val c = pixels[x]
            val a = c ushr 24
            val r = c shr 16 and 255
            val g = c shr 8 and 255
            val b = c and 255
            var lo = minOf(r, g, b)
            var hi = maxOf(r, g, b)
            if (a != 255) {
                lo = lo * a / 255
                hi = hi * a / 255
            }
            val i = at + x / f
            if (lo < (dark[i].toInt() and 255)) dark[i] = lo.toByte()
            if (hi > (light[i].toInt() and 255)) light[i] = hi.toByte()
        }
    }

    fun done() = PageScan(gw, gh, dark, light)

    private companion object {
        const val GRID = 600
    }
}

/**
 * "Trim borders": how much of a page's white or black border is cut. Pure (unit-tested in PageTrimTest).
 * Never the drawing nor a page number, the same cut for pages alike ([typical]), and the same for the two
 * pages of a view ([cut]).
 */
object PageTrim {
    private const val WHITE = 235
    private const val BLACK = 30

    /** At most this part of a line may be something else (dust)... */
    private const val DUST = 0.005f

    /** ...and nothing that goes on over this many lines: that is a stroke, however thin. */
    private const val STROKE = 3

    /** Left around what is found. */
    private const val KEPT = 0.01f
    const val MOST = 0.15f

    fun find(s: PageScan): Margins {
        if (s.w < 16 || s.h < 16) return Margins.NONE
        val top = plainLines(s, s.h, s.w) { line, i -> line * s.w + i }
        if (top == s.h) return Margins.PLAIN
        val bottom = plainLines(s, s.h, s.w) { line, i -> (s.h - 1 - line) * s.w + i }
        val left = plainLines(s, s.w, s.h) { line, i -> i * s.w + line }
        val right = plainLines(s, s.w, s.h) { line, i -> i * s.w + s.w - 1 - line }
        fun part(n: Int, of: Int) = (n.toFloat() / of - KEPT).coerceIn(0f, MOST)
        return Margins(part(left, s.w), part(top, s.h), part(right, s.w), part(bottom, s.h))
    }

    /** How many of the [lines] lines ([length] cells each) from one edge are all white, or all black. */
    private inline fun plainLines(s: PageScan, lines: Int, length: Int, at: (line: Int, i: Int) -> Int): Int {
        val dust = (length * DUST).toInt()
        for (white in booleanArrayOf(true, false)) {
            // For each cell, how many lines the mark that ends there has been going on.
            var before = IntArray(length)
            var now = IntArray(length)
            var n = 0
            while (n < lines) {
                var odd = 0
                var stroke = 0
                for (i in 0 until length) {
                    val c = at(n, i)
                    val plain = if (white) (s.dark[c].toInt() and 255) >= WHITE else (s.light[c].toInt() and 255) <= BLACK
                    if (plain) {
                        now[i] = 0
                        continue
                    }
                    odd++
                    val run = 1 + maxOf(before[i], if (i > 0) before[i - 1] else 0, if (i < length - 1) before[i + 1] else 0)
                    now[i] = run
                    if (run > stroke) stroke = run
                }
                // What stops the cut began at the first of the lines it is on.
                if (odd > dust || stroke >= STROKE) {
                    n -= (stroke - 1).coerceAtLeast(0)
                    break
                }
                val t = before
                before = now
                now = t
                n++
            }
            if (n > 0) return n
        }
        return 0
    }

    /**
     * The pages looked at for [typical], about ten through the book, without its first and last. Two in a
     * row each time: left and right pages often have their wide margin on opposite sides.
     */
    fun samplePages(count: Int): List<Int> {
        if (count < 3) return (0 until count).toList()
        val inner = count - 2
        if (inner <= 10) return (1..inner).toList()
        return (0 until 5).flatMap { k ->
            val p = 1 + (inner * (2 * k + 1) / 10 - 1).coerceIn(0, inner - 2)
            listOf(p, p + 1)
        }.distinct()
    }

    /** The book's usual border on each side: the median of [pages] (with: is it a double page?), without the plain ones. */
    fun typical(pages: List<Pair<Margins, Boolean>>): Margins {
        val m = pages.filter { !it.first.plain }.map { (margins, double) -> ofOnePage(margins, double) }
        if (m.isEmpty()) return Margins.NONE
        fun median(side: (Margins) -> Float): Float {
            val v = m.map(side).sorted()
            return (v[(v.size - 1) / 2] + v[v.size / 2]) / 2f
        }
        return Margins(median { it.left }, median { it.top }, median { it.right }, median { it.bottom })
    }

    /**
     * Margins in terms of a single page. A double page is two of them: its sides count for twice as much, and
     * the smaller of the two is cut on both, so that its halves stay the same size.
     */
    private fun ofOnePage(m: Margins, double: Boolean): Margins {
        if (!double) return m
        val side = (minOf(m.left, m.right) * 2).coerceAtMost(MOST)
        return m.copy(left = side, right = side)
    }

    /**
     * What is cut of a page whose border is [own]: never more than it has, nor than the book's [typical]
     * one. With a [mate] beside it, both are cut alike (the smaller of the two at the top, at the bottom, on
     * the outside and at the fold): a drawing over both pages still meets, at one scale and one height.
     */
    fun cut(own: Margins, double: Boolean, typical: Margins, trim: Trim, mate: Margins? = null, mateDouble: Boolean = false): Margins {
        if (own.plain) return Margins.NONE
        fun usual(m: Margins, d: Boolean): Margins {
            val p = ofOnePage(m, d)
            val c = Margins(minOf(p.left, typical.left), minOf(p.top, typical.top), minOf(p.right, typical.right), minOf(p.bottom, typical.bottom))
            return if (d) minOf(c.left, c.right).let { c.copy(left = it, right = it) } else c
        }
        var c = usual(own, double)
        if (mate != null && !mate.plain) {
            // (The mate as in a mirror: its outer side is on the other side.)
            val m = usual(mate, mateDouble)
            c = Margins(minOf(c.left, m.right), minOf(c.top, m.top), minOf(c.right, m.left), minOf(c.bottom, m.bottom))
        }
        if (trim.sidesOnly) c = c.copy(top = 0f, bottom = 0f)
        return if (double) c.copy(left = c.left / 2, right = c.right / 2) else c
    }
}

/** The part of a [w] x [h] page (pixels or points) shown for its [part], once [cut]: left, top, width, height. */
class PageRegion(val x: Float, val y: Float, val w: Float, val h: Float) {
    companion object {
        /** Half of a double page: never cut at the fold. */
        fun of(w: Float, h: Float, part: Part, cut: Margins): PageRegion {
            val left = if (part == Part.RIGHT) w / 2 else w * cut.left
            val right = if (part == Part.LEFT) w / 2 else w - w * cut.right
            val top = h * cut.top
            return PageRegion(left, top, right - left, h - h * cut.bottom - top)
        }
    }
}
