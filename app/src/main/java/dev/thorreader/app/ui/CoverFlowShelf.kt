package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.key
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.Book3D
import dev.thorreader.app.engine.FlowGeometry
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.read
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---- spines -------------------------------------------------------------------------------------

/**
 * The cover flow's spines, drawn like Inspect's (title · author in the cover's dominant colour,
 * or the user's own spine picture), at the size they are shown; a small memory cache.
 */
object FlowSpines {
    private val cache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount / 1024
    }

    /**
     * [frontPath]: the front cover the colour comes from (null = none decoded: the default grey),
     * so a new front cover gives a new spine colour. [spinePath]: the user's own spine picture;
     * its file name carries the time it was set, so no file stat is needed here (main thread).
     * Every text the spine draws is in the key, so Edit info / a metadata lookup redraws it.
     */
    private fun key(book: Book, w: Int, h: Int, frontPath: String?, spinePath: String?): String =
        "${book.id}:$w:$h:${spineText(book).hashCode()}:$spinePath:$frontPath"

    /** What [generatedSpine] writes on a spine (title, author, series and number, publisher). */
    fun spineText(book: Book): String =
        listOf(book.title, book.author, book.series, book.seriesNumber?.toString(), book.publisher).joinToString("\u0001")

    fun cached(book: Book, w: Int, h: Int, frontPath: String?, spinePath: String?): Bitmap? = cache.get(key(book, w, h, frontPath, spinePath))

    /** Memory is short: keep only the most recently shown half. */
    fun trim() = cache.trimToSize(cache.size() / 2)

    /** [front] is the decoded [frontPath] (or null with it). */
    suspend fun get(book: Book, w: Int, h: Int, front: Bitmap?, frontPath: String?, spinePath: String?): Bitmap =
        cached(book, w, h, frontPath, spinePath) ?: withContext(Dispatchers.Default) {
            val base = front?.let { dominantColor(it) } ?: android.graphics.Color.rgb(58, 58, 64)
            (customSpine(book, w, h) ?: generatedSpine(book, w, h, base, shade(base, 0.8f), front))
                .also { cache.put(key(book, w, h, frontPath, spinePath), it) }
        }
}

// ---- the view -----------------------------------------------------------------------------------

/** Free at each end of the row. */
private val FlowPadding = 36.dp

/**
 * Which book the flow is about (lifted, named under the row): the one with the gamepad's focus, else,
 * once the row has been moved by touch, the one in the middle. Read [key] in as few places as
 * possible: only two books and the title change when it does.
 */
private class FlowCurrent(private val list: LazyListState, private val items: List<ShelfItem>, private val paddingPx: Int, private val chosen: MutableState<String?>) {
    private val keys = items.mapTo(HashSet()) { it.key }

    val key by derivedStateOf {
        chosen.value?.takeIf { it in keys } ?: run {
            val info = list.layoutInfo
            val seen = info.visibleItemsInfo.map { FlowProbe.Seen(it.index, it.offset, it.size) }
            FlowProbe.index(seen, info.viewportStartOffset, info.viewportEndOffset, paddingPx, items.lastIndex)?.let { items.getOrNull(it)?.key }
        }
    }

    val item by derivedStateOf { key?.let { k -> items.firstOrNull { it.key == k } } }
}

