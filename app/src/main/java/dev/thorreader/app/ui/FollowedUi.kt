package dev.thorreader.app.ui

import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.SeriesLines
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// A series read from its catalog, on the screens of the library: its cloud, its menus, its card on the bottom screen. What they
// say: FollowedModel.kt. Its collection: FollowedCollection.kt.

// ---- can it be read? -------------------------------------------------------------------------------

/** Whether [s] can be read from its catalog now. Nothing is asked: only what is known. Read while composing, it follows. */
internal fun reachOf(s: OnlineSeries): Reach {
    val app = ThorApp.instance
    return Reach.of(s, app.catalogs.list.any { it.id == s.catalogId }, app.online.offline, app.online.unreached.of(s.catalogId, "") != null)
}

internal fun catalogName(s: OnlineSeries): String = ThorApp.instance.catalogs.list.firstOrNull { it.id == s.catalogId }?.name ?: s.catalogName

/** "You're offline. Your place is kept.": the first part in the warning's colour. */
@Composable
internal fun reachWords(says: Pair<UiText, UiText?>): AnnotatedString {
    val first = says.first.read()
    val then = says.second?.read()
    return buildAnnotatedString {
        withStyle(SpanStyle(color = Ink.WarningOnRow)) { append(first) }
        if (then != null) append(" $then")
    }
}

// ---- covers ----------------------------------------------------------------------------------------

/** On a cover: it is read from its catalog. */
@Composable
internal fun CloudDisc(modifier: Modifier) {
    Box(modifier.size(20.dp).background(HouseStyle.Background, CircleShape), contentAlignment = Alignment.Center) {
        ThorIcon(ThorIcons.Cloud, stringResource(R.string.online), 14.dp, Ink.Primary)
    }
}

private const val AWAY_ALPHA = 0.32f
private val Behind = HouseStyle.Background.copy(alpha = 1f)
private val Colourless = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setSaturation(0f) })).asComposeRenderEffect()

/** While [away], a cover that can't be read now: faint, and without its colours. [over]: other covers are behind it, which mustn't show through. */
internal fun Modifier.awayCover(away: Boolean, over: Boolean = false): Modifier = if (!away) this else then(if (over) Modifier.background(Behind) else Modifier).graphicsLayer {
    alpha = AWAY_ALPHA
    renderEffect = Colourless
}

/** [e] is on screen: its picture is fetched from its catalog the first time, and kept. */
@Composable
internal fun KeepCover(e: FollowedEntry) {
    if (e.book.coverPath != null || e.view.lines.firstOrNull() is SeriesLine.File) return
    val app = ThorApp.instance
    val s = e.series.firstOrNull() ?: return
    // (Its catalog just added: the address of the picture comes with the catalog's list.)
    LaunchedEffect(e.key, app.online.offline, s.catalogId, app.catalogs.list.size, s.coverUrl, app.online.entries[s.catalogId]?.size) { app.follows.loadCover(s) }
}

/**
 * The cover of the chapter [line]: the picture its list gives for it ([load] false: only if it is in memory), else the
 * series' with its number. Never a request for the chapter itself.
 */
@Composable
internal fun ChapterCover(e: FollowedEntry, line: SeriesLine.Online, widthPx: Int, load: Boolean) {
    val app = ThorApp.instance
    val s = e.seriesOf(line)
    val ask = load && s != null && reachOf(s) == Reach.READY
    val thumb by produceState<ImageBitmap?>(null, line.chapter.id, ask, widthPx) {
        val c = app.catalogs.list.firstOrNull { it.id == s?.catalogId } ?: return@produceState
        val url = app.follows.thumbnailOf(line.chapter.id) ?: return@produceState
        value = (app.catalogs.keptThumbnail(url, widthPx) ?: if (ask) app.catalogs.thumbnail(c, url, widthPx) else null)?.asImageBitmap()
    }
    val img = thumb
    if (img != null) Image(img, line.title, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize())
    else Box(Modifier.fillMaxSize()) {
        CellCover(e.cover, widthPx)
        val width = with(LocalDensity.current) { widthPx.toDp() }
        // (On the small covers of the card the number is just under them.)
        if (width >= 72.dp) line.place?.let { (_, n) ->
            Text(
                MangaUnits.fmt(n), color = Ink.Primary, maxLines = 1,
                style = TypeScale.TitleL.merge(TypeScale.Number).copy(shadow = Shadow(HouseStyle.Background.copy(alpha = 1f), blurRadius = 12f)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp),
            )
        }
    }
}

