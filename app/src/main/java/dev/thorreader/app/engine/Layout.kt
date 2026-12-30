package dev.thorreader.app.engine

import androidx.annotation.StringRes
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.Settings

/** Real pixel sizes of the two screens in their natural (landscape) orientation. */
data class ScreenMetrics(
    val topW: Int,
    val topH: Int,
    val bottomW: Int,
    val bottomH: Int,
    val density: Float,
) {
    companion object {
        val DEFAULT = ScreenMetrics(1920, 1080, 1240, 1080, 2.30625f)
    }
}

/** Size in pixels of one page area (as the reader sees it, i.e. after rotation). */
data class SlotSize(val w: Int, val h: Int)

/**
 * Everything that determines how a book is cut into screen pages.
 * [slots]: page areas of one "view" in READING order (1 or 2). In book modes slot 0 is the
 * screen that shows the first page of each view, which depends on mode and reading direction.
 * [wideSlot]: the whole screen, used for a double-page spread shown in one piece (modes 3/4).
 */
data class LayoutConfig(
    val mode: ReadingMode,
    val rtl: Boolean,
    val slots: List<SlotSize>,
    val wideSlot: SlotSize,
    /**
     * The size text is laid out at: the LARGER of the slots' sizes. Slots with a smaller size
     * draw the same lines scaled down (see [slotScale]), so the text is one continuous flow.
     */
    val fontPt: Float,
    val marginPx: Int,
    /** Pixels per point: 1pt of font = 1/72 inch on the Thor's screen. */
    val pxPerPt: Float,
    /**
     * Height reserved at the top AND bottom of reflowable pages for the running header and page
     * number (0 = off), so text never runs under them.
     */
    val headerPx: Int = 0,
    /** Text size of each slot (reading order). Differs only in book modes with "same size" off. */
    val slotFontPt: List<Float> = List(slots.size) { fontPt },
    /** Comics / PDF: which wide pages are split across the two screens in book modes. */
    val splitWide: SplitWide = SplitWide.AUTO,
    /**
     * Comics / PDF, two pages per view: page 1 is alone in the first view, in the second slot,
     * so pages 2-3, 4-5... share a view, as in a printed book.
     */
    val firstAlone: Boolean = false,
    /** Books: the font, line spacing and alignment chosen for this one. */
    val textStyle: BookTextStyle = BookTextStyle.OWN,
    /** Comics / PDF: the pages' white or black borders are cut ([PageTrim]). */
    val trim: Boolean = false,
) {
    val perView: Int get() = slots.size

    /** How much smaller slot [i] draws the laid-out text (1 = full size). */
    fun slotScale(i: Int): Float = (slotFontPt.getOrElse(i) { fontPt } / fontPt).coerceIn(0.1f, 1f)

    /**
     * Width in layout points of the single text column: the widest every slot can show. A slot
     * with a smaller text size draws the layout scaled down, so it could take a wider column;
     * the larger-text slot limits it (the smaller-text screen gets wider side margins).
     */
    fun textWidthPt(): Float = slots.indices.minOf { i -> (slots[i].w - 2 * marginPx) / (pxPerPt * slotScale(i)) }

    /** Text height of slot [i] in layout points: page minus margins and header bands, unscaled. */
    fun textHeightPt(i: Int): Float = (slots[i].h - 2 * marginPx - 2 * headerPx) / (pxPerPt * slotScale(i))

    companion object {
        fun build(mode: ReadingMode, rtl: Boolean, screens: ScreenMetrics, settings: Settings): LayoutConfig =
            build(
                mode, rtl, screens, settings.fontFor(Screen.TOP), settings.marginLevel, settings.bottomTwoPage,
                settings.showHeader, bottomFontPt = settings.fontFor(Screen.BOTTOM),
            )

        /** [fontPt] = top screen's text size, [bottomFontPt] = bottom screen's (default: same). */
        fun build(
            mode: ReadingMode,
            rtl: Boolean,
            screens: ScreenMetrics,
            fontPt: Float,
            marginLevel: Int,
            bottomTwoPage: Boolean,
            showHeader: Boolean = false,
            bottomFontPt: Float = fontPt,
        ): LayoutConfig {
            // In book modes the reader holds the device sideways, so each screen is used rotated.
            val topRotated = SlotSize(screens.topH, screens.topW)          // 1080 x 1920
            val bottomRotated = SlotSize(screens.bottomH, screens.bottomW) // 1080 x 1240
            val slots: List<SlotSize>
            val wide: SlotSize
            val fonts: List<Float>
            when (mode) {
                ReadingMode.BOOK, ReadingMode.BOOK_REVERSED -> {
                    val firstOnTop = (mode == ReadingMode.BOOK) != rtl
                    slots = if (firstOnTop) listOf(topRotated, bottomRotated) else listOf(bottomRotated, topRotated)
                    fonts = if (firstOnTop) listOf(fontPt, bottomFontPt) else listOf(bottomFontPt, fontPt)
                    wide = slots[0]
                }
                ReadingMode.TOP -> {
                    val half = SlotSize(screens.topW / 2, screens.topH)
                    slots = listOf(half, half)
                    fonts = listOf(fontPt, fontPt)
                    wide = SlotSize(screens.topW, screens.topH)
                }
                ReadingMode.TOP_UPRIGHT -> {
                    wide = topRotated
                    slots = listOf(wide)
                    fonts = listOf(fontPt)
                }
                ReadingMode.BOTTOM -> {
                    wide = SlotSize(screens.bottomW, screens.bottomH)
                    slots = if (bottomTwoPage) {
                        val half = SlotSize(screens.bottomW / 2, screens.bottomH)
                        listOf(half, half)
                    } else {
                        listOf(wide)
                    }
                    fonts = List(slots.size) { bottomFontPt }
                }
            }
            val layoutPt = fonts.max()
            val pxPerPt = screens.density * 160f / 72f
            val marginPx = (Settings.MARGIN_DP[marginLevel] * screens.density).toInt()
            val headerPx = if (showHeader) headerBandPx(layoutPt, pxPerPt, screens.density) else 0
            return LayoutConfig(mode, rtl, slots, wide, layoutPt, marginPx, pxPerPt, headerPx, fonts)
        }
    }
}

