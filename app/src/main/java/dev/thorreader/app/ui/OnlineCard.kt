package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.SeriesLine
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.facts
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.opds.FollowStore
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A series' list is asked for once the card has stayed on it this long: running through the shelf asks for nothing. */
internal const val REST_MS = 800L

/**
 * The bottom screen's card of an item of the Online shelf: "Read", from where the reader is in it, "Add to library", and "Download all"
 * for what the library hasn't, the same files as in its collection, after a question. It asks the catalog only, never a lookup service: a
 * series with books in the library whose volumes aren't known here is for its collection to download. Touch only, like the card of a book ([LiveCardPanel]).
 */
@Composable
internal fun OnlineCard(i: OnlineItem, art: CardArt.Art) = if (i.series) SeriesCard(i, art) else CatalogBookCard(i, art)

@Composable
private fun SeriesCard(i: OnlineItem, art: CardArt.Art) {
    val app = ThorApp.instance
    val index = app.online
    val books = app.card.books
    var rested by remember(i.key) { mutableStateOf(false) }
    LaunchedEffect(i.key) {
        delay(REST_MS)
        rested = true
    }
    // (In a list: null is an answer too.)
    val owned by produceState<List<Book>?>(null, i.item, books, index.links.size) {
        value = withContext(Dispatchers.Default) { index.fromSeries(i.item.catalog, i.item.entry.title, books) }
    }
    val name = owned?.let { OnlinePick.nameOf(it) }
    // As in its collection, but only what is here already.
    val known = if (name != null) rememberKnownSeries(name, books, offered = true, lookUp = false) else null
    // The catalog's list: from memory if it was asked for lately. Another item: a request on its way is dropped.
    val catalog = rememberCatalogSeries(i.item, books, ask = rested && !index.offline, known = true)
    val offer = catalog.offer?.takeIf { owned != null && (name == null || known != null) }
    val worked by produceState<Pair<OnlinePick, Boolean>?>(null, i.key, owned, books, known, offer) {
        val mine = owned ?: return@produceState
        if (name != null && known == null) return@produceState // in a moment
        value = withContext(Dispatchers.Default) { OnlinePick.of(mine, books, known, offer) to (offer != null) }
    }
    val pick = worked?.first
    val entries = app.card.followed.orEmpty()
    val followed = remember(entries, i.key) { FollowedShelf.find(entries, i.item)?.first }
    val gets = pick?.gets ?: emptyList()
    val got = rememberGetState(gets)
    val error = catalog.error
    val state = got.takeIf { worked?.second == true && offer != null }
    val main = OnlineMain.series(
        i.item.catalog.name, state, error != null, index.offline, owned = followed != null || pick?.name != null || pick?.at != null, sure = pick?.sure == true,
    )
    // Where the reader is in it: as the library has it, or would have it.
    val preview by produceState<FollowStore.Preview?>(null, i.key, offer, books, known, followed == null) {
        val list = index.chaptersKnown(i.item)
        value = if (followed != null || offer == null || list == null) null else app.follows.preview(i.item, list, books, known?.map)
    }
    val action = followed?.action(::reachOf)
    val line = action?.line ?: preview?.view?.current?.takeIf { it is SeriesLine.File || preview?.entryOf(it as SeriesLine.Online) != null }
    val opening = app.openingChapter?.let { id -> id == (line as? SeriesLine.Online)?.chapter?.id } == true ||
        app.openingOnline != null && app.openingOnline == (line as? SeriesLine.Online)?.let { i.item.catalog.id + "|" + it.chapter.baseId }
    val read = if (followed != null) OnlineRead.followed(action, opening)
    else line?.takeIf { preview?.readable == true }?.let { OnlineRead.new(it, opening, index.offline) }
    // The question goes when what it was about does: another item, number of files or button, the card off or dark.
    val current = app.card.online?.item?.key == i.key
    val asking = remember(i.key, main, current, app.card.locked, app.cardDark) { mutableStateOf<OnlineAsk?>(null) }
    CardOf(
        i, art, main, coming(i),
        library = if (followed != null && followed.files.isEmpty()) ui(R.string.in_your_library)
        else pick?.library ?: (if (i.count > 0) ui(R.string.in_your_library_count, ShelfItems.booksLabel(i.count)) else ui(R.string.not_in_your_library)),
        failed = state?.failed,
        trouble = when {
            index.offline -> null
            error != null -> OnlineTexts.trouble(i.item.catalog.name, error).first
            else -> null
        },
        retry = catalog.retry, asking = asking, download = catalog::download,
        read = read,
        onRead = {
            if (followed != null) action?.let { app.readLine(it.line, followed.book.id) }
            else when (val l = line) {
                is SeriesLine.File -> app.openBookAnimated(l.book.id, again = l.finished)
                is SeriesLine.Online -> preview?.entryOf(l)?.let { app.readOnline(i.item, it) }
                null -> Unit
            }
        },
        onAdd = { app.follows.add(i.item) },
        note = if (preview?.readable == false) ui(R.string.download_only) else if (read?.add == true) ui(R.string.add_help) else null,
        said = line?.let { l -> (l as? SeriesLine.Online)?.let { app.chapterTrouble?.takeIf { t -> t.first == l.chapter.id }?.second ?: troubleOf(i.item.catalog.id + "|" + l.chapter.baseId) } }
            ?: troubleOf(i.key),
        facts = listOfNotNull(index.chaptersKnown(i.item)?.count(FollowRules::isChapter)?.takeIf { it > 0 }?.let { uiCount(if ((followed?.view ?: preview?.view)?.lines?.any { l -> l.place?.first == MangaUnits.Kind.VOLUME } == true) R.plurals.volumes else R.plurals.chapters, it) }),
    ) {
        when (main.act) {
            OnlineMain.Act.DOWNLOAD -> OnlineAsk.of(got.ready, i.title)?.let { asking.value = it } ?: catalog.download(got.ready)
            OnlineMain.Act.OPEN -> if (followed != null) app.collection = followed.name else pick?.open()
            OnlineMain.Act.BROWSE -> browseSeries(i)
            OnlineMain.Act.NONE -> Unit
        }
    }
}