/**
 * The library as a cover flow: one row of books standing turned, so each shows its spine and its
 * front cover at an angle (right-to-left manga turn the other way: their spine is on the right),
 * and under it the title and progress of the one it is about ([FlowCurrent]). Tap / A = Inspect
 * (lifting the book from its angled cover), hold / X = the book's popup; a series with 2+ books is
 * one book with a "9 vols" badge that opens the collection.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun BookFlow(items: List<ShelfItem>, frame: LibraryFrame, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val coverH = frame.flowCover(maxHeight.value)
        val bookHPx = with(density) { coverH.dp.roundToPx() }
        val state = rememberLazyListState()
        val chosen = remember { mutableStateOf<String?>(null) }
        val current = remember(state, items, density) { FlowCurrent(state, items, with(density) { FlowPadding.roundToPx() }, chosen) }
        LaunchedEffect(state) {
            // Moved by touch: about what is in the middle again.
            state.interactionSource.interactions.collect { if (it is DragInteraction.Start) chosen.value = null }
        }
        ShelfArrival(items, recent = true, onArrive = { chosen.value = it.key }) { i ->
            val info = state.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == i }
            val shown = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
            if (!shown) state.scrollToItem((i - 1).coerceAtLeast(0))
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            KeepRingInView(before = 0.dp, after = 0.dp, centred = true) {
                LazyRow(
                    state = state,
                    contentPadding = PaddingValues(start = FlowPadding, end = FlowPadding, top = LibraryFrame.FLOW_TOP.dp),
                    // (A row shorter than the screen stands in the middle.)
                    horizontalArrangement = Arrangement.spacedBy(26.dp, Alignment.CenterHorizontally),
                    // Left / right at an end stays there (it would jump to a button of the bar).
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusProperties { exit = { if (it == FocusDirection.Left || it == FocusDirection.Right) FocusRequester.Cancel else FocusRequester.Default } }
                        .focusGroup(),
                ) {
                    items(items, key = { it.key }) { item ->
                        FlowBook(item, bookHPx, { current.key == item.key }) { chosen.value = item.key }
                    }
                }
            }
            Spacer(Modifier.height(LibraryFrame.FLOW_GAP.dp))
            NowBlock(current, frame)
        }
    }
}

/** Under the flow: the current book's title, volume and author, and how far it is. */
@Composable
private fun NowBlock(current: FlowCurrent, frame: LibraryFrame) {
    val item = current.item
    // Moved by touch too, the app takes its colours (with the gamepad: the same request twice, once done).
    LaunchedEffect(item?.key, item?.now?.id, item?.let { dev.thorreader.app.io.CustomCovers.frontPath(it.cover) }) {
        item?.let {
            ThorApp.instance.ambient.show(it.cover, focus = true)
            ThorApp.instance.card.follow(it.now.id)
        }
    }
    Column(Modifier.height(LibraryFrame.FLOW_BLOCK.dp).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (item == null) return@Column
        val widest = Modifier.widthIn(max = if (frame.wide) 520.dp else 420.dp)
        Text(
            item.title, color = Ink.Primary, style = if (frame.wide) TypeScale.Title else TypeScale.TitleS,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = widest,
        )
        if (item.nowLine != null) Text(
            item.nowLine.read(), color = Ink.Secondary, style = TypeScale.Body,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = widest,
        )
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.finished) ThorIcon(ThorIcons.Check, null, 14.dp, Ink.Secondary)
            else item.progress?.let { ProgressLine(it, Modifier.size(160.dp, 3.dp)) }
            Text(item.progressText.read(), color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        }
    }
}

