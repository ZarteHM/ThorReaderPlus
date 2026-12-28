package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.appLocale
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.io.CustomCovers
import dev.thorreader.app.read
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The book card on the bottom screen. What it says and when it shows: CardModel.kt.

// ---- pictures ------------------------------------------------------------------------------------

/** The card's cover, and the same out of focus behind it ([CardBackdrop]): decoded off the main thread, the last few kept. */
object CardArt {
    /** [cover] null: the book has none (or it can't be read). */
    @Immutable
    data class Art(val cover: Bitmap?, val back: Bitmap)

    private val backs = LruCache<String, Bitmap>(32)

    /** Behind a book with no cover: the still aurora in its neutral colours. */
    private val neutral: Bitmap by lazy {
        val w = CardBackdrop.W
        val h = w * 9 / 10
        val px = IntArray(w * h) { i -> AmbientMath.colorAt(CoverPalette.NEUTRAL, (i % w + 0.5f) / w, (i / w + 0.5f) / h, w.toFloat(), h.toFloat()) }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** At once, if it is in memory. */
    fun cached(book: Book, w: Int, h: Int): Art? {
        val path = CustomCovers.frontPath(book) ?: return null
        return Art(CoverThumbs.cached(path, w, h) ?: return null, backs.get(path) ?: return null)
    }

    suspend fun load(book: Book, w: Int, h: Int): Art {
        val cover = CustomCovers.frontPath(book)?.let { path -> CoverThumbs.load(path, w, h)?.let { path to it } }
        return of(cover?.first.orEmpty(), cover?.second)
    }

    /** The same for a [cover] already in memory, [key] being where it is from. */
    suspend fun of(key: String, cover: Bitmap?): Art = withContext(Dispatchers.Default) {
        if (cover == null) Art(null, neutral) else Art(cover, backs.get(key) ?: blurred(cover).also { backs.put(key, it) })
    }

    fun trim() = backs.trimToSize(backs.size() / 2)

    private fun blurred(cover: Bitmap): Bitmap {
        val w = CardBackdrop.W
        val h = CardBackdrop.H
        val small = Bitmap.createScaledBitmap(cover, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== cover) small.recycle()
        return Bitmap.createBitmap(CardBackdrop.of(px), w, h, Bitmap.Config.ARGB_8888)
    }
}

/** A card with everything it needs: its text and its pictures always change together. */
@Immutable
/** [manga]: the manga series it is in, for [LookUpSeries]. */
private data class ShownCard(val content: CardContent, val art: CardArt.Art, val next: NextPlace? = null, val manga: String? = null)

/** The same for an item of the Online shelf. */
@Immutable
private data class ShownOnline(val item: OnlineItem, val art: CardArt.Art)

/** The Online shelf has nothing to show: why. */
@Immutable
private data class ShownNote(val text: UiText)

// ---- the card at rest ----------------------------------------------------------------------------

/**
 * The bottom screen while the library is on the top one: the card of the book (Online: of the catalog's
 * item, [OnlineCard]) with the focus ([LiveCard]). Touch only: the gamepad stays in the library, so nothing here takes the focus. No
 * animation but a short fade to the next book; black after [CardLight.OFF_AFTER_MS] without input.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun LiveCardPanel() {
    val app = ThorApp.instance
    val dark = app.cardDark
    // Counted here, so only while the card is on screen. Each input only moves the time it waits for.
    LaunchedEffect(dark) {
        while (!app.cardDark) {
            val left = CardLight.left(SystemClock.uptimeMillis(), app.lastInputAt)
            if (left > 0) delay(left) else app.darkenCard()
        }
    }
    val book = rememberLiveCard()
    if (!app.card.away && !dark) LookUpSeries(book)
    val online = rememberOnlineCard()
    // Online: never black for want of something new to show. The card before stays until there is.
    val before = remember { arrayOfNulls<Any>(1) }
    val (w, h) = coverPx()
    val followed = rememberFollowedCard(w, h)
    // (From a book to a series that is online: the card before stays until the next is ready.)
    val card: Any? = if (app.card.away) online ?: app.card.note?.let(::ShownNote) ?: before[0]
    else book ?: followed ?: before[0].takeIf {
        // (Its file removed in a collection: the same place says next what is there now.)
        app.card.book != null || app.card.entry != null || (app.card.gone && app.collection != null)
    }
    SideEffect { before[0] = card }
    val light = animateFloatAsState(if (dark) 0f else 1f, tween(if (dark) CardLight.FADE_OUT_MS else CardLight.FADE_IN_MS), label = "card light")
    val lit by remember { derivedStateOf { light.value > 0f } }
    Box(Modifier.fillMaxSize().background(Ink.Base)) {
        // Dark: nothing is left to draw, or to touch by surprise.
        if (lit) updateTransition(card, label = "card").Crossfade(
            Modifier.fillMaxSize().graphicsLayer { alpha = light.value },
            animationSpec = tween(Motion.Content, easing = Motion.ContentEasing),
            contentKey = { if (it is ShownOnline) it.item.key else if (it is ShownFollowed) it.key else if (it is ShownNote) it else (it as? ShownCard)?.content?.book?.id },
        ) { shown ->
            when (shown) {
                is ShownCard -> BookCard(shown.content, shown.art, active = false, shown.next)
                is ShownOnline -> OnlineCard(shown.item, shown.art)
                is ShownFollowed -> FollowedCardPanel(shown)
                is ShownNote -> Column(
                    Modifier.fillMaxSize().padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ThorIcon(ThorIcons.Online, null, 32.dp, Ink.Tertiary)
                    Text(shown.text.read(), color = Ink.Secondary, style = TypeScale.Body, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/**
 * How many volumes the manga series on the card has, looked up once the card has rested (if allowed, and only when it
 * isn't known yet): the volumes after the library's last show in its row without opening the collection first.
 */
@Composable
private fun LookUpSeries(shown: ShownCard?) {
    val app = ThorApp.instance
    val series = shown?.manga ?: return
    // The focus is already on another book: its card is on its way.
    if (app.card.book?.id != shown.content.book.id) return
    LaunchedEffect(series, app.settings.lookupOnline) {
        delay(LOOK_UP_AFTER_MS)
        // One at a time; a question under way is finished when the focus moves on, one that waits is dropped.
        while (true) (lookingUp?.takeIf { it.isActive } ?: break).join()
        lookingUp = app.scope.launch { app.mangaSeries.map(series) }
    }
}

private var lookingUp: Job? = null

/** Passing over a series asks for nothing. */
private const val LOOK_UP_AFTER_MS = 1_200L

/** The card to show. The one before stays until the text and the pictures of the next are ready. */
@Composable
private fun rememberLiveCard(): ShownCard? {
    val app = ThorApp.instance
    val (w, h) = coverPx()
    val book = app.card.book
    val books = app.card.books
    val path = book?.let { CustomCovers.frontPath(it) }
    val shown by produceState<ShownCard?>(null, book, books, path) {
        if (book == null) {
            value = null
            return@produceState
        }
        val key = withContext(Dispatchers.Default) { CardContent.seriesOf(book, MangaShelf.mangaSeriesIn(books)) }
        val manga = key?.takeIf { withContext(Dispatchers.Default) { MangaShelf.unitOf(book, MangaShelf.mangaSeriesIn(books)) != null } }
        val art = CardArt.load(book, w, h)
        // The catalog's series it is in, from the saved lists: the place for what comes next is kept from the start.
        // Decided once, or as soon as these lists are read (the app is starting).
        var offered: NextPlace? = null
        var decided = key == null
        // Again when more is known of the series (its collection was opened, its list arrived).
        snapshotFlow { seriesKey(key)?.let { app.mangaSeries.maps[it] to app.bookSeries.lists[it] } to app.online.loadedFromDisk }.collectLatest { (found, saved) ->
            if (!decided && saved) {
                offered = withContext(Dispatchers.Default) { app.online.seriesFor(key!!, books)?.let { NextPlace(key, it) } }
                decided = true
            }
            val map = found?.first ?: key?.let { app.mangaSeries.known(it) }
            val content = withContext(Dispatchers.Default) { CardContent.of(book, books, map, found?.second) }
            if (value?.content?.book?.id != book.id) Log.i(TAG, "Book card: '${book.title}'")
            value = ShownCard(content, art, offered?.takeIf { content.numbered }, manga)
        }
    }
    return shown
}

/** The Online shelf's item to show; its cover is the one the shelf has loaded. Null: none, or its catalog was removed. */
@Composable
private fun rememberOnlineCard(): ShownOnline? {
    val app = ThorApp.instance
    val on = app.card.online?.takeIf { o -> app.catalogs.list.any { it.id == o.item.item.catalog.id } }
    val shown by produceState<ShownOnline?>(null, on) {
        value = on?.let { ShownOnline(it.item, CardArt.of(it.item.item.entry.thumbnail ?: it.item.key, it.cover)) }
    }
    return shown
}

// ---- Inspect -------------------------------------------------------------------------------------

/** The bottom screen while a book on its own is inspected: the same card, with the 3D book's buttons. */
@Composable
fun InspectInfo(s: InspectState) {
    val (w, h) = coverPx()
    val content = remember(s) { CardContent.of(s.book) }
    val art by produceState(CardArt.cached(s.book, w, h), s) { value = CardArt.load(s.book, w, h) }
    Box(Modifier.fillMaxSize().background(Ink.Base)) {
        art?.let { BookCard(content, it, active = true) }
    }
}

/** What the buttons and the fingers do to the 3D book; [first]: something to say before the [gestures]. */
@Composable
fun InspectHints(first: String? = null, modifier: Modifier = Modifier, gestures: Boolean = true) = ControllerHints(
    listOf(PadHint(PadButton.A, R.string.hint_read), PadHint(PadButton.Y, R.string.reset_view), PadHint(PadButton.B, R.string.hint_close)),
    modifier, always = true, notes = listOfNotNull(first, stringResource(R.string.inspect_drag).takeIf { gestures }, stringResource(R.string.inspect_pinch).takeIf { gestures }),
)

// ---- the layout ----------------------------------------------------------------------------------

private val CoverW = 120.dp
private val CoverH = 180.dp

/** The size covers are decoded at: the larger of the two layouts. */
@Composable
private fun coverPx(): Pair<Int, Int> = with(LocalDensity.current) { CoverW.roundToPx() to CoverH.roundToPx() }

private val Veil = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = CardBackdrop.VEIL_TOP),
    CardBackdrop.VEIL_AT to Color.Black.copy(alpha = CardBackdrop.VEIL_MIDDLE),
    1f to Color.Black.copy(alpha = CardBackdrop.VEIL_BOTTOM),
)

