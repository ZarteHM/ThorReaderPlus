package dev.thorreader.app.engine

import kotlin.math.abs

/** A part of a page, in fractions of its width and height. */
data class PanelBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    companion object {
        val WHOLE = PanelBox(0f, 0f, 1f, 1f)
    }
}

/**
 * The panels of a comic page, found by the plain strips between them (white or black): the page is
 * cut into rows, each row into columns, and so on. Panels that overlap or have slanted borders
 * stay together; a page with nothing to cut is one panel. Pure (unit-tested).
 */
object PanelDetector {
    private const val NEAR = 40
    private const val CLEAN = 0.99f
    private const val DEPTH = 4

    /** [gray]: [w] x [h] pixels, 0..255. In reading order: rows from the top, [rtl] rows from the right. */
    fun detect(gray: IntArray, w: Int, h: Int, rtl: Boolean): List<PanelBox> {
        if (w < 32 || h < 32) return listOf(PanelBox.WHOLE)
        // The paper: what the page's outer edge mostly is.
        val edge = ArrayList<Int>(2 * (w + h))
        for (x in 0 until w) { edge.add(gray[x]); edge.add(gray[(h - 1) * w + x]) }
        for (y in 0 until h) { edge.add(gray[y * w]); edge.add(gray[y * w + w - 1]) }
        edge.sort()
        val paper = edge[edge.size / 2].let { if (it >= 128) maxOf(it, 215) else minOf(it, 40) }
        fun plain(p: Int) = abs(p - paper) <= NEAR

        val found = ArrayList<PanelBox>()
        // Right and bottom are excluded, as everywhere below.
        fun cut(l: Int, t: Int, r: Int, b: Int, depth: Int) {
            fun row(y: Int) = (l until r).count { plain(gray[y * w + it]) } >= (r - l) * CLEAN
            fun column(x: Int) = (t until b).count { plain(gray[it * w + x]) } >= (b - t) * CLEAN
            fun runs(from: Int, to: Int, clean: (Int) -> Boolean): List<IntRange> {
                val out = ArrayList<IntRange>()
                var start = -1
                var gap = 0
                for (i in from until to) {
                    if (clean(i)) gap++ else {
                        if (start < 0) start = i else if (gap >= 2) { out.add(start until i - gap); start = i }
                        gap = 0
                    }
                }
                if (start >= 0) out.add(start until to - gap)
                return out
            }
            val rows = runs(t, b, ::row)
            if (rows.isEmpty()) return
            if (rows.size > 1 && depth < DEPTH) {
                rows.forEach { cut(l, it.first, r, it.last + 1, depth + 1) }
                return
            }
            val top = rows.first().first
            val bottom = rows.last().last + 1
            val columns = runs(l, r) { x -> (top until bottom).count { plain(gray[it * w + x]) } >= (bottom - top) * CLEAN }
            if (columns.isEmpty()) return
            if (columns.size > 1 && depth < DEPTH) {
                (if (rtl) columns.reversed() else columns).forEach { cut(it.first, top, it.last + 1, bottom, depth + 1) }
                return
            }
            val left = columns.first().first
            val right = columns.last().last + 1
            // Trimmed smaller: its rows may show a gutter now.
            if (depth < DEPTH && (left > l || right < r || top > t || bottom < b)) {
                cut(left, top, right, bottom, depth + 1)
                return
            }
            // Page numbers and specks are not panels.
            if (right - left < w / 10 || bottom - top < h / 14) return
            found.add(PanelBox(left.toFloat() / w, top.toFloat() / h, right.toFloat() / w, bottom.toFloat() / h))
        }
        cut(0, 0, w, h, 0)
        return if (found.size < 2 || found.size > 16) listOf(PanelBox.WHOLE) else found
    }
}
