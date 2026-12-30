package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.Pagination
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.ScrollItem
import dev.thorreader.app.engine.Side
import dev.thorreader.app.engine.scrollItemFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/** Scrolled by one button press / tap: most of a screen. */
private const val STEP_SCREENS = 0.85f

/** Fastest key scrolling (held button), in screens per second. */
private const val MAX_KEY_SPEED_SCREENS = 4f

/**
 * Endless scroll: the book's pages one under the other, as wide as the screen (webtoons, long
 * strips, comics, books). A double page split for the book modes is shown whole. The page at
 * the top of the screen is the reading position. Tap the lower half / upper half (or the
 * buttons that turn pages) to scroll by most of a screen; hold to open the menu.
 */
@Composable
fun ScrollReader(session: ReaderSession, p: Pagination, screen: Screen) {
    val app = ThorApp.instance
    val listen = session.listen
    // Behind the pages: the paper of a text, black around pictures.
    val colors = session.colors
    val behind = colors.paper
    // Listening: the bar has its own room under the pages.
    BoxWithConstraints(Modifier.fillMaxSize().background(behind).padding(bottom = if (session.barShown) ListenRoom else 0.dp)) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        // Every page once, in reading order (the same list the session pre-renders).
        val pages = remember(p, widthPx) { session.scrollItemsFor(p, widthPx) }
        val currentPages by rememberUpdatedState(pages)
        val state = rememberLazyListState(initialFirstVisibleItemIndex = scrollItemFor(pages, session.viewIndex))
        val scope = rememberCoroutineScope()
        // Picture heights once known (before that, a page-like guess), so the list doesn't jump.
        // (Kept across re-layouts: a page keeps its key, so its height stays known.)
        val heights = remember(widthPx) { mutableStateMapOf<String, Int>() }

        // Keep full-width heights. Every item, including one still loading, scales from that size.
        val zoom = session.scrollZoom
        val gesture = remember(state, widthPx, heightPx) {
            ZoomGesture(zoom, state, widthPx, heightPx, heights) {
                if (session.stream == null) app.settings.updateScrollZoom(session.book.id, it)
            }
        }
        val picture = !session.reflowable
        val shownWidth = if (picture) (widthPx * zoom.scale).roundToInt().coerceAtLeast(1) else widthPx
        val sharp = if (picture) zoom.sharp else 1f
        if (picture) {
            DisposableEffect(gesture) {
                zoom.choose = gesture::choose
                zoom.panByKey = gesture::panByKey
                zoom.wholeIsWidth = gesture::wholeIsWidth
                onDispose {
                    zoom.choose = null
                    zoom.panByKey = { false }
                    zoom.wholeIsWidth = { false }
                }
            }
            LaunchedEffect(gesture) {
                val h = snapshotFlow { gesture.fullHeight() }.first { it != null } ?: return@LaunchedEffect
                gesture.restore(h)
            }
        }

        // Pre-rendering follows this screen's sizes while it is shown.
        DisposableEffect(widthPx) {
            session.scrollShown(widthPx)
            onDispose { session.scrollShown(0) }
        }
        // The buttons and taps that turn pages scroll instead; held, they scroll smoothly on.
        val keys = remember(state) { KeyScroller(state, scope) }
        val byHand = remember { booleanArrayOf(false) }
        DisposableEffect(keys, heightPx) {
            session.scrollHook = { delta ->
                byHand[0] = true
                keys.add(delta * heightPx * STEP_SCREENS, heightPx.toFloat())
            }
            onDispose { session.scrollHook = null }
        }
        // The last position the list itself reported (scrolling), so it isn't "jumped" to again.
        val fromScrolling = remember { intArrayOf(-1) }
        // Where the reader is: the page at the top. A new list (another layout, more chapters
        // laid out) first puts the session's position at the top - the list's old item number
        // means nothing in the new list - and only then follows the list again, so a stale
        // number is never saved as the position.
        LaunchedEffect(state, pages) {
            withFrameNanos { } // the list has been laid out with the new items
            showPosition(state, pages, session.viewIndex)
            snapshotFlow { state.firstVisibleItemIndex }.distinctUntilChanged().collect { i ->
                val top = pages.getOrNull(i) ?: return@collect
                // (A view without a picture of its own - a split spread's second half - counts
                // as shown by the picture before it: not a move.)
                if (top.view != pages.getOrNull(scrollItemFor(pages, session.viewIndex))?.view) {
                    session.scrolledTo(top.view)
                    fromScrolling[0] = session.viewIndex
                }
            }
        }
        // A jump from elsewhere (scrubber, Go to page, bookmark): scroll there. (Not a move that
        // came from scrolling itself: during a fling it would pull the list back.)
        LaunchedEffect(session.viewIndex) {
            if (session.viewIndex == fromScrolling[0]) return@LaunchedEffect
            withFrameNanos { } // a new list arriving with it has been laid out first
            showPosition(state, currentPages, session.viewIndex)
        }
        // The end of the book in full view after scrolling forward (the last page may be
        // shorter than the screen and never reach the top): finished.
        LaunchedEffect(state) {
            snapshotFlow { state.layoutInfo.totalItemsCount > 0 && !state.canScrollForward && state.lastScrolledForward }
                .distinctUntilChanged()
                .collect { atEnd -> if (atEnd) session.scrolledToEnd() }
        }

        // For what comes after the book: is the list at its end, and when did it last come to rest there?
        DisposableEffect(session) { onDispose { session.scrollAtBottom = false } }
        LaunchedEffect(state) {
            snapshotFlow { state.layoutInfo.totalItemsCount > 0 && !state.canScrollForward }.collect { session.scrollAtBottom = it }
        }
        LaunchedEffect(state) {
            var could = false
            snapshotFlow { state.isScrollInProgress }.collect { moving ->
                if (moving) could = state.canScrollForward else if (could) session.next.pastEnd.turned()
            }
        }

        if (session.reflowable) ShowLink(session, p, pages, state, heightPx)
        if (session.find.on) ShowFound(session, p, pages, state, heightPx)
        if (listen.on) FollowListening(session, p, pages, state, heightPx, byHand)

        val density = LocalDensity.current
        val currentP by rememberUpdatedState(p)
        val words = session.words
        val place = remember { mutableStateOf<LayoutCoordinates?>(null) }

        /** The page at [o] of the list, where [o] is on its picture, and how big a pixel is there. */
        fun pictureAt(o: Offset, width: Int): Triple<ScrollItem, Offset, Float>? {
            val item = state.layoutInfo.visibleItemsInfo.firstOrNull { o.y >= it.offset && o.y < it.offset + it.size } ?: return null
            val page = currentPages.getOrNull(item.index) ?: return null
            val bmp = session.cached(currentP, page.unit, page.slot, 1f)?.bitmap ?: return null
            val shownW = min(width, bmp.width)
            val k = bmp.width.toFloat() / shownW
            return Triple(page, Offset((o.x - (width - shownW) / 2f) * k, (o.y - item.offset) * k), k)
        }
        if (session.reflowable) {
            DisposableEffect(state) {
                session.scrollTextPlace = {
                    val top = state.layoutInfo.visibleItemsInfo.firstOrNull()
                    val slice = top?.let { currentPages.getOrNull(it.index)?.unit as? SliceUnit }
                    if (top == null || slice == null) null else {
                        val fraction = (-top.offset.toFloat() / top.size.coerceAtLeast(1)).coerceIn(0f, 0.999f)
                        Anchor(slice.chapter, slice.fracStart + fraction * (slice.fracEnd - slice.fracStart))
                    }
                }
                onDispose { session.scrollTextPlace = null }
            }
            ShowWords(session, p, pages, state, heightPx)
            DisposableEffect(state, screen) {
                val key = Any()
                words.shows(key, screen) {
                    val at = place.value ?: return@shows emptyList()
                    state.layoutInfo.visibleItemsInfo.mapNotNull { i ->
                        val page = currentPages.getOrNull(i.index) ?: return@mapNotNull null
                        val bmp = session.cached(currentP, page.unit, page.slot, 1f)?.bitmap ?: return@mapNotNull null
                        val w = min(at.size.width, bmp.width)
                        val left = (at.size.width - w) / 2f
                        val shown = Rect(left, i.offset.toFloat(), left + w, i.offset + bmp.height * (w.toFloat() / bmp.width))
                        WordReader.Area(page.unit, at, shown, Size(bmp.width.toFloat(), bmp.height.toFloat()))
                    }
                }
                onDispose { words.gone(key) }
            }
        }
        val menuMs = app.settings.menuHoldMs
        val holds = if (!session.reflowable) Modifier else Modifier.onGloballyPositioned { place.value = it }.holdsWords(
            menuMs,
            lights = { o -> pictureAt(o, place.value?.size?.width ?: widthPx)?.let { (page, at, k) -> words.held(page.unit, currentP, at, WordSlop.value * density.density * k) } == true },
            drags = { o -> place.value?.let { words.dragTo(screen, it, o) } },
            done = words::released,
            menu = {
                words.close()
                app.menuScreen = screen
            },
        )
        val gestures = if (picture && session.canPinch()) {
            DisposableEffect(gesture) {
                onDispose { if (gesture.pinching) gesture.finish() }
            }
            Modifier.readerPinch(gesture, gesture::begin, gesture::move, gesture::finish, gesture::pan)
        } else Modifier
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize().then(gestures).swipesPastEnd(session, state).pointerInput(listen) {
                detectTapGestures(
                    onTap = { o ->
                        val on = if (session.reflowable) pictureAt(o, size.width) else null
                        if (on != null) {
                            val (page, at, k) = on
                            if (session.links.touched(page.unit, currentP, at, LinkSlop.toPx() * k, screen)) return@detectTapGestures
                            val edge = WordEdge.toPx()
                            if (o.x > edge && o.x < size.width - edge && words.touched(page.unit, currentP, at)) return@detectTapGestures
                            // A sentence is chosen: the pages scroll with a finger or the buttons.
                            if (listen.on) listen.touched(page.unit, currentP, at, ListenSlop.toPx() * k)
                        }
                        if (listen.on) listen.barTouched() else if (o.y > size.height / 2f) session.forward() else session.back()
                    },
                    // (Books: see holdsWords.)
                    onLongPress = if (session.reflowable) null else { _ -> app.menuScreen = screen },
                )
            }.then(holds), // (inside: the taps above take the touch as soon as they see it)
        ) {
            // Keys are the pages themselves (not their place in the list), so pages added before
            // the one on screen (earlier chapters laid out) don't move what is shown.
            items(pages, key = { it.unit.key }) { it ->
                val here = session.here(it.unit)
                val bmp by produceState<ImageBitmap?>(null, it, here, sharp) {
                    val b = (session.render(p, it.unit, it.slot, sharp)
                        ?: if (sharp > 1f) session.render(p, it.unit, it.slot, 1f) else null)?.bitmap
                    // The page at the top cut another way is taller or shorter: the same line of it stays there.
                    val old = heights[it.unit.key]
                    if (value != null && b != null && old != null && it.unit is FixedUnit) {
                        val new = (widthPx.toFloat() * b.height / b.width.coerceAtLeast(1)).toInt()
                        val off = state.firstVisibleItemScrollOffset
                        if (new != old && off > 0 && state.layoutInfo.visibleItemsInfo.firstOrNull()?.key == it.unit.key) {
                            state.requestScrollToItem(state.firstVisibleItemIndex, (off.toFloat() * new / old).toInt())
                        }
                    }
                    value = b?.asImageBitmap()
                }
                val b = bmp
                // A picture follows the zoom. A text page is drawn at its own size (never
                // stretched: it would be blurry), centred.
                val stretch = it.unit is FixedUnit
                val shownW = if (b == null || stretch) shownWidth else min(widthPx, b.width)
                if (b != null) {
                    val base = if (stretch) widthPx else shownW
                    heights[it.unit.key] = (base.toFloat() * b.height / b.width.coerceAtLeast(1)).toInt().coerceAtLeast(1)
                }
                val fullHeight = heights[it.unit.key] ?: (widthPx * 1.45f).toInt()
                val hPx = (fullHeight * (shownWidth.toFloat() / widthPx)).roundToInt().coerceAtLeast(1)
                Box(Modifier.fillMaxWidth().height(with(density) { hPx.toDp() }), contentAlignment = Alignment.Center) {
                    if (b != null) {
                        Image(
                            b, null,
                            contentScale = ContentScale.FillWidth,
                            colorFilter = colors.filter,
                            modifier = Modifier.offset { IntOffset(gesture.x.roundToInt(), 0) }.requiredWidth(with(density) { shownW.toDp() }).drawWithContent {
                                drawContent()
                                if (colors.tinted) drawRect(colors.tint, blendMode = BlendMode.Modulate)
                                val picture = Size(b.width.toFloat(), b.height.toFloat())
                                if (session.reflowable) drawHighlights(words, it.unit, p, app.settings.theme, picture, Rect(Offset.Zero, size))
                                if (listen.on) drawListenLines(
                                    listen, it.unit, p, app.settings.theme, Size(b.width.toFloat(), b.height.toFloat()), Rect(Offset.Zero, size),
                                )
                                if (session.find.on) drawFoundLines(
                                    session.find, it.unit, p, app.settings.theme, Size(b.width.toFloat(), b.height.toFloat()), Rect(Offset.Zero, size),
                                )
                                if (session.reflowable) {
                                    drawLinkOutline(session.links, it.unit, p, app.settings.theme, picture, Rect(Offset.Zero, size))
                                    drawChosenWords(words, it.unit, p, app.settings.theme, picture, Rect(Offset.Zero, size))
                                }
                            },
                        )
                    } else if (!here && it.unit is FixedUnit) {
                        // (In the first screen of its place: a page can be much taller than the screen.)
                        val tall = with(density) { min(hPx, heightPx).toDp() }
                        session.stream?.let { s -> StreamCell(s.pages, it.unit.page, Modifier.align(Alignment.TopCenter).height(tall)) }
                    } else {
                        Text("…", color = Ink.Disabled, fontSize = 20.sp)
                    }
                }
            }
        }
        if (picture) {
            LaunchedEffect(gesture.badge) {
                if (gesture.badge != 0) {
                    kotlinx.coroutines.delay(1000)
                    gesture.badge = 0
                }
            }
            if (gesture.pinching || gesture.badge != 0) {
                val label = when (zoom.selected) {
                    ScrollPreset.WIDTH -> ScrollPreset.WIDTH.label()
                    ScrollPreset.WHOLE -> ScrollPreset.WHOLE.label()
                    else -> "${(zoom.scale * 100).roundToInt()} %"
                }
                HouseBadge(label, Modifier.align(Alignment.Center))
            }
        }
        // Trying to scroll past the first / last page: the usual edge shadow.
        EdgeShadow(session, setOf(Side.LEFT, Side.RIGHT))
    }
    ListenBarOverlay(session, null, screen)
}

