package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A series' list is asked for once the card has stayed on it this long: running through the shelf asks for nothing. */
internal const val REST_MS = 800L

/**
 * The bottom screen's card of an item of the Online shelf: what the library has of it, and "Download all" for the
 * rest, the same files as in its collection, after a question. It asks the catalog only, never a lookup service: a
 * series with books in the library whose list isn't known here is for its collection to look up. Touch only, like the card of a book ([LiveCardPanel]).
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
    // The catalog's list: from memory if it was asked for lately. Another item: a request on its way is dropped. Not
    // asked for when the button is "Open in library" whatever it says.
    val useful = owned?.isEmpty() == true || known?.listed == true
    val catalog = rememberCatalogSeries(i.item, books, ask = rested && useful && !index.offline, known = true)
    val offer = catalog.offer?.takeIf { owned != null && (name == null || known != null) }
    val worked by produceState<Pair<OnlinePick, Boolean>?>(null, i.key, owned, books, known, offer) {
        val mine = owned ?: return@produceState
        if (name != null && known == null) return@produceState // in a moment
        value = withContext(Dispatchers.Default) { OnlinePick.of(mine, books, known, offer) to (offer != null) }
    }
    val pick = worked?.first
    val gets = pick?.gets ?: emptyList()
    val got = rememberGetState(gets)
    val error = catalog.error.takeIf { useful }
    val state = got.takeIf { worked?.second == true && offer != null }
    val main = OnlineMain.series(
        i.item.catalog.name, state, error != null, index.offline, owned = pick?.name != null || pick?.at != null, sure = pick?.sure == true,
    )
    // The question goes when what it was about does: another item, number of files or button, the card off or dark.
    val current = app.card.online?.item?.key == i.key
    val asking = remember(i.key, main, current, app.card.locked, app.cardDark) { mutableStateOf<OnlineAsk?>(null) }
    CardOf(
        i, art, main, coming(i),
        library = pick?.library ?: (if (i.count > 0) ui(R.string.in_your_library_count, ShelfItems.booksLabel(i.count)) else ui(R.string.not_in_your_library)),
        failed = state?.failed,
        trouble = when {
            index.offline -> null
            error != null -> OnlineTexts.trouble(i.item.catalog.name, error).first
            else -> null
        },
        retry = catalog.retry, asking = asking, download = catalog::download,
    ) {
        when (main.act) {
            OnlineMain.Act.DOWNLOAD -> OnlineAsk.of(got.ready, i.title)?.let { asking.value = it } ?: catalog.download(got.ready)
            OnlineMain.Act.OPEN -> pick?.open()
            OnlineMain.Act.BROWSE -> browseSeries(i)
            OnlineMain.Act.NONE -> Unit
        }
    }
}

@Composable
private fun CatalogBookCard(i: OnlineItem, art: CardArt.Art) {
    val app = ThorApp.instance
    val coming = coming(i)
    val main = OnlineMain.book(OnlineTexts.download(i.item.entry), i.owned, coming, app.online.offline)
    CardOf(i, art, main, coming, ui(if (i.owned) R.string.in_your_library else R.string.not_in_your_library), app.online.failed[i.key], null, {}) {
        when (main.act) {
            OnlineMain.Act.DOWNLOAD -> app.online.download(i.item)
            OnlineMain.Act.OPEN -> openInLibrary(i, app.card.books)
            else -> Unit
        }
    }
}

/**
 * [trouble]: the catalog can't be reached, with a button for [retry]. [asking]: the question that has the place of the
 * buttons, and [download] its yes. [act]: the [main] button's.
 */
@Composable
private fun CardOf(
    i: OnlineItem, art: CardArt.Art, main: OnlineMain, coming: Coming?, library: UiText, failed: UiText?, trouble: UiText?, retry: () -> Unit,
    asking: MutableState<OnlineAsk?>? = null, download: (List<SeriesPage.Get>) -> Unit = {}, act: () -> Unit,
) {
    val app = ThorApp.instance
    val ask = asking?.value
    val e = i.item.entry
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
                e.authors.joinToString(", ").ifBlank { null }, if (i.series) emptyList() else listOfNotNull(OnlineTexts.format(e)?.let(::plain)), tall,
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
                    failed != null -> failed to true
                    else -> null to false
                }
                text?.let { Text(it.read(), color = if (warning) Ink.WarningOnRow else Ink.Tertiary, style = TypeScale.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        },
        actions = { stretch ->
            // It changes by itself (the catalog answers, a file is in): a second tap isn't meant for what it has become.
            val tooSoon = rememberTooSoon(i.key, main.act, ask)
            if (ask != null) Question(
                ask, stretch, cancel = { asking.value = null },
                yes = {
                    asking.value = null
                    download(ask.gets)
                },
            ) else Row(Modifier.offWhen { app.card.locked }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    main.label.read(), (if (stretch) Modifier.weight(1f) else Modifier).focusProperties { canFocus = false },
                    when (main.act) {
                        OnlineMain.Act.DOWNLOAD -> ThorIcons.Downloads
                        OnlineMain.Act.OPEN -> ThorIcons.Library
                        OnlineMain.Act.BROWSE -> ThorIcons.Contents
                        OnlineMain.Act.NONE -> null
                    },
                    enabled = main.enabled,
                ) { if (!app.card.locked && !tooSoon()) act() }
                if (trouble != null) RoundAction(ThorIcons.Refresh, stringResource(R.string.try_again), null) { if (!app.card.locked && !tooSoon()) retry() }
                if (i.series) RoundAction(ThorIcons.Info, stringResource(R.string.series_info), null) {
                    if (!app.card.locked) app.seriesInfo = i.item.catalog to e.title
                }
            }
        },
    ) { margin, _ -> Description(e.summary?.trim()?.ifEmpty { null }, scrolls = false, Modifier.padding(horizontal = margin)) }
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