/** How far the download of [line] is; null: none is on its way. */
@Composable
internal fun comingOf(e: FollowedEntry, line: SeriesLine.Online): ChapterComing {
    val index = ThorApp.instance.online
    val key = "${e.seriesOf(line)?.catalogId}|${line.chapter.baseId}"
    val state by remember(key) { derivedStateOf { ChapterComing(Coming.of(index.progress[key]), index.queued[key] == true, index.failed[key]) } }
    return state
}

@Immutable
internal data class ChapterComing(val coming: Coming?, val waiting: Boolean, val failed: UiText?) {
    val active: Boolean get() = coming != null || waiting

    /** "42%", "Waiting…"; null: nothing. */
    val label: UiText? get() = coming?.label ?: if (waiting) ui(R.string.waiting) else null
}

// ---- menus -----------------------------------------------------------------------------------------

@Composable
private fun FollowedMenu(content: @Composable ColumnScope.(FocusRequester) -> Unit) {
    val first = remember { FocusRequester() }
    Column(Modifier.width(320.dp).heightIn(max = menuMaxHeight()).glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Popup), shadow = false).padding(8.dp)) { content(first) }
    MenuPopupFocus(first)
}

/** The menu of [e] in the library (X or holding it). */
@Composable
internal fun FollowedPopup(e: FollowedEntry, close: () -> Unit) {
    val app = ThorApp.instance
    var asking by remember { mutableStateOf(false) }
    val action = e.action(::reachOf)
    val mixed = e.files.isNotEmpty()
    FollowedMenu { first ->
        KeepRingInView(before = ScrollFade, after = ScrollFade) {
            val scroll = rememberScrollState()
            Column(Modifier.weight(1f, fill = false).scrollFade(scroll).verticalScroll(scroll)) {
                if (!e.single) MenuRow(ThorIcons.Contents, stringResource(R.string.open_series), focusRequester = first) {
                    close()
                    app.collection = e.name
                }
                if (action != null) MenuRow(ThorIcons.Read, action.label.read(), focusRequester = first.takeIf { e.single }, enabled = action.enabled) {
                    close()
                    app.readLine(action.line, e.book.id)
                }
                if (e.single) (e.view.current as? SeriesLine.Online)?.let { DownloadRow(e, it, close) }
                MenuRow(ThorIcons.Library, stringResource(R.string.add_to_shelf), focusRequester = first.takeIf { e.single && action == null }) {
                    close()
                    app.shelfFor = ShelfTarget(null, e.key, e.name)
                }
                ServerUpdateRow(remember(e) { ServerModel.targetOf(e) }, close)
                if (e.view.lines.isNotEmpty()) MenuRow(ThorIcons.Completed, stringResource(if (e.view.completed) R.string.mark_unread else R.string.mark_completed)) {
                    markAll(e, !e.view.completed)
                    close()
                }
            }
        }
        PopupDivider()
        TakeAwayRow(
            stringResource(if (mixed) R.string.remove_online else R.string.remove_from_library),
            stringResource(if (mixed) R.string.remove_online_ask else R.string.remove_library_ask, e.name), stringResource(R.string.remove), asking, { asking = it },
            {
                close()
                app.follows.remove(e.key)
            },
        ) { Text(stringResource(if (mixed) R.string.remove_online_detail else R.string.remove_series_detail), color = Ink.Secondary, style = TypeScale.Caption) }
    }
    MenuPopupBack(asking) { asking = false }
}