/**
 * A finger that stays on the pages of a book: held a moment on a word, it [lights] up; then [drags] extends the choice, lifting
 * the finger is [done], and staying there opens the [menu]. Off a word the menu opens at once. Before that nothing is taken.
 */
private fun Modifier.holdsWords(menuMs: Int, lights: (Offset) -> Boolean, drags: (Offset) -> Unit, done: () -> Unit, menu: () -> Unit): Modifier = composed {
    val nowLights by rememberUpdatedState(lights)
    val nowDrags by rememberUpdatedState(drags)
    val nowDone by rememberUpdatedState(done)
    val nowMenu by rememberUpdatedState(menu)
    pointerInput(menuMs) {
        val wordMs = WordPick.holdMs(menuMs)
        awaitEachGesture {
            val down = awaitFirstDown() // (not the touch that stops the list)
            val slop = viewConfiguration.touchSlop
            /** Until the finger moves or is lifted (true), or [ms] have passed. */
            suspend fun AwaitPointerEventScope.leaves(ms: Long): Boolean = withTimeoutOrNull(ms) {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.changes.any { it.isConsumed } || e.changes.size > 1 || e.changes.none { it.pressed } || (e.changes[0].position - down.position).getDistance() > slop) break
                }
                true
            } == true
            if (leaves(wordMs)) return@awaitEachGesture
            var lit = nowLights(down.position)
            if (!lit) nowMenu()
            // From here on the list gets nothing: it neither scrolls nor takes this for a tap.
            var moved = false
            val opensAt = down.uptimeMillis + menuMs
            var now = down.uptimeMillis + wordMs
            while (true) {
                val waits = lit && !moved
                val e = if (waits) withTimeoutOrNull((opensAt - now).coerceAtLeast(1)) { awaitPointerEvent(PointerEventPass.Initial) } else awaitPointerEvent(PointerEventPass.Initial)
                if (e == null) {
                    lit = false
                    nowMenu()
                    continue
                }
                if (e.changes.any { it.isConsumed }) return@awaitEachGesture
                val c = e.changes.firstOrNull { it.id == down.id } ?: e.changes.first()
                now = c.uptimeMillis
                e.changes.forEach { it.consume() }
                if (e.changes.none { it.pressed }) break
                if ((c.position - down.position).getDistance() > slop) moved = true
                if (lit && moved) nowDrags(c.position)
            }
            if (lit) nowDone()
        }
    }
}