/** Running header / page number text is this much smaller than the book's text. */
const val HEADER_TEXT_SCALE = 0.8f

/** Header text size in px for a book font of [fontPt]. */
fun headerTextPx(fontPt: Float, pxPerPt: Float) = fontPt * pxPerPt * HEADER_TEXT_SCALE

/**
 * Height reserved at the top and bottom of a reflowable page for the running header and page
 * number: 1.8x the header text size (grows with the font), at least 20 dp.
 */
fun headerBandPx(fontPt: Float, pxPerPt: Float, density: Float): Int =
    maxOf(headerTextPx(fontPt, pxPerPt) * 1.8f, 20 * density).toInt()

/** Which unit of a view (index in reading order) a screen shows in a book mode. */
fun bookUnitIndexFor(screen: Screen, mode: ReadingMode, rtl: Boolean): Int {
    val leftIdx = if (rtl) 1 else 0
    val screenIsLeft = (screen == Screen.TOP) == (mode == ReadingMode.BOOK)
    return if (screenIsLeft) leftIdx else 1 - leftIdx
}

enum class Part { WHOLE, LEFT, RIGHT }

/** One page area's content. */
sealed interface PageUnit {
    val key: String

    /** What the picture depends on besides the page itself ([key]): how it is trimmed. Empty: nothing. */
    val cut: String get() = ""

    /** Chapter title / outline entry for the menu, if known. */
    val label: String? get() = null
}

data object BlankUnit : PageUnit {
    override val key = "blank"
}

