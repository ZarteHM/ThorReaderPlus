package dev.thorreader.app.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import dev.thorreader.app.R
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class ScrollPreset {
    WHOLE, WIDTH, DOUBLE;

    @Composable
    fun label() = when (this) {
        WHOLE -> stringResource(R.string.zoom_whole_page)
        WIDTH -> stringResource(R.string.zoom_full_width)
        DOUBLE -> "2×"
    }
}

internal fun wholePage(screen: Int, page: Int) = (screen.toFloat() / page.coerceAtLeast(1)).coerceAtMost(1f)

internal fun snapZoom(raw: Float, whole: Float): Float = when {
    raw <= whole || abs(raw - whole) <= minOf(whole * 0.05f, abs(raw - 1f)) -> whole
    abs(raw - 1f) <= 0.05f -> 1f
    else -> raw.coerceAtMost(3f)
}

internal fun zoomOffset(offset: Int, ratio: Float, from: Float, to: Float) =
    ((offset + from) * ratio - to).roundToInt()

/** One screen owns the list. Buttons and the menu use the same choice as touch. */
internal class ScrollZoom(initial: Float) {
    var saved = initial
    var scale by mutableStateOf(if (initial == 0f) 1f else initial)
    var sharp by mutableStateOf(scale.coerceAtLeast(1f))
    var selected by mutableStateOf(when (initial) {
        0f -> ScrollPreset.WHOLE
        1f -> ScrollPreset.WIDTH
        2f -> ScrollPreset.DOUBLE
        else -> null
    })
    var choose: ((ScrollPreset) -> Unit)? = null
    var panByKey: (Int) -> Boolean = { false }
    /** The page already fits at full width: Whole page would change nothing. */
    var wholeIsWidth: () -> Boolean = { false }

    fun cycle() = choose?.invoke(when (selected) {
        ScrollPreset.WIDTH -> if (wholeIsWidth()) ScrollPreset.DOUBLE else ScrollPreset.WHOLE
        ScrollPreset.WHOLE -> ScrollPreset.DOUBLE
        else -> ScrollPreset.WIDTH
    })
}

/** Keep the same point under the fingers. Use the start of the pinch so rounding never adds up. */
internal class ZoomGesture(
    private val zoom: ScrollZoom,
    private val list: LazyListState,
    private val width: Int,
    private val height: Int,
    private val heights: Map<String, Int>,
    private val save: (Float) -> Unit,
) {
    var x by mutableStateOf(0f)
        private set
    var badge by mutableStateOf(0)
    var pinching by mutableStateOf(false)
    private var start = Offset.Zero
    private var startX = 0f
    private var index = 0
    private var offset = 0
    private var scale = 1f
    private var whole = 1f

    fun fullHeight(): Int? = (list.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)?.let(heights::get)

    fun restore(fullHeight: Int) {
        if (pinching || zoom.saved >= 1f) return
        val minimum = wholePage(height, fullHeight)
        val restored = zoom.saved.coerceAtLeast(minimum)
        if (restored != zoom.scale) {
            val offset = zoomOffset(list.firstVisibleItemScrollOffset, restored / zoom.scale, 0f, 0f)
            zoom.scale = restored
            list.requestScrollToItem(list.firstVisibleItemIndex, offset)
        }
    }

    fun wholeIsWidth() = fullHeight()?.let { wholePage(height, it) == 1f } == true

    fun begin(at: Offset) {
        start = at
        startX = x
        index = list.firstVisibleItemIndex
        offset = list.firstVisibleItemScrollOffset
        scale = zoom.scale
        whole = wholePage(height, fullHeight() ?: (width * 1.45f).toInt())
        pinching = true
        // Stop any fling before a second finger can move the anchor.
        if (list.isScrollInProgress) list.requestScrollToItem(index, offset)
    }

    private fun apply(z: Float, at: Offset, preset: ScrollPreset?) {
        val ratio = z / scale
        zoom.scale = z
        zoom.selected = preset
        val centre = width / 2f
        x = bound(at.x - centre - (start.x - centre - startX) * ratio)
        list.requestScrollToItem(index, zoomOffset(offset, ratio, start.y, at.y))
    }

    fun move(factor: Float, at: Offset) {
        val z = snapZoom(scale * factor, whole)
        apply(z, at, when (z) {
            1f -> ScrollPreset.WIDTH
            whole -> ScrollPreset.WHOLE
            2f -> ScrollPreset.DOUBLE
            else -> null
        })
    }

    fun choose(preset: ScrollPreset) {
        begin(Offset(width / 2f, 0f))
        val z = when (preset) {
            ScrollPreset.WHOLE -> whole
            ScrollPreset.WIDTH -> 1f
            ScrollPreset.DOUBLE -> 2f
        }
        apply(z, start, preset)
        finish()
    }

    fun finish() {
        pinching = false
        zoom.sharp = zoom.scale.coerceAtLeast(1f)
        zoom.saved = if (zoom.selected == ScrollPreset.WHOLE) 0f else zoom.scale
        save(zoom.saved)
        badge++
    }

    private fun bound(value: Float): Float {
        val limit = width * (zoom.scale - 1f).coerceAtLeast(0f) / 2f
        return value.coerceIn(-limit, limit)
    }

    fun panByKey(direction: Int): Boolean {
        val old = x
        pan(-direction * width * 0.1f)
        return x != old
    }

    fun pan(dx: Float): Boolean {
        if (zoom.scale <= 1f) return false
        x = bound(x + dx)
        return true
    }
}