/** How far a swipe goes, at least, to mean "go on" at the end of the list. */
private val PastEndSwipe = 48.dp

/** Watches for a new swipe up while the list is at its end already (the end of a fling doesn't count). Takes nothing from the list. */
private fun Modifier.swipesPastEnd(session: ReaderSession, state: LazyListState): Modifier = pointerInput(session, state) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var counts = !state.canScrollForward && !state.isScrollInProgress
        var by = Offset.Zero
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.changes.size > 1) counts = false
            e.changes.firstOrNull { it.id == down.id }?.let { by = it.position - down.position }
            if (e.changes.none { it.pressed }) break
        }
        if (counts && -by.y >= PastEndSwipe.toPx() && -by.y > abs(by.x) && !state.canScrollForward) session.scrolledPast(down.uptimeMillis)
    }
}

/**
 * Listening: the sentence being read is kept in view, a third down the screen when it has to be
 * scrolled to. Scrolling by hand ([byHand]) stops that until the sentence is in view again.
 */
@Composable
private fun FollowListening(session: ReaderSession, p: Pagination, pages: List<ScrollItem>, state: LazyListState, heightPx: Int, byHand: BooleanArray) {
    val listen = session.listen
    val now by rememberUpdatedState(p to pages)

    /** The page with the start of the sentence, and where on it (top, bottom); null: not laid out. */
    fun place(): Triple<Int, Float, Float>? {
        val (pagination, items) = now
        items.forEachIndexed { i, item -> listen.linesOn(item.unit, pagination).firstOrNull()?.let { return Triple(i, it.top, it.bottom) } }
        return null
    }

    fun visible(at: Triple<Int, Float, Float>): Boolean {
        val item = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at.first } ?: return false
        return item.offset + at.second >= 0 && item.offset + at.third <= heightPx
    }
    LaunchedEffect(listen.current, listen.scrollTo, pages) {
        val at = place() ?: return@LaunchedEffect
        if (visible(at)) listen.scrolledByHand(true)
        else if (listen.following) state.animateScrollToItem(at.first, (at.second - heightPx / 3f).toInt())
    }
    LaunchedEffect(state) {
        state.interactionSource.interactions.collect {
            if (it is androidx.compose.foundation.interaction.DragInteraction.Start) {
                byHand[0] = true
                listen.scrolledByHand(false)
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { moving ->
            if (moving || !byHand[0]) return@collect
            byHand[0] = false
            place()?.let { listen.scrolledByHand(visible(it)) }
        }
    }
}

/** A place found is scrolled into view when it is chosen, wherever it is on its page. */
@Composable
private fun ShowFound(session: ReaderSession, p: Pagination, pages: List<ScrollItem>, state: LazyListState, heightPx: Int) {
    val find = session.find
    LaunchedEffect(find.arrivals, pages) {
        if (find.arrivals == 0) return@LaunchedEffect
        // (After the pages went to the start of its page.)
        repeat(2) { withFrameNanos {} }
        val at = pages.indices.firstOrNull { find.linesOn(pages[it].unit, p).first.isNotEmpty() } ?: return@LaunchedEffect
        val line = find.linesOn(pages[at].unit, p).first.first()
        val item = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (item == null || item.offset + line.top < 0 || item.offset + line.bottom > heightPx) {
            state.animateScrollToItem(at, (line.top - heightPx / 3f).toInt())
        }
    }
}

/** Tells the links which pages show, and scrolls to the one chosen if it is out of sight. */
@Composable
private fun ShowLink(session: ReaderSession, p: Pagination, pages: List<ScrollItem>, state: LazyListState, heightPx: Int) {
    val links = session.links
    val now by rememberUpdatedState(pages)
    DisposableEffect(state, heightPx) {
        val mine = {
            state.layoutInfo.visibleItemsInfo.mapNotNull { i ->
                now.getOrNull(i.index)?.let { BookLinkReader.Seen(it.unit, i.offset / heightPx.toFloat(), i.size / heightPx.toFloat()) }
            }
        }
        links.seen = mine
        onDispose { if (links.seen === mine) links.seen = null }
    }
    val chosen = links.chosen
    LaunchedEffect(chosen) {
        if (chosen == null) return@LaunchedEffect
        val at = pages.indices.firstOrNull { links.outlinesOn(pages[it].unit, p).isNotEmpty() } ?: return@LaunchedEffect
        val lines = links.outlinesOn(pages[at].unit, p)
        val item = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (item == null || item.offset + lines.first().top < 0 || item.offset + lines.last().bottom > heightPx) {
            state.animateScrollToItem(at, (lines.first().top - heightPx / 4f).toInt())
            links.shown()
        }
    }
}

/** Scrolls to the word the d-pad is on, if it is out of sight. */
@Composable
private fun ShowWords(session: ReaderSession, p: Pagination, pages: List<ScrollItem>, state: LazyListState, heightPx: Int) {
    val words = session.words
    val pick = words.pick
    LaunchedEffect(pick) {
        if (pick == null || !words.byPad) return@LaunchedEffect
        val at = pages.indices.firstOrNull { words.endOn(pages[it].unit, p) != null } ?: return@LaunchedEffect
        val word = words.endOn(pages[at].unit, p) ?: return@LaunchedEffect
        val item = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }
        if (item == null || item.offset + word.top < 0 || item.offset + word.bottom > heightPx) state.animateScrollToItem(at, (word.top - heightPx / 3f).toInt())
    }
}

