package dev.thorreader.app.engine

import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.listen.Mark

/** The sentences of one chapter on MuPDF's pages: the lines of each element, by id. */
class ChapterMarks(val chapter: Int, val lines: Map<String, List<Mark>>)

/** Where the text of a [SliceUnit] is in its picture: `x = left + X * scale`, `y = top + (Y - y0) * scale`. */
class SlicePlace(val scale: Float, val left: Float, val top: Float, private val y0: Float) {
    fun x(pt: Float) = left + pt * scale
    fun y(pt: Float) = top + (pt - y0) * scale
    /** The other way round. */
    fun ptX(px: Float) = (px - left) / scale
    fun ptY(px: Float) = y0 + (px - top) / scale
    fun rect(m: Mark) = Rect(x(m.x0), y(m.y0), x(m.x1), y(m.y1))

    companion object {
        /** The tallest picture made for a page that scrolls. */
        const val MAX_BITMAP = 8192

        fun of(unit: SliceUnit, cfg: LayoutConfig): SlicePlace {
            val m = (cfg.marginPx + cfg.headerPx).toFloat()
            var s = cfg.pxPerPt * unit.scale
            if (unit.overflow) {
                val tall = (unit.y1 - unit.y0) * s
                val room = (MAX_BITMAP - 2 * m).coerceAtLeast(1f)
                if (tall > room) s *= room / tall
            }
            // The column is centred: a smaller text size on this screen leaves wider side margins.
            return SlicePlace(s, maxOf(cfg.marginPx.toFloat(), (unit.slot.w - cfg.textWidthPt() * s) / 2f), m, unit.y0)
        }
    }
}

/** A sentence is on view [view] from the share [from] (0..1) of its letters on. */
data class ViewStep(val view: Int, val from: Float)

object ReadAloudPages {
    fun holds(u: PageUnit, chapter: Int, m: Mark): Boolean {
        if (u !is SliceUnit || u.chapter != chapter || u.page != m.page) return false
        val middle = (m.y0 + m.y1) / 2f
        return middle >= u.y0 && middle < u.y1
    }

    /** The views a sentence of [chapter] goes through, in order; empty if they aren't laid out (yet). */
    fun steps(p: Pagination, chapter: Int, marks: List<Mark>): List<ViewStep> {
        val total = marks.sumOf { it.chars }.coerceAtLeast(1)
        val out = ArrayList<ViewStep>()
        var before = 0
        for (m in marks) {
            val view = p.views.indexOfFirst { v -> v.units.any { holds(it, chapter, m) } }
            if (view >= 0 && out.lastOrNull()?.view != view) out += ViewStep(view, before.toFloat() / total)
            before += m.chars
        }
        return out
    }

    /** The step reached after the share [elapsed] (0..1) of the sentence's time. */
    fun stepAt(steps: List<ViewStep>, elapsed: Float): Int = steps.indexOfLast { it.from <= elapsed }.coerceAtLeast(0)
}