private fun markAll(e: FollowedEntry, read: Boolean) {
    val app = ThorApp.instance
    e.files.filter { it.completed != read }.forEach { app.setCompleted(it, read) }
    app.follows.mark(e.chapterIds, read)
}

/** The menu of a chapter that is online, in its collection. */
@Composable
internal fun ChapterPopup(e: FollowedEntry, line: SeriesLine.Online, read: () -> Unit, close: () -> Unit) {
    val app = ThorApp.instance
    val ready = e.seriesOf(line)?.let(::reachOf) == Reach.READY
    FollowedMenu { first ->
        MenuRow(ThorIcons.Read, FollowedTexts.action(line, null).read(), focusRequester = first, enabled = ready) {
            close()
            read()
        }
        DownloadRow(e, line, close)
        MenuRow(ThorIcons.Completed, stringResource(if (line.finished) R.string.mark_unread else R.string.mark_read)) {
            app.follows.mark(FollowedTexts.idsOf(line), !line.finished)
            close()
        }
    }
}

@Composable
private fun DownloadRow(e: FollowedEntry, line: SeriesLine.Online, close: () -> Unit) {
    val state = comingOf(e, line)
    val ready = e.seriesOf(line)?.let(::reachOf) == Reach.READY
    MenuRow(ThorIcons.Download, stringResource(if (state.active) R.string.downloading else R.string.download), enabled = ready && !state.active) {
        ThorApp.instance.downloadChapter(line.chapter.id)
        close()
    }
}

// ---- the card on the bottom screen -----------------------------------------------------------------

/** The card with its pictures: both always change together. */
@Immutable
internal data class ShownFollowed(val content: FollowedCard, val art: CardArt.Art) {
    val key = "followed:${content.entry.book.id}:${content.line?.chapter?.id}"
}

/** The card of what is read from its catalog, if the focus is on that. The one before stays until this one is ready. */
@Composable
internal fun rememberFollowedCard(widthPx: Int, heightPx: Int): ShownFollowed? {
    val app = ThorApp.instance
    val on = app.card.entry
    val path = on?.first?.cover?.let { dev.thorreader.app.io.CustomCovers.frontPath(it) }
    val shown by produceState<ShownFollowed?>(null, on?.first, on?.second, path) {
        value = on?.let { (e, line) -> ShownFollowed(withContext(Dispatchers.Default) { FollowedCard.of(e, line) }, CardArt.load(e.cover, widthPx, heightPx)) }
    }
    return shown
}

