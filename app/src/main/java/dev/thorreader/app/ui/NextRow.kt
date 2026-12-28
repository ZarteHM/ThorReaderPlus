package dev.thorreader.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The place kept for [NextRow] at the bottom of the card. */
internal val NEXT_HEIGHT = 44.dp

/** The book whose next files were seen coming in, while its card is only dark: "In your library now." is still to be read. Main thread. */
private var seenOn: Long? = null

private class Worked(val next: NextUp, val looked: Boolean)

/**
 * At the bottom of a library book's card: what a catalog has after [book] in its series, and a button to download it.
 * Empty until the catalog has answered, and when nothing follows. It asks that catalog only, never a lookup service,
 * once the card has rested [REST_MS]. Touch only: with the gamepad, the same files are in the series' collection.
 */
@Composable
internal fun NextRow(book: Book, place: NextPlace) {
    val app = ThorApp.instance
    val index = app.online
    val item = place.item
    if (app.catalogs.list.none { it.id == item.catalog.id }) return // removed since
    val books = app.card.books
    // Not while the card fades out, for the next book or to black.
    val awake = app.card.book?.id == book.id && !app.cardDark
    var rested by remember(awake) { mutableStateOf(false) }
    LaunchedEffect(awake) {
        if (!awake) return@LaunchedEffect
        delay(REST_MS)
        rested = true
    }
    val known = rememberKnownSeries(place.series, books, offered = true, lookUp = false)
    val catalog = rememberCatalogSeries(item, books, ask = awake && rested && !index.offline, known = true)
    val offer = catalog.offer
    val key = seriesKey(place.series)
    val lookUp = app.settings.lookupOnline
    val worked by produceState<Worked?>(null, books, known, offer, lookUp, app.mangaSeries.maps.containsKey(key)) {
        if (known == null || offer == null) return@produceState
        val up = withContext(Dispatchers.Default) {
            SeriesPage.of(place.series, books, known.map, known.list, offer)?.let { NextUp.of(it, book.id, known.map) } ?: NextUp.NONE
        }
        value = Worked(up, looked = up.unsure && (!lookUp || app.mangaSeries.looked(place.series)))
    }
    val next = worked?.next
    val state = rememberGetState(next?.gets ?: emptyList())
    var seen by remember { mutableStateOf(seenOn == book.id) }
    LaunchedEffect(state.active) {
        if (!state.active) return@LaunchedEffect
        seen = true
        seenOn = book.id
    }
    DisposableEffect(Unit) { onDispose { if (!app.cardDark && seenOn == book.id) seenOn = null } }
    // From "Try again" to the answer.
    var trying by remember { mutableStateOf(false) }
    LaunchedEffect(catalog.error, next != null) { if (catalog.error != null || next != null) trying = false }
    val line = NextLine.of(
        item.catalog.name, next, state, catalog.error != null, index.offline, seen, trying,
        looked = worked?.looked == true, open = app.collection?.let(::seriesKey) == key,
    )
    // The question goes when what it was about does: the number of files, what the button does, the card locked or dark.
    val asking = remember(state.ready.size, state.active, line?.act, line?.enabled, awake, app.card.locked) { mutableStateOf<NextAsk?>(null) }
    val ask = asking.value
    val shown = animateFloatAsState(if (line != null) 1f else 0f, tween(Motion.Content, easing = Motion.ContentEasing), label = "next")
    // It comes and changes by itself: a tap just after isn't meant for it.
    val tooSoon = rememberTooSoon(line?.act, line?.button, line?.enabled, ask)
    if (line == null) return
    val still = Modifier.focusProperties { canFocus = false }
    Row(
        Modifier.fillMaxSize().graphicsLayer { alpha = shown.value },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // What the last "Read" here said, until something else is asked.
        val first = next?.gets?.firstOrNull()
        val trouble = app.onlineTrouble?.takeIf { ask == null && line.read != null && it.first == first?.key }?.second
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (line.done) ThorIcon(ThorIcons.Check, null, 14.dp, Ink.Secondary)
                Text(
                    (ask?.question ?: line.text).read(), color = if (line.act == NextLine.Act.RETRY) Ink.Secondary else Ink.Primary,
                    style = TypeScale.Label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            (if (ask != null) ask.range else trouble ?: line.detail)?.let {
                Text(
                    it.read(), color = if (ask == null && (line.warning || trouble != null)) Ink.WarningOnRow else Ink.Secondary,
                    style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (ask != null) {
            val answer = rememberAnswer(ask)
            Row(Modifier.offWhen { app.card.locked }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassButton(ask.yes.read(), still, ThorIcons.Downloads) {
                    answer {
                        asking.value = null
                        catalog.download(ask.gets)
                    }
                }
                // On the right: under the finger that has just pressed "Download 6".
                GlassButton(stringResource(R.string.cancel), still.widthIn(min = 120.dp)) { answer { asking.value = null } }
            }
        } else if (line.button != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (line.read != null && first != null) {
                val opening = app.openingOnline == first.key
                GlassButton(
                    (if (opening) ui(R.string.opening) else line.read).read(), still.offWhen { app.card.locked }, ThorIcons.Read, enabled = line.reads && !opening,
                ) { if (!app.card.locked && !tooSoon()) app.readOnline(item, first.entry) }
            }
            GlassButton(
                line.button.read(),
                still.offWhen { app.card.locked }.then(line.spoken?.read()?.let { s -> Modifier.semantics { contentDescription = s } } ?: Modifier),
                when (line.act) {
                    NextLine.Act.RETRY -> ThorIcons.Refresh
                    NextLine.Act.OPEN -> ThorIcons.Contents
                    else -> ThorIcons.Downloads
                },
                enabled = line.enabled,
            ) {
                if (app.card.locked || tooSoon()) return@GlassButton
                when (line.act) {
                    NextLine.Act.DOWNLOAD -> state.ready.let { if (it.size > 1) asking.value = NextAsk(it.toList(), next?.range(it) ?: plain("")) else catalog.download(it) }
                    NextLine.Act.RETRY -> {
                        trying = true
                        catalog.retry()
                    }
                    NextLine.Act.OPEN -> app.openCollection(place.series, book)
                    NextLine.Act.NONE -> Unit
                }
            }
        }
    }
}