/** A page (or half of a double-page spread) of a fixed-layout book. */
data class FixedUnit(val page: Int, val part: Part, override val label: String? = null, val trim: Trim? = null) : PageUnit {
    override val key = "f$page$part"
    override val cut = trim?.key ?: ""

    /** The whole page, as it is in endless scroll: only its sides are trimmed. */
    fun forScroll() = copy(part = Part.WHOLE, trim = trim?.let { Trim(sidesOnly = true) })
}

/**
 * A page of a reflowable book: points [y0, y1) of MuPDF tall page ([chapter], [page]), laid out
 * for [slot]. Always whole lines. [fracStart]/[fracEnd] locate it within the chapter
 * independently of font/layout, for saving the position. [overflow]: content taller than the
 * slot (a single huge image/table), so the page scrolls.
 */
data class SliceUnit(
    val chapter: Int,
    val page: Int,
    val y0: Float,
    val y1: Float,
    val slot: SlotSize,
    val fracStart: Float,
    val fracEnd: Float,
    /** The chapter name for this page (also shown in the menu). */
    override val label: String?,
    val overflow: Boolean,
    /** Running header drawn on this page: only the left page of a view (right page in RTL). */
    val header: String? = null,
    /** Drawn at this fraction of the laid-out size (a screen set to a smaller text size). */
    val scale: Float = 1f,
) : PageUnit {
    override val key = "s$chapter.$page:$y0:$y1:${slot.w}x${slot.h}:h${header.hashCode()}:x$scale"
}

/** What is visible at once: 1 or 2 units in reading order. [wide] = one spread filling the screen. */
data class PageView(val units: List<PageUnit>, val wide: Boolean = false) {
    /** How many real pages it shows (blank ones left out). */
    val pages: Int get() = units.count { it !is BlankUnit }
}

/** Layout-independent reading position. Fixed: chapter = page index. Reflowable: chapter + fraction. */
data class Anchor(val chapter: Int, val fraction: Float)

/**
 * The views for one layout. [layoutId] identifies the text layout (width/font/...) so rendered
 * pages can be reused across re-publishes. Reflowable books are published progressively:
 * [complete] = false while only chapters [firstChapter]..[lastChapter] of [chapterCount] are in.
 */