/** The same card as a book's; touch only. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FollowedCardPanel(shown: ShownFollowed) {
    val app = ThorApp.instance
    val c = shown.content
    val e = c.entry
    val line = c.line
    val s = line?.let(e::seriesOf) ?: e.series.first()
    val reach = reachOf(s)
    val ready = reach == Reach.READY
    KeepCover(e)
    // At rest on it: its list, if it didn't come lately. (Never again by itself once its catalog didn't answer.)
    LaunchedEffect(e.key, ready) {
        delay(REST_MS)
        if (ready) refreshAll(e)
    }
    val state = line?.let { comingOf(e, it) }
    // Where the series is at is out of reach: the next file, if there is one.
    val instead = if (ready || line == null || line.key != e.view.current?.key) null else e.action(::reachOf)?.takeIf { it.enabled }
    val opening = line != null && app.openingChapter == line.chapter.id
    val trouble = app.chapterTrouble?.takeIf { it.first == line?.chapter?.id }?.second ?: state?.failed
    CardLayout(
        shown.art.back,
        cover = { w, h ->
            Box {
                Box(Modifier.awayCover(!ready)) { CardCover(shown.art.cover, e.name, w, h) { BookPlaceholder(e.book, Modifier.fillMaxSize()) } }
                CloudDisc(Modifier.align(Alignment.BottomStart).padding(4.dp))
            }
        },
        heading = { tall -> Heading(c.overline, c.title, c.subtitle, e.book.author.takeIf { c.subtitle == null }, c.facts, tall, facts(ui(R.string.online), plain(catalogName(s)))) },
        progress = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (c.finished) ThorIcon(ThorIcons.Check, null, 14.dp, Ink.Secondary)
                    c.progress?.let { ProgressLine(it, Modifier.size(160.dp, 3.dp)) }
                    Text(c.progressText.read(), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
                }
                val says = Reach.says(reach, catalogName(s))
                if (says != null) Text(reachWords(says), color = Ink.Secondary, style = TypeScale.Caption, maxLines = 3, overflow = TextOverflow.Ellipsis)
                else trouble?.let { Text(it.read(), color = Ink.WarningOnRow, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        },
        actions = { stretch ->
            // It changes by itself (a file is in, the network is back): a second tap isn't meant for what it has become.
            val tooSoon = rememberTooSoon(shown.key, ready, state?.active)
            fun go(what: () -> Unit) { if (!app.card.locked && !tooSoon()) what() }
            val touch = Modifier.focusProperties { canFocus = false }
            val read = (if (opening) ui(R.string.opening) else instead?.label ?: c.action).read()
            val download = (state?.label ?: ui(R.string.download)).read()
            val catalog = app.catalogs.list.firstOrNull { it.id == s.catalogId }
            // (Not both: a second line of buttons would push the chapters out. Its info comes from there anyway.)
            val info = !e.single && catalog != null && reach != Reach.UNREACHED
            BoxWithConstraints(Modifier.offWhen { app.card.locked }) {
                // Not enough room for the words of both and the last round one: "Download" is only its icon, until it has something to say.
                val room = !(info || reach == Reach.UNREACHED) || roomForActions(maxWidth, read, download)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        read, if (stretch) touch.weight(1f) else touch, ThorIcons.Read,
                        enabled = (instead != null || ready && line != null) && !opening,
                    ) { go { (instead?.line ?: line)?.let { app.readLine(it, e.book.id, from = app.collection) } } }
                    if (line != null) {
                        val get = { go { app.downloadChapter(line.chapter.id) } }
                        if (!room && ready && state?.label == null) RoundAction(ThorIcons.Download, download, null, get)
                        else GlassButton(download, touch, ThorIcons.Download, enabled = ready && state?.active != true, onClick = get)
                    }
                    if (reach == Reach.UNREACHED) RoundAction(ThorIcons.Refresh, stringResource(R.string.try_again), null) { go { app.scope.launch { app.follows.tryAgain(s) } } }
                    if (info && (room || state?.label == null)) RoundAction(ThorIcons.Info, stringResource(R.string.series_info), null) { go { app.seriesInfo = catalog to s.title } }
                }
            }
        },
    ) { margin, tall -> c.row?.let { FollowedRowOf(e, it, margin, if (tall) 52.dp else 56.dp) } }
}

/** Do the buttons [read] and [download] and a round one after them fit in [width], on one line? */
@Composable
private fun roomForActions(width: Dp, read: String, download: String): Boolean {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(width, read, download, density) {
        fun button(label: String, style: TextStyle) = with(density) { measurer.measure(label, style, maxLines = 1, softWrap = false).size.width.toDp() } + (18 + 20 + 8 + 18).dp
        button(read, TypeScale.Button) + button(download, TypeScale.Label) + (8 + 8 + 44 + 1).dp <= width
    }
}

/** Its lists, those that didn't come within the hour. */
internal suspend fun refreshAll(e: FollowedEntry) {
    for (s in e.series) if (reachOf(s) == Reach.READY) try {
        ThorApp.instance.follows.refresh(s)
    } catch (_: IOException) {
        // (Its catalog shows as out of reach.)
    }
}