@Composable
private fun FlowBook(item: ShelfItem, hPx: Int, isCurrent: () -> Boolean, onCurrent: () -> Unit) {
    val book = item.cover
    val density = LocalDensity.current
    var menu by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val curIsCurrent by rememberUpdatedState(isCurrent)
    val lifted by remember { derivedStateOf { curIsCurrent() } }
    val lift = animateFloatAsState(if (lifted) 1f else 0f, tween(Motion.Focus, easing = Motion.Standard), label = "lift")
    val grow = animateFloatAsState(if (focusShown(focused)) 1.04f else 1f, tween(Motion.Focus, easing = Motion.Standard), label = "grow")

    // The front cover (the user's own picture first), decoded at about the size it is shown.
    val coverPx = (hPx * 0.75f).roundToInt()
    val path = dev.thorreader.app.io.CustomCovers.frontPath(book)
    // Kept with the path it was decoded from: while a new cover loads, the old picture is still
    // shown, and the spine colour must not be filed under the new path.
    val front by produceState<Pair<String, Bitmap>?>(path?.let { p -> CoverThumbs.cached(p, coverPx)?.let { p to it } }, path, coverPx) {
        val p = path ?: run { value = null; return@produceState }
        value = CoverThumbs.load(p, coverPx)?.let { p to it }
    }
    val img = front?.second
    val aspect = (img?.let { it.width.toFloat() / it.height } ?: (2f / 3f)).coerceIn(0.45f, 1.0f)
    val coverW = hPx * aspect

    // The spine: as thick as the book really is (within limits), like Inspect's.
    val format = runCatching { BookFormat.valueOf(book.format) }.getOrNull()
    val printed = Book3D.printedPages(book.pageCount, format?.reflowable ?: true)
    val spineW = (hPx * FlowGeometry.spineShare(Book3D.thicknessRatio(printed, format?.comic == true && !book.rtl))).roundToInt().coerceAtLeast(8)
    // Keyed on the front cover actually decoded (its path) and the user's spine picture (its path
    // changes when it's replaced): a new front cover re-colours the spine.
    val colourPath = front?.first
    val spinePath = dev.thorreader.app.io.CustomCovers.file(book.id, dev.thorreader.app.io.CustomCovers.Part.SPINE)?.path
    val spine by produceState(FlowSpines.cached(book, spineW, hPx, colourPath, spinePath), book.id, FlowSpines.spineText(book), spineW, hPx, img, colourPath, spinePath) {
        value = FlowSpines.get(book, spineW, hPx, img, colourPath, spinePath)
    }

    val angle = FlowGeometry.ANGLE_DEG
    // Sized as the turned book looks (with the renderer's perspective - checked against the
    // drawn covers on the Thor), so the gaps between books are even.
    val spineSeen = FlowGeometry.projected(spineW.toFloat(), 90f - angle, FlowGeometry.CAMERA_PX)
    val slotW = FlowGeometry.footprint(coverW, spineW.toFloat(), angle, FlowGeometry.CAMERA_PX)
    val rtl = book.rtl
    // Where cover and spine meet (the book's front edge on the spine side).
    val jointX = if (rtl) slotW - spineSeen else spineSeen
    val camera = FlowGeometry.CAMERA

    Box(
        Modifier
            .zIndex(if (focused) 1f else 0f)
            .size(with(density) { slotW.toDp() }, with(density) { hPx.toDp() })
            .graphicsLayer {
                translationY = -10.dp.toPx() * lift.value
                scaleX = grow.value
                scaleY = grow.value
            }
            .drawWithCache {
                // A soft shadow on the "table" under the book.
                val shadow = Brush.radialGradient(listOf(Color(0x99000000), Color.Transparent), center = Offset(size.width / 2f, size.height + 6.dp.toPx()), radius = size.width * 0.7f)
                val at = Offset(-size.width * 0.15f, size.height - 8.dp.toPx())
                val oval = Size(size.width * 1.3f, 28.dp.toPx())
                onDrawBehind { drawOval(shadow, topLeft = at, size = oval) }
            }
            .shelfItem(item, source, {
                focused = it
                if (it) onCurrent()
            }, options = { menu = true }) {
                onCurrent()
                inspectItem(item)
            }
            .semantics { contentDescription = item.title },
    ) {
        // The spine, hinged on the joint and turned away (its far edge into the screen).
        Box(
            Modifier
                // Full size even where the flat face is wider than the slot (only the turned face fits).
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .offset { IntOffset((if (rtl) jointX else jointX - spineW).roundToInt(), 0) }
                .size(with(density) { spineW.toDp() }, with(density) { hPx.toDp() })
                .graphicsLayer {
                    transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 0.5f)
                    rotationY = if (rtl) 90f - angle else -(90f - angle)
                    cameraDistance = camera
                }
                .background(Color(0xFF3A3A40)), // placeholder spine until the spine picture loads (like a generated cover)
        ) {
            spine?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
            Box(Modifier.fillMaxSize().background(Color(0x33000000))) // turned from the light
        }
        // The front cover, hinged on the same joint, turned by the same angle.
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .offset { IntOffset((if (rtl) jointX - coverW else jointX).roundToInt(), 0) }
                .size(with(density) { coverW.toDp() }, with(density) { hPx.toDp() })
                .graphicsLayer {
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                    rotationY = if (rtl) -angle else angle
                    cameraDistance = camera
                }
                // Inspect lifts the book from here; closing it lands it back here.
                .coverPlace(item.books)
                .auroraFocus(focused, RectangleShape, FocusRing.Outside, pressed = pressed, pressOver = true),
        ) {
            val e = item.followed
            if (e != null) KeepCover(e)
            Box(Modifier.fillMaxSize().awayCover(e?.away(::reachOf) == true, over = true)) {
                if (img != null) Image(img.asImageBitmap(), book.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else BookPlaceholder(book, Modifier.fillMaxSize())
            }
            // Light from the front: the far edge a little darker.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(if (rtl) listOf(Color(0x2E000000), Color.Transparent) else listOf(Color.Transparent, Color(0x2E000000))),
                ),
            )
            when {
                item.count != null -> HouseBadge(item.count.read(), Modifier.align(Alignment.TopEnd).padding(4.dp))
                item.finished -> FinishedDisc(Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
            if (item.series == null) ModeDisc(book, Modifier.align(Alignment.BottomEnd).padding(4.dp))
            if (item.followed?.online == true) CloudDisc(Modifier.align(Alignment.BottomStart).padding(4.dp))
        }
        ItemMenu(item, menu) { menu = false }
    }
}
