package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.read
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---- cover thumbnails ---------------------------------------------------------------------------

/**
 * Screen-sized cover thumbnails for the grid: decoded once at about the cell size (not the full
 * cover), kept in a small memory cache (~16 MB), and only for covers that are on screen.
 */
object CoverThumbs {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    /** [heightPx] over 0: the cover fills a cell of that size (cropped). */
    private fun key(path: String, widthPx: Int, heightPx: Int) = if (heightPx > 0) "$path@${widthPx}x$heightPx" else "$path@$widthPx"

    fun cached(path: String, widthPx: Int, heightPx: Int = 0): Bitmap? = cache.get(key(path, widthPx, heightPx))

    /** Memory is short: keep only the most recently shown half. */
    fun trim() = cache.trimToSize(cache.size() / 2)

    suspend fun load(path: String, widthPx: Int, heightPx: Int = 0): Bitmap? = cached(path, widthPx, heightPx) ?: withContext(Dispatchers.IO) {
        runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            if (dev.thorreader.app.io.SafeImages.sampleFor(o.outWidth, o.outHeight, widthPx) == null) return@runCatching null // broken / image bomb
            var sample = 1
            while (o.outWidth / (sample * 2) >= widthPx && (heightPx == 0 || o.outHeight / (sample * 2) >= heightPx)) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { if (heightPx > 0) fitted(it, widthPx, heightPx) else it }
        }.getOrNull()?.also { cache.put(key(path, widthPx, heightPx), it) }
    }

    /** Sampling only halves: bring [b] down to just what a [w] x [h] cell needs, so more covers stay in memory. */
    private fun fitted(b: Bitmap, w: Int, h: Int): Bitmap {
        val k = maxOf(w.toFloat() / b.width, h.toFloat() / b.height)
        if (k > 0.8f) return b
        return Bitmap.createScaledBitmap(b, (b.width * k).roundToInt().coerceAtLeast(1), (b.height * k).roundToInt().coerceAtLeast(1), true)
            .also { if (it !== b) b.recycle() }
    }
}

// ---- shared by the three views ---------------------------------------------------------------------

/**
 * What every book or series of the library does: a tap = [open], A = [press] (the same if not given), X or holding = [options], the
 * background takes its colours while it has the focus, and the gamepad can come back to it.
 */
internal fun Modifier.shelfItem(
    item: ShelfItem, source: MutableInteractionSource, onFocus: (Boolean) -> Unit, options: (() -> Unit)?, press: (() -> Unit)? = null, open: () -> Unit,
): Modifier = shelfItem(item.key, Modifier.ambientFocus(item.cover, item.now), source, onFocus, options, press, open)