/**
 * A book's card. [active]: in Inspect, with its buttons and the whole description. The gamepad's buttons go to
 * [ThorApp.handleKey] either way: nothing here can take the focus. [next]: a catalog has its series, see [NextRow].
 */
@Composable
private fun BookCard(c: CardContent, art: CardArt.Art, active: Boolean, next: NextPlace? = null) {
    // A file of a series that is followed: the chapters its catalog has can be read, they aren't missing.
    val entries = ThorApp.instance.card.followed
    val followed = remember(entries, c.book.id) { if (active) null else FollowedShelf.ofFile(entries, c.book.id) }
    BookCard(c, art, active, next, followed)
}

@Composable
private fun BookCard(c: CardContent, art: CardArt.Art, active: Boolean, next: NextPlace?, followed: Pair<FollowedEntry, SeriesLine.File>?) = CardLayout(
    art.back, hints = active,
    cover = { w, h -> CardCover(art.cover, c.book.title, w, h) { BookPlaceholder(c.book, Modifier.fillMaxSize()) } },
    heading = { tall -> Heading(c.overline, c.title, c.subtitle, c.author, c.facts, tall) },
    progress = { Progress(c) },
    actions = { stretch -> Actions(c, active, stretch) },
) { margin, tall ->
    val frieze = c.frieze
    val volume = if (tall) 52.dp else 56.dp
    if (followed != null) Column {
        val (e, line) = followed
        val row = remember(e, line) { FollowedRow.of(e.view, line) }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) { FollowedRowOf(e, row, margin, if (maxHeight < VOLUMES_MIN) 48.dp else volume) }
        Box(Modifier.padding(horizontal = margin).fillMaxWidth().height(NEXT_HEIGHT)) { key(line.key) { FollowedNextRow(e, line) } }
    } else if (next == null) {
        if (frieze != null) VolumeRow(frieze, margin, volume)
        else Description(c.description, active, Modifier.padding(horizontal = margin))
    } else Column {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            // Under a long heading the covers are smaller, so that both rows fit.
            if (frieze != null) VolumeRow(frieze, margin, if (maxHeight < VOLUMES_MIN) 48.dp else volume)
            else Description(c.description, active, Modifier.padding(horizontal = margin).padding(bottom = 8.dp))
        }
        Box(Modifier.padding(horizontal = margin).fillMaxWidth().height(NEXT_HEIGHT)) {
            key(next.item.key) { NextRow(c.book, next) }
        }
    }
}