/**
 * Put view [view] at the top, unless the page at the top already is it (it may be scrolled
 * partly out of sight: the reader's own place within a long page is kept).
 */
private suspend fun showPosition(state: LazyListState, pages: List<ScrollItem>, view: Int) {
    val want = scrollItemFor(pages, view)
    val top = state.firstVisibleItemIndex
    if (top == want || pages.getOrNull(top)?.view == pages.getOrNull(want)?.view) return
    state.scrollToItem(want)
}

/**
 * Scrolling by buttons: each press adds most of a screen to the distance still to go, and one
 * running animation eases toward it. A held button (presses repeating) scrolls on smoothly,
 * capped in speed, instead of restarting an animation each time. Nothing runs once it is there.
 */
private class KeyScroller(private val state: LazyListState, private val scope: CoroutineScope) {
    private var remaining = 0f
    private var job: Job? = null

    /** Scroll [px] more (+ = down). False if the list can't move that way at all. */
    fun add(px: Float, screenPx: Float): Boolean {
        val can = if (px > 0) state.canScrollForward else state.canScrollBackward
        if (!can) return false
        if (remaining != 0f && (remaining > 0f) != (px > 0f)) remaining = 0f // turned around
        // At most two screens ahead, so letting go of a held button stops soon.
        remaining = (remaining + px).coerceIn(-2 * screenPx, 2 * screenPx)
        if (job?.isActive != true) {
            job = scope.launch {
                try {
                    state.scroll {
                        var last = withFrameNanos { t -> t }
                        while (abs(remaining) > 0.5f) {
                            val now = withFrameNanos { t -> t }
                            val dt = ((now - last) / 1e9f).coerceIn(0.001f, 0.05f)
                            last = now
                            val cap = MAX_KEY_SPEED_SCREENS * screenPx * dt
                            var d = (remaining * (1f - exp(-dt / 0.09f))).coerceIn(-cap, cap)
                            if (abs(d) < 2f) d = remaining.coerceIn(-2f, 2f)
                            val used = scrollBy(d)
                            remaining -= d
                            if (abs(used) < abs(d) - 0.5f) break // reached the end of the list
                        }
                    }
                } finally {
                    remaining = 0f // done, or a finger took over
                }
            }
        }
        return true
    }
}