/** The same for what isn't a book of the library: [key] is its place, [follow] what its focus changes elsewhere. */
internal fun Modifier.shelfItem(
    key: String, follow: Modifier, source: MutableInteractionSource, onFocus: (Boolean) -> Unit, options: (() -> Unit)?,
    press: (() -> Unit)? = null, open: () -> Unit,
): Modifier = composed {
    val places = LocalLibraryFocus.current
    fun go(what: () -> Unit) {
        places?.mark(key)
        what()
    }
    this
        .libraryPlace(key)
        .onFocusChanged { onFocus(it.isFocused) }
        .then(follow)
        .onKeyEvent {
            when {
                it.key == Key.ButtonA && it.type == KeyEventType.KeyUp -> { go(press ?: open); true }
                it.key == Key.ButtonX && it.type == KeyEventType.KeyUp && options != null -> { options(); true }
                it.key == Key.ButtonA || it.key == Key.ButtonX -> true
                else -> false
            }
        }
        .clickOrHold(source, options) { go(open) }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.clickOrHold(source: MutableInteractionSource, hold: (() -> Unit)?, click: () -> Unit): Modifier =
    combinedClickable(interactionSource = source, indication = null, onClick = click, onLongClick = hold)

/** Tap / A on [item] in the cover flow and the grid: Inspect the book, or open the series' collection. */
internal fun inspectItem(item: ShelfItem) {
    val app = ThorApp.instance
    if (item.followed?.single == true) readSingle(item.followed)
    else if (item.series != null) app.collection = item.series else app.startInspect(item.cover)
}

/** A single book of a catalog is read at once: it has no 3D one. */
internal fun readSingle(e: FollowedEntry) {
    e.action(::reachOf)?.takeIf { it.enabled }?.let { ThorApp.instance.readLine(it.line, e.book.id) }
}

/** The menu of a book or a series, beside what this is placed in. */
@Composable
internal fun ItemMenu(item: ShelfItem, open: Boolean, close: () -> Unit) {
    if (!open) return
    MenuPopup(besideAnchor(), onDismiss = close) {
        if (item.followed != null) FollowedPopup(item.followed, close)
        else if (item.series != null) SeriesPopup(item.series, close)
        else BookPopup(item.cover, item.collection, ThorApp.instance.settings.modeFor(item.cover), close)
    }
}

/** Where the open / close animations lift the cover of [books] from and land it: this, on screen. */
internal fun Modifier.coverPlace(books: List<Book>): Modifier = composed {
    val app = ThorApp.instance
    // One rectangle for the whole series, moved as it scrolls (a series can have hundreds of chapters).
    val place = remember(books) { CoverPlace() }
    onGloballyPositioned { c ->
        val r = c.boundsInWindow()
        place.rect.set(r.left, r.top, r.right, r.bottom)
        if (!place.known) {
            place.known = true
            books.forEach { app.coverBounds[it.id] = place.rect }
        }
    }
}

private class CoverPlace {
    val rect = android.graphics.RectF()
    var known = false
}

/** The mode a book opens in, on a small dark disc (Settings → Library → Mode icons on grid covers). */
@Composable
internal fun ModeDisc(book: Book, modifier: Modifier = Modifier) {
    val settings = ThorApp.instance.settings
    if (!settings.gridModeIcons) return
    val mode = settings.modeFor(book)
    val says = stringResource(R.string.opens_in_mode, mode.number, stringResource(mode.title))
    Box(
        modifier
            .size(22.dp)
            .background(HouseStyle.Background, CircleShape)
            .border(1.dp, Glass.Hairline, CircleShape)
            .semantics { contentDescription = says },
        contentAlignment = Alignment.Center,
    ) { ModeIcon(mode, selected = false, Modifier.size(14.dp, 11.dp)) }
}

/**
 * Around a list, a grid or a cover flow: what gets the gamepad's focus is scrolled in with [before]
 * and [after] free around it, so its ring is never cut; [centred] puts it in the middle. While [still],
 * nothing is scrolled.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun KeepRingInView(before: Dp, after: Dp, centred: Boolean = false, still: () -> Boolean = { false }, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val held by rememberUpdatedState(still)
    val spec = remember(density, before, after, centred) {
        val b = with(density) { before.toPx() }
        val a = with(density) { after.toPx() }
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                if (held()) 0f else if (centred) FocusScroll.centre(offset, size, containerSize) else FocusScroll.distance(offset, size, containerSize, b, a)
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

// ---- the grid -------------------------------------------------------------------------------------

private val CoverShape = RoundedCornerShape(Radius.Cover)

/**
 * The library as a grid of covers, all 2:3 (cropped, from the top), with the title and the progress
 * under each. Tap = Inspect; hold or X = the book's popup. A series with 2+ books is one stack (it
 * opens the series' collection); inside a Series group the books are shown one by one.
 */
@Composable
internal fun BookGrid(items: List<ShelfItem>, frame: LibraryFrame, modifier: Modifier = Modifier) {
    val state = rememberLazyGridState()
    val cellPx = with(LocalDensity.current) { frame.coverWidth.dp.roundToPx() }
    ShelfArrival(items, recent = true) { i ->
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == i }
        val shown = item != null && item.offset.y >= info.viewportStartOffset && item.offset.y + item.size.height <= info.viewportEndOffset
        if (!shown) state.scrollToItem(i)
    }
    KeepRingInView(before = 14.dp, after = 14.dp) {
        FillGrid(
            frame.columns, modifier, state,
            padding = PaddingValues(start = frame.margin.dp, end = frame.margin.dp, top = 14.dp, bottom = ListBottomPadding),
            acrossGap = LibraryFrame.GAP.dp, downGap = 20.dp,
        ) {
            items(items, key = { it.key }, contentType = { it.series != null }) { GridCell(it, cellPx) }
        }
    }
}

/**
 * A cover of the grid. [label]: the line under it. [lifts]: the open / close animations start and land
 * here. [marked]: an edge in the accent. [menu]: X or holding it opens its popup, and with [more]
 * a small "⋯" on the cover too. [title]: a line under the label (null: none). [press]: A, if it isn't [open].
 */