/**
 * What every card of the bottom screen looks like, wide (538 x 468 dp, the bottom screen) or tall (turned, for the
 * Book modes), over [back]. [hints]: Inspect's help line at the bottom.
 */
@Composable
internal fun CardLayout(
    back: Bitmap, hints: Boolean = false, cover: @Composable (Dp, Dp) -> Unit, heading: @Composable (tall: Boolean) -> Unit,
    progress: @Composable () -> Unit, actions: @Composable (stretch: Boolean) -> Unit, below: @Composable (margin: Dp, tall: Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().focusProperties { canFocus = false }) {
        val tall = maxHeight > maxWidth
        val margin = if (tall) 16.dp else 24.dp
        Image(remember(back) { back.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Box(Modifier.fillMaxSize().background(Veil))
        Column(Modifier.fillMaxSize().padding(top = margin, bottom = if (hints) 40.dp else 16.dp)) {
            Row(
                Modifier.padding(horizontal = margin).heightIn(min = if (tall) 144.dp else 188.dp),
                horizontalArrangement = Arrangement.spacedBy(if (tall) 16.dp else 20.dp),
            ) {
                cover(if (tall) 96.dp else CoverW, if (tall) 144.dp else CoverH)
                Column(Modifier.weight(1f)) {
                    heading(tall)
                    if (!tall) {
                        Spacer(Modifier.height(10.dp))
                        progress()
                        Spacer(Modifier.height(14.dp))
                        actions(false)
                    }
                }
            }
            if (tall) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.padding(horizontal = margin)) { actions(true) }
                Spacer(Modifier.height(12.dp))
                Box(Modifier.padding(horizontal = margin)) { progress() }
            }
            Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().weight(1f)) { below(margin, tall) }
        }
        if (hints) InspectHints(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp))
    }
}