class Pagination(
    val config: LayoutConfig,
    val views: List<PageView>,
    val generation: Int,
    val layoutId: String = "fixed",
    val complete: Boolean = true,
    val chapterCount: Int = 0,
) {

    fun slotFor(view: PageView, unitIndex: Int): SlotSize =
        if (view.wide) config.wideSlot else config.slots[unitIndex.coerceAtMost(config.slots.lastIndex)]

    fun anchorOf(viewIndex: Int): Anchor? {
        val view = views.getOrNull(viewIndex) ?: return null
        return when (val u = view.units.firstOrNull { it !is BlankUnit }) {
            is FixedUnit -> Anchor(u.page, 0f)
            is SliceUnit -> Anchor(u.chapter, u.fracStart + 0.0001f)
            else -> null
        }
    }

    fun findView(anchor: Anchor): Int {
        views.forEachIndexed { i, v ->
            for (u in v.units) {
                when (u) {
                    is FixedUnit -> if (u.page >= anchor.chapter) return i
                    is SliceUnit -> if (u.chapter > anchor.chapter || (u.chapter == anchor.chapter && u.fracEnd > anchor.fraction)) return i
                    else -> Unit
                }
            }
        }
        return (views.size - 1).coerceAtLeast(0)
    }

    /**
     * The place to stay on when another layout replaces this one: [kept], the one this layout
     * was itself opened at, while view [viewIndex] still shows it, else that view's first page.
     * (With the first page every time, switching a setting on and off would drift back.)
     */
    fun placeToKeep(viewIndex: Int, kept: Anchor?): Anchor? =
        kept?.takeIf { findView(it) == viewIndex } ?: anchorOf(viewIndex)

    fun labelAt(viewIndex: Int): String? = views.getOrNull(viewIndex)?.units?.firstNotNullOfOrNull { it.label }

    /** Reflowable page numbers, counted over the whole book (only once it is fully laid out). */
    private val sliceNumbers: Map<String, Int>? by lazy {
        if (!complete) return@lazy null
        val map = HashMap<String, Int>()
        var n = 0
        for (v in views) for (u in v.units) if (u is SliceUnit) map[u.key] = ++n
        map
    }

    /** The printed page number of [unit], or null if not known (yet) / blank page. */
    fun pageNumber(unit: PageUnit): Int? = when (unit) {
        is FixedUnit -> unit.page + 1
        is SliceUnit -> sliceNumbers?.get(unit.key)
        else -> null
    }

    fun isLastView(i: Int): Boolean = complete && i == views.size - 1

    /**
     * Does view 0 show the real start of the book? Not always for a reflowable book still being
     * laid out: it may start at the chapter being read, with the earlier chapters still to come.
     */
    val startsAtBookStart: Boolean by lazy {
        complete || views.firstNotNullOfOrNull { v -> v.units.firstOrNull { it !is BlankUnit } }.let { u -> u !is SliceUnit || u.chapter == 0 }
    }

    /** Page number shown for a view (its first page), or null if not known yet. */
    fun pageNumberOfView(i: Int): Int? = views.getOrNull(i)?.units?.firstNotNullOfOrNull { pageNumber(it) }

    /** Total pages: real pages for PDF/comics, this layout's pages for books (once complete). */
    val pageCount: Int? by lazy {
        val fixedMax = views.maxOfOrNull { v -> v.units.maxOfOrNull { (it as? FixedUnit)?.page ?: -1 } ?: -1 } ?: -1
        if (fixedMax >= 0) fixedMax + 1 else sliceNumbers?.size
    }

    /** The view showing page [n], or null if there is no such page (yet). */
    fun viewOfPage(n: Int): Int? = views.indexOfFirst { v -> v.units.any { pageNumber(it) == n } }.takeIf { it >= 0 }

    /** Chapters (TOC / running-header names) with the view each starts on, in order. */
    val chapters: List<Pair<String, Int>> by lazy {
        val out = ArrayList<Pair<String, Int>>()
        var last: String? = null
        views.forEachIndexed { i, v ->
            val label = v.units.firstNotNullOfOrNull { it.label }
            if (label != null && label != last) out += label to i
            if (label != null) last = label
        }
        out
    }

    /** Index into [chapters] of the chapter containing view [i], or -1. */
    fun chapterIndexAt(i: Int): Int = chapters.indexOfLast { it.second <= i }

    /** 0..1 through the whole book (by chapter for reflowable books, by page for fixed ones). */
    fun progressAt(viewIndex: Int): Float {
        // The last page of a fully laid-out book is 100 %, even though its position (the top of
        // that page) is just before the end of the last chapter.
        if (isLastView(viewIndex)) return 1f
        val a = anchorOf(viewIndex) ?: return 0f
        return if (chapterCount > 0) ((a.chapter + a.fraction) / chapterCount).coerceIn(0f, 1f)
        else if (views.size <= 1) 1f else viewIndex.toFloat() / (views.size - 1)
    }
}