/** Under the chapters, on the card of a file: the one that comes after it, when that one is online. (A file is one tap away in the row.) */
@Composable
internal fun FollowedNextRow(e: FollowedEntry, line: SeriesLine.File) {
    val app = ThorApp.instance
    val maps = app.mangaSeries.maps[e.key]
    val next = remember(e, line, maps) { SeriesLines.next(e.view.lines, line, maps) } as? SeriesLine.Online ?: return
    val s = e.seriesOf(next) ?: return
    val reach = reachOf(s)
    val ready = reach == Reach.READY
    val state = comingOf(e, next)
    val opening = app.openingChapter == next.chapter.id
    val trouble = app.chapterTrouble?.takeIf { it.first == next.chapter.id }?.second ?: state.failed
    val tooSoon = rememberTooSoon(next.key, ready, state.active)
    val touch = Modifier.focusProperties { canFocus = false }.offWhen { app.card.locked }
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(ui(R.string.next_which, FollowedTexts.short(next) ?: plain(next.title)).read(), color = Ink.Primary, style = TypeScale.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val away = Reach.says(reach, catalogName(s))?.first
            Text(
                (away ?: trouble ?: state.label ?: ui(R.string.on_catalog, catalogName(s))).read(), color = if (away != null || trouble != null) Ink.WarningOnRow else Ink.Secondary,
                style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        GlassButton((if (opening) ui(R.string.opening) else FollowedTexts.action(next, null)).read(), touch, ThorIcons.Read, enabled = ready && !opening) {
            if (!app.card.locked && !tooSoon()) app.readLine(next, e.book.id, from = app.collection)
        }
        GlassButton(stringResource(if (state.active) R.string.downloading else R.string.download), touch, ThorIcons.Download, enabled = ready && !state.active) {
            if (!app.card.locked && !tooSoon()) app.downloadChapter(next.chapter.id)
        }
    }
}

private val CoverShape = RoundedCornerShape(Radius.CoverSmall)

/** All its chapters in one row, around the one of the card. A tap on one that is online puts it on the card; on a file, in 3D as always. */
@Composable
internal fun FollowedRowOf(e: FollowedEntry, row: FollowedRow, margin: Dp, w: Dp) {
    val app = ThorApp.instance
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = margin), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(row.title.read(), color = Ink.Primary, style = TypeScale.Label.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, modifier = Modifier.weight(1f))
            Text(row.count.read(), color = Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1)
        }
        val state = rememberLazyListState((row.at - VOLUMES_BEFORE).coerceAtLeast(0))
        val widthPx = with(LocalDensity.current) { w.roundToPx() }
        LazyRow(
            Modifier.fillMaxWidth().padding(top = 10.dp).offWhen { app.card.locked }, state,
            contentPadding = PaddingValues(horizontal = margin), horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(row.items, key = { it.key }) { i ->
                val l = i.line
                val away = l is SeriesLine.Online && e.seriesOf(l)?.let(::reachOf) != Reach.READY
                Column(Modifier.width(w), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(w, w * 1.5f).then(if (i.current) Modifier.accentEdge(Radius.CoverSmall) else Modifier)
                            .cardTap(CoverShape) {
                                if (app.card.locked) return@cardTap
                                if (l is SeriesLine.File) {
                                    app.collection = null
                                    app.startInspect(l.book, e.name)
                                } else app.card.show(e.book.id, l.key)
                            },
                    ) {
                        when (l) {
                            is SeriesLine.File -> SmallCover(l.book, widthPx, Modifier.fillMaxSize())
                            is SeriesLine.Online -> {
                                Box(Modifier.fillMaxSize().clip(CoverShape).awayCover(away).background(Surface.Track)) { ChapterCover(e, l, widthPx, load = false) }
                                CloudDisc(Modifier.align(Alignment.BottomStart).padding(3.dp))
                            }
                        }
                        if (l.finished) FinishedDisc(Modifier.align(Alignment.TopEnd).padding(3.dp))
                    }
                    Text(
                        i.label.read(), color = if (i.shown) Ink.Primary else Ink.Tertiary, style = TypeScale.Caption.merge(TypeScale.Number),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp),
                    )
                    if (l.begun) ProgressLine(l.progress, Modifier.padding(top = 3.dp).size(w, 2.dp))
                }
            }
        }
    }
}