@Composable
internal fun GridCell(
    item: ShelfItem, cellPx: Int, modifier: Modifier = Modifier, label: String = item.title, lifts: Boolean = true,
    marked: Boolean = false, menu: Boolean = true, more: Boolean = false,
    title: String? = null, press: (() -> Unit)? = null, open: () -> Unit = { inspectItem(item) },
) {
    var menuOpen by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Column(
        modifier
            .fillMaxWidth()
            .shelfItem(item, source, { focused = it }, options = if (menu) ({ menuOpen = true }) else null, press, open),
    ) {
        // The whole cover (or stack) grows; the ring is on the front one.
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).auroraFocus(focused, CoverShape, FocusRing.None, scale = true)) {
            // A stack: the back covers peek out up and to the right, the first volume / chapter in front.
            val e = item.followed
            val away = e?.away(::reachOf) == true
            if (e != null) KeepCover(e)
            val stack = if (item.series == null) 1 else minOf(e?.view?.lines?.size?.coerceAtLeast(1) ?: item.books.size, 3)
            for (depth in stack - 1 downTo 0) {
                val out = (depth * 6).dp
                val room = ((stack - 1 - depth) * 6).dp
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = out, bottom = out, end = room, top = room)
                        .then(if (depth == 0) (if (lifts) Modifier.coverPlace(item.books) else Modifier).auroraFocus(focused, CoverShape, FocusRing.Outside, pressed = pressed, pressOver = true) else Modifier)
                        .shadow(if (depth == 0) 8.dp else 3.dp, CoverShape)
                        .then(if (marked) Modifier.accentEdge(Radius.Cover) else Modifier)
                        .clip(CoverShape),
                ) {
                    Box(Modifier.fillMaxSize().awayCover(away, over = true)) { CellCover(item.books.getOrNull(depth) ?: item.cover, cellPx) }
                    if (depth > 0) Box(Modifier.fillMaxSize().background(Color(0x55000000)))
                }
            }
            when {
                item.count != null -> HouseBadge(item.count.read(), Modifier.align(Alignment.TopEnd).padding(4.dp))
                item.finished -> FinishedDisc(Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
            if (item.series == null) ModeDisc(item.cover, Modifier.align(Alignment.BottomEnd).padding(4.dp))
            if (more) MoreDisc(Modifier.align(Alignment.TopStart)) { menuOpen = true }
            if (e?.online == true) CloudDisc(Modifier.align(Alignment.BottomStart).padding(4.dp))
            ItemMenu(item, menuOpen) { menuOpen = false }
        }
        Text(
            label, color = if (item.followed?.away(::reachOf) == true) Ink.Tertiary else if (marked || focusShown(focused)) Ink.Primary else Ink.Secondary, style = TypeScale.LabelS,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            // (Clear of the ring of a cover that has grown.)
            modifier = Modifier.padding(top = 12.dp),
        )
        if (title != null) Text(title, color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Its height is kept when there is nothing to show: every row of the grid is as tall.
        Box(Modifier.padding(top = 5.dp).fillMaxWidth().height(2.dp)) {
            item.progress?.let { ProgressLine(it, Modifier.fillMaxSize()) }
        }
    }
}

/** The book's menu for the finger, as in the library's list: the gamepad has X, and doesn't stop here. 40 dp to touch. */
@Composable
internal fun MoreDisc(modifier: Modifier, open: () -> Unit) {
    Box(
        modifier
            .size(40.dp)
            .focusProperties { canFocus = false }
            .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = open)
            .padding(4.dp),
    ) {
        Box(
            Modifier.size(22.dp).background(HouseStyle.Background, CircleShape).border(1.dp, Glass.Hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) { ThorIcon(ThorIcons.More, stringResource(R.string.book_options), 14.dp, Ink.Icon) }
    }
}

/** [book]'s cover filling its 2:3 cell, or the generated one. */
@Composable
internal fun CellCover(book: Book, cellPx: Int) {
    val heightPx = cellPx * 3 / 2
    val path = dev.thorreader.app.io.CustomCovers.frontPath(book) // the user's own picture first
    val thumb by produceState<ImageBitmap?>(path?.let { CoverThumbs.cached(it, cellPx, heightPx) }?.asImageBitmap(), path, cellPx) {
        value = path?.let { CoverThumbs.load(it, cellPx, heightPx)?.asImageBitmap() }
    }
    val img = thumb
    if (img != null) Image(img, book.title, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
    else BookPlaceholder(book, Modifier.fillMaxSize())
}