/** Builds views for a fixed-layout book (comics, PDF). */
fun paginateFixed(count: Int, isSpread: (Int) -> Boolean, label: (Int) -> String?, cfg: LayoutConfig): List<PageView> {
    val views = ArrayList<PageView>()
    // "First page alone": a blank page before page 1 (a double page is already on its own).
    val blankFirst = cfg.firstAlone && cfg.perView == 2 && count > 0 && !isSpread(0)
    if (cfg.mode.isBook) {
        // One unit per screen. Spreads are split in half, first half (in reading order) on the
        // first screen of a view, so a blank page is inserted if needed to align them.
        val units = ArrayList<PageUnit>()
        if (blankFirst) units += BlankUnit
        for (p in 0 until count) {
            if (isSpread(p)) {
                if (units.size % 2 == 1) units += BlankUnit
                units += FixedUnit(p, if (cfg.rtl) Part.RIGHT else Part.LEFT, label(p))
                units += FixedUnit(p, if (cfg.rtl) Part.LEFT else Part.RIGHT, label(p))
            } else {
                units += FixedUnit(p, Part.WHOLE, label(p))
            }
        }
        if (units.size % 2 == 1) units += BlankUnit
        units.chunked(2).forEach { views += PageView(it) }
    } else if (cfg.perView == 2) {
        // Two pages side by side; a spread is shown whole on its own.
        var p = 0
        if (blankFirst) {
            views += PageView(listOf(BlankUnit, FixedUnit(0, Part.WHOLE, label(0))))
            p = 1
        }
        while (p < count) {
            if (isSpread(p)) {
                views += PageView(listOf(FixedUnit(p, Part.WHOLE, label(p))), wide = true)
                p++
            } else if (p + 1 < count && !isSpread(p + 1)) {
                views += PageView(listOf(FixedUnit(p, Part.WHOLE, label(p)), FixedUnit(p + 1, Part.WHOLE, label(p + 1))))
                p += 2
            } else {
                views += PageView(listOf(FixedUnit(p, Part.WHOLE, label(p)), BlankUnit))
                p++
            }
        }
    } else {
        for (p in 0 until count) views += PageView(listOf(FixedUnit(p, Part.WHOLE, label(p))), wide = isSpread(p))
    }
    if (views.isEmpty()) views += PageView(List(cfg.perView) { BlankUnit })
    return if (cfg.trim) views.map { trimmed(it, cfg.rtl) } else views
}

/** [v] with its pages trimmed, each knowing the one beside it. */
private fun trimmed(v: PageView, rtl: Boolean): PageView = v.copy(
    units = v.units.mapIndexed { k, u ->
        if (u !is FixedUnit) return@mapIndexed u
        val mate = v.units.getOrNull(1 - k) as? FixedUnit
        // (The other half of a double page isn't another page.)
        u.copy(trim = if (mate == null || mate.page == u.page) Trim() else Trim(mate.page, onLeft = k == leftUnitIndex(rtl)))
    },
)

// ---- bookmarks -------------------------------------------------------------------------------

/**
 * The book location of one page (unit), for a bookmark. Reflowable: a point just inside the
 * page. Fixed: the page index; fraction 0.5 marks the right half of a split double-page spread.
 */
fun bookmarkAnchorOf(u: PageUnit): Anchor? = when (u) {
    is SliceUnit -> Anchor(u.chapter, u.fracStart + minOf(0.0001f, (u.fracEnd - u.fracStart) / 2f))
    is FixedUnit -> Anchor(u.page, if (u.part == Part.RIGHT) 0.5f else 0f)
    else -> null
}

/** Does page [u] (in any layout) contain bookmark [a]? */
fun unitHolds(u: PageUnit, a: Anchor): Boolean = when (u) {
    is SliceUnit -> u.chapter == a.chapter && a.fraction >= u.fracStart && (a.fraction < u.fracEnd || u.fracEnd >= 0.9999f)
    is FixedUnit -> u.page == a.chapter && (u.part == Part.WHOLE || (u.part == Part.RIGHT) == (a.fraction >= 0.5f))
    else -> false
}

/** Index (in reading order) of the unit on the physical LEFT of a two-page view. */
fun leftUnitIndex(rtl: Boolean) = if (rtl) 1 else 0

/**
 * "Laying out N%" while [done] of [total] chapters are laid out. Never shows 100: the badge
 * disappears as soon as the last chapter's pages are usable, instead of sitting at 100%.
 */
fun layoutPercent(done: Int, total: Int): Int =
    if (total <= 0) 0 else (100 * done / total).coerceIn(0, 99)