/** [cover], or [none]. */
@Composable
internal fun CardCover(cover: Bitmap?, title: String, w: Dp, h: Dp, none: @Composable () -> Unit) {
    val shape = RoundedCornerShape(Radius.Cover)
    Box(Modifier.size(w, h).shadow(16.dp, shape).clip(shape)) {
        if (cover != null) Image(remember(cover) { cover.asImageBitmap() }, title, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
        else none()
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
/** [online]: "Online · NAS", for what is read from there. */
internal fun Heading(overline: UiText, title: String, subtitle: String?, author: String?, facts: List<UiText>, tall: Boolean, online: UiText? = null) {
    Text(overline.read().uppercase(appLocale()), style = TypeScale.Overline, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(
        title, color = Ink.Primary, style = if (tall) TypeScale.Title else TypeScale.TitleL,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
    )
    subtitle?.let { Text(it, color = Ink.OnFocus, style = TypeScale.Body.copy(fontSize = 15.sp), maxLines = if (online != null) 2 else 1, overflow = TextOverflow.Ellipsis) }
    author?.let { Text(it, color = Ink.Secondary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    if (facts.isNotEmpty() || online != null) FlowRow(
        Modifier.padding(top = if (tall) 8.dp else 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        online?.let {
            Row(
                Modifier.height(24.dp).background(Surface.Row, Radius.Pill).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ThorIcon(ThorIcons.Cloud, null, 14.dp, Ink.Primary)
                Text(it.read(), color = Ink.Primary, style = TypeScale.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        facts.forEach {
            Box(Modifier.height(24.dp).background(Surface.Row, Radius.Pill).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                Text(it.read(), color = Ink.Primary, style = TypeScale.Caption, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun Progress(c: CardContent) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (c.finished) ThorIcon(ThorIcons.Check, null, 14.dp, Ink.Secondary)
        c.progress?.let { ProgressLine(it, Modifier.size(160.dp, 3.dp)) }
        Text(c.progressText.read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
    }
}

/** The main button and the round ones. [stretch]: the main one takes the width left. */
@Composable
private fun Actions(c: CardContent, active: Boolean, stretch: Boolean) {
    val app = ThorApp.instance
    Row(Modifier.offWhen { !active && app.card.locked }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PrimaryButton(
            c.action.read(), (if (stretch) Modifier.weight(1f) else Modifier).focusProperties { canFocus = false },
            ThorIcons.Read, pad = PadButton.A.takeIf { active },
        ) {
            if (active) app.readFromInspect(again = c.finished) else if (!app.card.locked) {
                app.collection = null
                app.openBookAnimated(c.book.id, again = c.finished)
            }
        }
        if (active) {
            RoundAction(ThorIcons.Refresh, stringResource(R.string.reset_view), PadButton.Y) { app.resetInspectView("button") }
            RoundAction(ThorIcons.Close, stringResource(R.string.close), PadButton.B) { app.closeInspect("bottom screen") }
        } else {
            RoundAction(ThorIcons.Info, stringResource(R.string.inspect), null) {
                if (!app.card.locked) {
                    app.collection = null
                    app.startInspect(c.book)
                }
            }
        }
    }
}

/** A round button of Inspect, with the gamepad button that does the same under it. */
@Composable
internal fun RoundAction(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, pad: PadButton?, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        RoundIconButton(icon, description, Modifier.focusProperties { canFocus = false }, size = 44.dp, onClick = onClick)
        pad?.let { PadGlyph(it, size = 14.dp) }
    }
}

/** The description, fading out at the bottom. [scrolls]: all of it, under the finger; else its beginning. */
@Composable
internal fun Description(text: String?, scrolls: Boolean, modifier: Modifier) {
    if (text == null) {
        Text(stringResource(R.string.no_description), color = Ink.Tertiary, style = TypeScale.Description, modifier = modifier)
        return
    }
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val from = (size.height - 24.dp.toPx()).coerceAtLeast(0f)
                val mask = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), from, size.height)
                onDrawWithContent {
                    drawContent()
                    drawRect(mask, Offset(0f, from), Size(size.width, size.height - from), blendMode = BlendMode.DstIn)
                }
            },
    ) {
        // At rest only the lines that can show are laid out, however long it is.
        if (scrolls) Text(text, style = TypeScale.Description, modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp))
        else Text(text, style = TypeScale.Description, maxLines = 14, overflow = TextOverflow.Clip)
    }
}

// ---- the series ----------------------------------------------------------------------------------

/** Around the volume shown when the row opens: about as many before as after. */
internal const val VOLUMES_BEFORE = 3

/** The row with 56 dp covers (134 dp) and 8 dp under it. */
private val VOLUMES_MIN = 142.dp

@Composable
private fun VolumeRow(f: Frieze, margin: Dp, w: Dp) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically) {
            Text(f.title.read(), color = Ink.Primary, style = TypeScale.Label.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1f))
            Text(f.count.read(), color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        }
        val state = rememberLazyListState((f.at - VOLUMES_BEFORE).coerceAtLeast(0))
        LazyRow(
            Modifier.fillMaxWidth().padding(top = 10.dp).offWhen { ThorApp.instance.card.locked }, state,
            contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(f.items, key = { it.key }, contentType = { it is Frieze.Owned }) { Volume(it, f.series, w) }
        }
    }
}

@Composable
private fun Volume(item: Frieze.Item, series: String, w: Dp) {
    val app = ThorApp.instance
    val h = w * 1.5f
    val shape = RoundedCornerShape(Radius.CoverSmall)
    val widthPx = with(LocalDensity.current) { w.roundToPx() }
    val shown = (item as? Frieze.Owned)?.shown == true
    Column(Modifier.width(w), horizontalAlignment = Alignment.CenterHorizontally) {
        when (item) {
            is Frieze.Owned -> Box(
                Modifier
                    .size(w, h)
                    // The volume the series is at: an edge in the accent.
                    .then(if (item.current) Modifier.accentEdge(Radius.CoverSmall) else Modifier)
                    .cardTap(shape) {
                        if (!app.card.locked) {
                            app.collection = null
                            app.startInspect(item.book, series)
                        }
                    },
            ) {
                SmallCover(item.book, widthPx, Modifier.fillMaxSize())
                if (item.finished) FinishedDisc(Modifier.align(Alignment.TopEnd).padding(3.dp))
            }
            is Frieze.Missing -> {
                val says = stringResource(R.string.not_in_your_library_which, item.numbers)
                Box(
                Modifier
                    .size(w, h)
                    .cardTap(shape) { if (!app.card.locked) app.collection = series }
                    .semantics { contentDescription = says },
                contentAlignment = Alignment.Center,
            ) {
                AbsentCover(Modifier.fillMaxSize())
                Box(Modifier.size(28.dp).background(HouseStyle.Background, CircleShape), contentAlignment = Alignment.Center) {
                    ThorIcon(ThorIcons.Download, null, 18.dp, Ink.Icon)
                }
            }
            }
        }
        Text(
            item.label.read(), color = if (shown) Ink.Primary else Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number),
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp),
        )
        (item as? Frieze.Owned)?.progress?.let { ProgressLine(it, Modifier.padding(top = 3.dp).size(w, 2.dp)) }
    }
}

/**
 * While [off]: faded, and touches do nothing, not even the light press (the buttons also check it
 * themselves, for a screen reader's tap).
 */
internal fun Modifier.offWhen(off: () -> Boolean): Modifier = this
    .graphicsLayer { alpha = if (off()) 0.4f else 1f }
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (off()) e.changes.forEach { it.consume() }
            }
        }
    }

/** A tap for the finger only: the gamepad never stops here. */
internal fun Modifier.cardTap(shape: Shape, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    this
        .auroraFocus(false, shape, FocusRing.None, pressed = pressed, pressOver = true)
        .focusProperties { canFocus = false }
        .clickable(source, indication = null, role = Role.Button, onClick = onClick)
}

/** A 2 dp edge in the accent, over the content; it fades with the cover's colour without recomposing. */
internal fun Modifier.accentEdge(radius: Dp): Modifier = drawWithCache {
    val line = 2.dp.toPx()
    val stroke = Stroke(line)
    val corner = CornerRadius(radius.toPx())
    val box = Size(size.width - line, size.height - line)
    onDrawWithContent {
        drawContent()
        drawRoundRect(AccentShown, Offset(line / 2, line / 2), box, corner, style = stroke)
    }
}
