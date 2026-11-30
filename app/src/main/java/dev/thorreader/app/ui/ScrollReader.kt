package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.Part
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlotSize
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** One picture in the scroll: [unit] of view [view], rendered for [slot]. */
private data class ScrollItem(val view: Int, val unit: PageUnit, val slot: SlotSize)

/**
 * Endless scroll: the book's pages one under the other, as wide as the screen (webtoons, long
 * strips, comics, books). A double page split for the book modes is shown whole. The page at
 * the top of the screen is the reading position. Tap the lower half / upper half (or the
 * buttons that turn pages) to scroll by most of a screen; hold to open the menu.
 */
@Composable
fun ScrollReader(session: ReaderSession, p: Pagination, screen: Screen) {
    val app = ThorApp.instance
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        // Every page once, in reading order (a split spread's two halves become the whole page).
        val items = remember(p, widthPx) {
            val out = ArrayList<ScrollItem>()
            var lastPage = -1
            p.views.forEachIndexed { vi, v ->
                v.units.forEachIndexed { k, u ->
                    when {
                        u is BlankUnit -> Unit
                        u is FixedUnit -> if (u.page != lastPage) {
                            lastPage = u.page
                            // As wide as the screen, as tall as the page is (a long strip too).
                            out += ScrollItem(vi, FixedUnit(u.page, Part.WHOLE, u.label), SlotSize(widthPx, widthPx * 40))
                        }
                        else -> out += ScrollItem(vi, u, p.slotFor(v, k))
                    }
                }
            }
            out
        }
        val first = remember(items) { items.indexOfFirst { it.view >= session.viewIndex }.coerceAtLeast(0) }
        val state = rememberLazyListState(initialFirstVisibleItemIndex = first)
        val scope = rememberCoroutineScope()
        // Picture heights once known (before that, a page-like guess), so the list doesn't jump.
        val heights = remember(p, widthPx) { mutableStateMapOf<Int, Int>() }

        // The buttons and taps that turn pages scroll instead.
        DisposableEffect(state) {
            session.scrollHook = { delta -> scope.launch { state.animateScrollBy(delta * heightPx * 0.85f) } }
            onDispose { session.scrollHook = null }
        }
        // Where the reader is: the page at the top.
        LaunchedEffect(state, items) {
            snapshotFlow { state.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
                items.getOrNull(i)?.let { session.scrolledTo(it.view) }
            }
        }
        // A jump from elsewhere (scrubber, Go to page, bookmark): scroll there.
        LaunchedEffect(session.viewIndex) {
            val shown = items.getOrNull(state.firstVisibleItemIndex)?.view
            if (shown != null && shown != session.viewIndex) {
                val i = items.indexOfFirst { it.view >= session.viewIndex }
                if (i >= 0) state.scrollToItem(i)
            }
        }

        val density = LocalDensity.current
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().pointerInput(heightPx) {
                detectTapGestures(
                    onTap = { o ->
                        val dir = if (o.y > size.height / 2f) 1 else -1
                        scope.launch { state.animateScrollBy(dir * heightPx * 0.85f) }
                    },
                    onLongPress = { app.menuScreen = screen },
                )
            },
        ) {
            itemsIndexed(items, key = { i, it -> "$i:${it.unit.key}" }) { i, it ->
                val bmp by produceState<ImageBitmap?>(null, it) {
                    value = session.render(p, it.unit, it.slot, 1f)?.bitmap?.asImageBitmap()
                }
                val b = bmp
                if (b != null) heights[i] = (widthPx.toFloat() * b.height / b.width.coerceAtLeast(1)).toInt()
                val hPx = heights[i] ?: (widthPx * 1.45f).toInt()
                Box(Modifier.fillMaxWidth().height(with(density) { hPx.toDp() }), contentAlignment = Alignment.Center) {
                    if (b != null) {
                        Image(b, null, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
                    } else {
                        Text("…", color = Color(0xFF666666), fontSize = 20.sp)
                    }
                }
            }
        }
    }
}