private fun troubleOf(key: String): UiText? = ThorApp.instance.onlineTrouble?.takeIf { it.first == key }?.second

@Composable
private fun CatalogBookCard(i: OnlineItem, art: CardArt.Art) {
    val app = ThorApp.instance
    val coming = coming(i)
    val main = OnlineMain.book(OnlineTexts.download(i.item.entry), i.owned, coming, app.online.offline)
    val readable = StreamLogic.readable(i.item.entry)
    val entries = app.card.followed.orEmpty()
    val followed = remember(entries, i.key) { FollowedShelf.find(entries, i.item) }
    val line = followed?.second as? SeriesLine.Online
    val key = app.online.chapterKey(i.item.catalog, i.item.entry)
    val opening = app.openingOnline == key || (line != null && app.openingChapter == line.chapter.id)
    val read = when {
        i.owned || !readable -> null
        line != null -> OnlineRead.followed(FollowedAction(line, FollowedTexts.action(line, null), followed.first.seriesOf(line)?.let(::reachOf) == Reach.READY), opening)
        else -> OnlineRead.book(opening, app.online.offline)
    }
    CardOf(
        i, art, main, coming, ui(if (i.owned || line != null) R.string.in_your_library else R.string.not_in_your_library), app.online.failed[i.key], null, {},
        read = read, onRead = { if (line != null) app.readLine(line, followed.first.book.id) else app.readOnline(i.item, i.item.entry) },
        note = if (readable) null else ui(R.string.download_only), said = line?.let { l -> app.chapterTrouble?.takeIf { it.first == l.chapter.id }?.second } ?: troubleOf(key),
    ) {
        when (main.act) {
            OnlineMain.Act.DOWNLOAD -> app.online.download(i.item)
            OnlineMain.Act.OPEN -> openInLibrary(i, app.card.books)
            else -> Unit
        }
    }
}