/**
 * Each chapter's pages, built once per layout + page configuration ([key]) instead of rebuilding
 * the whole book every time more chapters are laid out. A chapter is only kept when it is
 * [final]: its running headers can still change while earlier chapters aren't laid out yet.
 */
class ChapterViewCache {
    private var key: Any? = null
    private val map = HashMap<Int, List<PageView>>()

    /** How many chapters were built (not served from the cache), for tests and logs. */
    var builds = 0
        private set

    fun get(key: Any, chapter: Int, final: Boolean, build: () -> List<PageView>): List<PageView> {
        if (key != this.key) {
            map.clear()
            this.key = key
        }
        map[chapter]?.let { return it }
        builds++
        val v = build()
        if (final) map[chapter] = v
        return v
    }

    fun clear() {
        map.clear()
        key = null
    }
}

// ---- what each screen shows, and what to pre-render ---------------------------------------

/**
 * Views to pre-render around [current], in this order: the current view, the NEXT view (in
 * reading order - views are always stored in reading order, also for right-to-left books), the
 * previous view, then two away. Only views that exist.
 */
fun prefetchOrder(current: Int, count: Int): List<Int> =
    intArrayOf(0, 1, -1, 2, -2).map { current + it }.filter { it in 0 until count }

/** Every page of view [i] at the exact size of the slot it is shown in (blank pages skipped). */
fun prefetchRequests(p: Pagination, i: Int): List<Pair<PageUnit, SlotSize>> {
    val v = p.views.getOrNull(i) ?: return emptyList()
    return v.units.mapIndexedNotNull { k, u -> if (u is BlankUnit) null else u to p.slotFor(v, k) }
}

/**
 * The page(s) [screen] shows of view [i], each with the slot size it is rendered at. The reader
 * screens draw exactly this, and [prefetchRequests] covers it (when not [swapped]), so a normal
 * turn never has to decode a page while the reader waits.
 */
fun screenPages(p: Pagination, i: Int, mode: ReadingMode, screen: Screen, swapped: Boolean = false): List<Pair<PageUnit, SlotSize>> {
    val v = p.views.getOrNull(i) ?: return emptyList()
    val rtl = p.config.rtl
    return when {
        // A swapped split spread: both screens show the WHOLE spread at their own size (the big
        // screen full, the small one dimmed by the UI) - the right way up for the screen held
        // normally (landscape), not turned with the book mode: a spread is wide.
        mode.isBook && swapped && isSplitSpread(v) -> {
            val idx = bookUnitIndexFor(screen, mode, rtl)
            val turned = p.slotFor(v, idx)
            listOf((v.units[0] as FixedUnit).copy(part = Part.WHOLE) to SlotSize(turned.h, turned.w))
        }
        mode.isBook -> {
            val idx = bookUnitIndexFor(screen, mode, rtl)
            listOf(v.units.getOrElse(if (swapped) 1 - idx else idx) { BlankUnit } to p.slotFor(v, idx))
        }
        // Single-screen modes have no pages on the other screen.
        mode.isTopOnly != (screen == Screen.TOP) -> emptyList()
        v.wide || v.units.size == 1 -> listOf(v.units[0] to p.slotFor(v, 0))
        else -> v.units.indices.map { k -> v.units[k] to p.slotFor(v, k) }
    }
}

// ---- double-page spreads ------------------------------------------------------------------

/** "Split wide pages" (per book): AUTO decides per page, ALWAYS splits every wide page, NEVER none. */
enum class SplitWide(@StringRes val label: Int) { AUTO(R.string.split_auto), ALWAYS(R.string.split_always), NEVER(R.string.split_never) }

/**
 * Is a page with this width/height [ratio] a double-page spread to split across the screens?
 * AUTO: clearly a double page - at least 1.2 wide per 1 tall AND at least 1.5x as wide as the
 * book's [typical] single page (see [typicalRatio]), so a single page with wide margins or a
 * wide panel, or a book that is landscape throughout, isn't split by mistake.
 */