/**
 * [trouble]: the catalog can't be reached, with a button for [retry]. [asking]: the question that has the place of the
 * buttons, and [download] its yes. [act]: the [main] button's. [read]: "Read" is the main one, and that comes after it. [note]: under the
 * buttons. [said]: why it didn't open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardOf(
    i: OnlineItem, art: CardArt.Art, main: OnlineMain, coming: Coming?, library: UiText, failed: UiText?, trouble: UiText?, retry: () -> Unit,
    asking: MutableState<OnlineAsk?>? = null, download: (List<SeriesPage.Get>) -> Unit = {},
    read: OnlineRead? = null, onRead: () -> Unit = {}, onAdd: () -> Unit = {}, note: UiText? = null, said: UiText? = null, facts: List<UiText> = emptyList(), act: () -> Unit,
) {
    val app = ThorApp.instance
    val ask = asking?.value
    val e = i.item.entry
    // It changes by itself (the catalog answers, a file is in): a second tap isn't meant for what it has become.
    val tooSoon = rememberTooSoon(i.key, main.act, ask, read?.label, read?.add)
    val touch = Modifier.focusProperties { canFocus = false }
    fun go(what: () -> Unit) { if (!app.card.locked && !tooSoon()) what() }
    val buttons: @Composable (Boolean) -> Unit = { stretch ->
        if (ask != null) Question(
            ask, stretch, cancel = { asking.value = null },
            yes = {
                asking.value = null
                download(ask.gets)
            },
        ) else FlowRow(
            Modifier.offWhen { app.card.locked }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            // "Read" and "Add to library", then the rest under them.
            maxItemsInEachRow = if (read?.add == true) 2 else Int.MAX_VALUE,
        ) {
            val icon = when (main.act) {
                OnlineMain.Act.DOWNLOAD -> ThorIcons.Downloads
                OnlineMain.Act.OPEN -> ThorIcons.Library
                OnlineMain.Act.BROWSE -> ThorIcons.Contents
                OnlineMain.Act.NONE -> null
            }
            if (read == null) PrimaryButton(main.label.read(), if (stretch) touch.weight(1f) else touch, icon, enabled = main.enabled) { go(act) }
            else {
                PrimaryButton(read.label.read(), touch, ThorIcons.Read, enabled = read.enabled) { go(onRead) }
                if (read.add) GlassButton(stringResource(R.string.add_to_library), touch, ThorIcons.Add) { go(onAdd) }
                // (Its list is one tap away, on the shelf: no third button for that.)
                if (main.act != OnlineMain.Act.BROWSE && (main.act != OnlineMain.Act.NONE || coming != null)) GlassButton(main.label.read(), touch, icon, enabled = main.enabled) { go(act) }
            }
            if (trouble != null) RoundAction(ThorIcons.Refresh, stringResource(R.string.try_again), null) { go(retry) }
            if (i.series) RoundAction(ThorIcons.Info, stringResource(R.string.series_info), null) {
                if (!app.card.locked) app.seriesInfo = i.item.catalog to e.title
            }
        }
    }
    CardLayout(
        art.back,
        cover = { w, h ->
            CardCover(art.cover, i.title, w, h) {
                Box(Modifier.fillMaxSize().background(Surface.RowOnBase), contentAlignment = Alignment.Center) { ThorIcon(ThorIcons.Online, null, 32.dp, Ink.Tertiary) }
            }
        },
        heading = { tall ->
            Heading(
                facts(ui(R.string.online), plain(i.item.catalog.name))!!, i.title, i.alias?.takeIf { i.count > 0 }?.let { stringResource(R.string.online_alias, it) },
                e.authors.joinToString(", ").ifBlank { null }, if (i.series) facts else listOfNotNull(OnlineTexts.format(e)?.let(::plain)), tall,
                online = if (read != null) ui(R.string.readable_online) else null,
            )
        },
        progress = {
            if (ask != null) Text(ask.question.read(), color = Ink.Primary, style = TypeScale.Body, maxLines = 3, overflow = TextOverflow.Ellipsis)
            else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(library.read(), Modifier.weight(1f, fill = false), color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    coming?.let { ComingPart(it, Ink.Secondary) }
                }
                val (text, warning) = when {
                    app.online.offline -> ui(R.string.offline) to false
                    trouble != null -> trouble to true
                    said != null -> said to true
                    failed != null -> failed to true
                    else -> null to false
                }
                text?.let { Text(it.read(), color = if (warning) Ink.WarningOnRow else Ink.Tertiary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        },
        // A series has three: they need the whole width, under the cover.
        actions = { stretch -> if (stretch || !i.series) buttons(stretch) },
    ) { margin, tall ->
        Column(Modifier.padding(horizontal = margin), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!tall && i.series) buttons(false)
            if (note != null) Text(note.read(), color = Ink.Secondary, style = TypeScale.Caption, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val about = e.summary?.trim()?.ifEmpty { null }
            if (about != null || note == null) Description(about, scrolls = false, Modifier)
        }
    }
}

/** "Cancel" first: it is under the finger that has just pressed "Download all". */
@Composable
private fun Question(ask: OnlineAsk, stretch: Boolean, cancel: () -> Unit, yes: () -> Unit) {
    val app = ThorApp.instance
    val answer = rememberAnswer(ask)
    val button = Modifier.focusProperties { canFocus = false }
    Row(Modifier.offWhen { app.card.locked }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassButton(stringResource(R.string.cancel), if (stretch) button.weight(1f) else button) { answer(cancel) }
        PrimaryButton(ask.yes.read(), if (stretch) button.weight(1f) else button, ThorIcons.Downloads) { answer(yes) }
    }
}

/** For the buttons of a card's question [ask]: the double tap that brought it answers nothing, and one here answers once. */
@Composable
internal fun rememberAnswer(ask: Any): (() -> Unit) -> Unit {
    val app = ThorApp.instance
    val tooSoon = rememberTooSoon(ask)
    var answered by remember(ask) { mutableStateOf(false) }
    return { what ->
        if (!answered && !app.card.locked && !tooSoon()) {
            answered = true
            what()
        }
    }
}