fun spreadDecision(ratio: Float, typical: Float, mode: SplitWide): Boolean = when (mode) {
    SplitWide.NEVER -> false
    SplitWide.ALWAYS -> ratio >= 1.05f
    SplitWide.AUTO -> ratio >= 1.2f && ratio >= typical * 1.5f
}

/**
 * The shape of a book's single page: the median width/height ratio of its pages. In a book
 * whose pages are at least half wide, its portrait pages (a cover...) show the real page shape: it was
 * scanned as double pages throughout (Shoujo Sect), so its wide pages are spreads to split. A
 * book without any portrait page is landscape (picture books, strip collections): its typical
 * page is wide itself, so its pages stay whole.
 */
fun typicalRatio(ratios: List<Float>): Float {
    if (ratios.isEmpty()) return 0.7f
    val all = median(ratios)
    if (all < 1f) return all
    val portrait = ratios.filter { it < 1f }
    return if (portrait.isEmpty()) all else median(portrait)
}

private fun median(values: List<Float>): Float {
    val s = values.sorted()
    return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2f
}

// ---- endless scroll -------------------------------------------------------------------------

/** One picture in endless scroll: [unit] of view [view], rendered for [slot]. */
data class ScrollItem(val view: Int, val unit: PageUnit, val slot: SlotSize)

/**
 * Every page of [p] once, in reading order, for a scrolling screen [widthPx] wide: a fixed page
 * as wide as the screen and as tall as it is (a split spread's two halves become the whole
 * page), a reflowable page at its own slot. Keys ([PageUnit.key]) are unique.
 */
fun scrollItems(p: Pagination, widthPx: Int): List<ScrollItem> {
    val out = ArrayList<ScrollItem>()
    var lastPage = -1
    p.views.forEachIndexed { vi, v ->
        v.units.forEachIndexed { k, u ->
            when {
                u is BlankUnit -> Unit
                u is FixedUnit -> if (u.page != lastPage) {
                    lastPage = u.page
                    out += ScrollItem(vi, u.forScroll(), SlotSize(widthPx, widthPx * 40))
                }
                else -> out += ScrollItem(vi, u, p.slotFor(v, k))
            }
        }
    }
    return out
}

/**
 * The item to put at the top for view [view]: the first item of the last view at or before it
 * (a view of two pages has two items; a split spread's second half has none of its own), 0 if
 * none.
 */
fun scrollItemFor(items: List<ScrollItem>, view: Int): Int {
    var lo = 0
    var hi = items.size - 1
    var best = 0
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (items[mid].view <= view) {
            best = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    while (best > 0 && items[best - 1].view == items[best].view) best--
    return best
}

/** Items to pre-render around item [current]: it, the next, the previous, then two ahead. */
fun scrollPrefetchOrder(current: Int, count: Int): List<Int> =
    intArrayOf(0, 1, -1, 2).map { current + it }.filter { it in 0 until count }

/**
 * The layout for endless scroll: a reflowable book is laid out as ONE page as wide as the
 * screen (two half-screen columns would be drawn stretched to the full width: blurry, and
 * twice the screen tall). Pages modes and fixed-layout books keep [cfg].
 */
fun LayoutConfig.forScroll(scroll: Boolean, reflowable: Boolean): LayoutConfig =
    if (!scroll || !reflowable || mode.isBook || slots.size == 1) this
    else copy(slots = listOf(wideSlot), slotFontPt = listOf(slotFontPt.max()))

/** A view showing one double-page spread split in two halves (book modes). */
fun isSplitSpread(v: PageView): Boolean {
    val u = v.units
    return u.size == 2 && u.all { it is FixedUnit && it.part != Part.WHOLE } &&
        (u[0] as FixedUnit).page == (u[1] as FixedUnit).page
}
