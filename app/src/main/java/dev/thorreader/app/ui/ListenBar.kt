package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.Screen
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.appLocale
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.listen.Listener
import dev.thorreader.app.listen.SleepChoice
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.delay

/** The bar and the room it takes at the bottom of a page: 40 dp, 4 dp from the edge. */
val ListenRoom = 44.dp

/** While listening, a touch this near a page's side turns it (elsewhere it chooses a sentence). */
val ListenEdge = 32.dp

/** How far beside a sentence a touch still means it. */
val ListenSlop = 8.dp

private val BarWidth = 216.dp
private const val DIM_AFTER_MS = 6000L
internal const val DIMMED = 0.45f

/** Behind the bar's buttons. */
internal fun barColor(theme: PageTheme): Color = if (theme == PageTheme.NIGHT) Glass.Opaque else HouseStyle.Background

/** The time left once the bar is dimmed: the page's own ink, at least 4.5:1 there on every theme (dimmed white was near 2:1). */
internal fun dimmedTime(theme: PageTheme): Color = theme.ink

/** "1×", "1.25×". */
fun speedLabel(speed: Float): UiText = ui(R.string.times, UiText.Decimal(Math.round(speed * 100) / 100.0, most = 2))

/** "Book (French)", "Device (English)". */
fun voiceLanguageLabel(device: Boolean, language: java.util.Locale, names: java.util.Locale): UiText =
    ui(if (device) R.string.voice_device else R.string.voice_book, language.getDisplayLanguage(names))

/** Is the listening bar on [screen]? The bottom one in the book modes, else the one with the pages. */
fun listenBarOn(screen: Screen, mode: dev.thorreader.app.ReadingMode): Boolean =
    screen == if (mode == dev.thorreader.app.ReadingMode.TOP) Screen.TOP else Screen.BOTTOM

/**
 * The bar in its place on a page screen: at the bottom, in the middle; under the right-hand page when
 * the screen shows two (never over the left one's number).
 */
@Composable
fun ListenBarOverlay(session: ReaderSession, view: PageView?, screen: Screen) {
    val app = ThorApp.instance
    val mode = app.settings.mode
    if (!session.barShown || !listenBarOn(screen, mode)) return
    val two = !mode.isBook && !session.scrolling && view != null && !view.wide && view.units.size == 2
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.Bottom) {
        if (two) Box(Modifier.weight(1f))
        Box(Modifier.weight(1f).padding(bottom = 4.dp), contentAlignment = Alignment.BottomCenter) {
            // A narrow page: its number stays free (on the left in right-to-left books).
            val side = if (two) 44.dp else 0.dp
            val rtl = session.book.rtl
            Box(Modifier.padding(start = if (rtl) side else 0.dp, end = if (rtl) 0.dp else side)) {
                if (session.find.on) FindBar(session.find) else ListenBar(session.listen)
            }
        }
    }
}

@Composable
private fun ListenBar(listen: Listener) {
    val app = ThorApp.instance
    val night = app.settings.theme == PageTheme.NIGHT
    val message = listen.message
    // Dimmed after a while of reading along (burn-in): one wait, nothing runs after it.
    var dimmed by remember { mutableStateOf(false) }
    val quiet = listen.playing && listen.following && message == null && !listen.speedsOpen
    LaunchedEffect(quiet, listen.touches) {
        dimmed = false
        if (quiet) {
            delay(DIM_AFTER_MS)
            dimmed = true
        }
    }
    val icon = if (night) Ink.Icon else Ink.Primary
    val timer = listen.sleepChoice
    // The time left stays readable: drawn over the dimmed bar, not in it.
    val timeOver = dimmed && quiet && timer != SleepChoice.OFF
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (listen.speedsOpen) SpeedAndTimer(listen, readerGlass(true, app.settings.theme))
        Box {
            Row(
                Modifier
                    .width(BarWidth)
                    .height(40.dp)
                    .alpha(if (dimmed) DIMMED else 1f)
                    .clip(HouseStyle.Shape)
                    .background(barColor(app.settings.theme))
                    // A touch between the buttons isn't one on the page.
                    .tapOnly { listen.barTouched() }
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val play: @Composable () -> Unit = {
                    val ended = message?.ended == true
                    BarButton(
                        if (listen.playing) ThorIcons.Pause else ThorIcons.Play, stringResource(if (listen.playing) R.string.pause else R.string.play), 40.dp, if (ended) Ink.Disabled else icon,
                    ) { listen.playPause() }
                }
                when {
                    message != null -> {
                        play()
                        val color = if (message.warning) Ink.WarningOnRow else icon
                        Row(
                            Modifier.weight(1f).fillMaxHeight().then(if (message.opens) Modifier.tapOnly { listen.mainButton() } else Modifier)
                                .padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                stringResource(message.text), Modifier.weight(1f, fill = false), color = color,
                                style = TypeScale.LabelS, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                            if (message.opens) Text(" ›", color = color, style = TypeScale.LabelS, maxLines = 1)
                        }
                    }
                    !listen.following -> {
                        play()
                        Row(
                            Modifier.weight(1f).fillMaxHeight().tapOnly { listen.returnToAudio() },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        ) {
                            ThorIcon(ThorIcons.BackToAudio, null, 18.dp, icon)
                            Text(stringResource(R.string.back_to_audio), Modifier.weight(1f, fill = false), color = icon, style = TypeScale.LabelS, maxLines = 2)
                        }
                    }
                    else -> {
                        BarButton(ThorIcons.PrevChapter, stringResource(R.string.previous_sentence), 40.dp, icon) { listen.previous() }
                        play()
                        BarButton(ThorIcons.NextChapter, stringResource(R.string.next_sentence), 40.dp, icon) { listen.next() }
                        val left = listen.sleepMinutes
                        val says = speedAndTimerSpoken(timer, left)
                        Column(
                            Modifier.width(48.dp).fillMaxHeight().tapOnly {
                                val open = !listen.speedsOpen
                                listen.barTouched()
                                listen.speedsOpen = open
                            }.semantics { contentDescription = says },
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                        ) {
                            SpeedAndTime(listen, icon, if (timeOver) Color.Transparent else icon)
                        }
                    }
                }
                BarButton(ThorIcons.Close, stringResource(R.string.stop_listening), 40.dp, icon) { listen.stop("bar") }
            }
            // (At the same place: before "Stop listening". No touch, and nothing said twice.)
            if (timeOver) Column(
                Modifier.align(Alignment.CenterEnd).padding(end = 44.dp).width(48.dp).clearAndSetSemantics {},
                horizontalAlignment = Alignment.CenterHorizontally,
            ) { SpeedAndTime(listen, Color.Transparent, dimmedTime(app.settings.theme)) }
        }
    }
}

/** On the speed button: the speed, and what is left of the sleep timer under it. */
@Composable
private fun SpeedAndTime(listen: Listener, speed: Color, time: Color) {
    val style = TypeScale.Caption.merge(TypeScale.Number)
    val timer = listen.sleepChoice
    Text(speedLabel(ThorApp.instance.settings.listenSpeed).read(), color = speed, style = style, maxLines = 1)
    if (timer != SleepChoice.OFF) {
        Text(if (timer == SleepChoice.CHAPTER) timer.short.read() else stringResource(R.string.minutes, listen.sleepMinutes), color = time, style = style, maxLines = 1, softWrap = false)
    }
}

@Composable
internal fun BarButton(icon: ImageVector, what: String, width: Dp, tint: Color, onClick: () -> Unit) =
    Box(Modifier.width(width).fillMaxHeight().tapOnly(onClick), contentAlignment = Alignment.Center) { ThorIcon(icon, what, 20.dp, tint) }

@Composable
private fun speedAndTimerSpoken(timer: SleepChoice, minutes: Int): String = when (timer) {
    SleepChoice.OFF -> stringResource(R.string.speed_and_timer)
    SleepChoice.CHAPTER -> stringResource(R.string.speed_and_timer_chapter)
    else -> pluralStringResource(R.plurals.speed_and_timer_left, minutes, minutes)
}

/** Under the timer's choices in the reader menu: when it will stop, or null when it is off. */
fun sleepHelp(timer: SleepChoice, minutes: Int): UiText? = when (timer) {
    SleepChoice.OFF -> null
    SleepChoice.CHAPTER -> ui(R.string.sleep_help_chapter)
    else -> ui(R.string.sleep_help_minutes, minutes)
}

/** The panel over the bar: the speeds, then the sleep timer. */
@Composable
private fun SpeedAndTimer(listen: Listener, glass: GlassKind) {
    // (A touch between the pills isn't one on the page.)
    Column(Modifier.width(BarWidth).glassPanel(glass, RoundedCornerShape(Radius.Popup)).tapOnly {}.padding(Space.XS)) {
        Pills(Settings.LISTEN_SPEEDS, ThorApp.instance.settings.listenSpeed, { speedLabel(it).read() }) { listen.changeSpeed(it) }
        Text(stringResource(R.string.sleep_timer), Modifier.padding(horizontal = Space.S), color = Ink.Secondary, style = TypeScale.Caption)
        Pills(SleepChoice.entries, listen.sleepChoice, { it.short.read() }, { if (it == SleepChoice.CHAPTER) 1.6f else 1f }) { listen.chooseSleep(it) }
    }
}

@Composable
private fun <T> Pills(choices: List<T>, now: T, name: @Composable (T) -> String, weight: (T) -> Float = { 1f }, onChoose: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        choices.forEach { s ->
            val chosen = s == now
            Box(
                Modifier.weight(weight(s)).fillMaxHeight().padding(vertical = 3.dp).clip(HouseStyle.Shape)
                    .background(if (chosen) ChipColors.On else Color.Transparent).tapOnly { onChoose(s) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name(s), color = if (chosen) ChipColors.OnText else Ink.Primary,
                    style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1, softWrap = false,
                )
            }
        }
    }
}

/**
 * Marks the sentence being read over a page's picture of [picture] pixels, drawn in [shown]: a marker
 * pen on Paper and Sepia, a dark glow behind the letters on Night.
 */
fun DrawScope.drawListenLines(listen: Listener, unit: PageUnit, p: Pagination, theme: PageTheme, picture: Size, shown: Rect) {
    drawMarkedLines(listen.linesOn(unit, p), theme, picture, shown)
}

/** The bar for listening or searching is on the page: it has its own room there. */
val ReaderSession.barShown: Boolean get() = listen.on || find.on

/** A marker pen over [lines] (pixels of the page's picture), [strength] 0..1. */
internal fun DrawScope.drawMarkedLines(lines: List<Rect>, theme: PageTheme, picture: Size, shown: Rect, strength: Float = 1f) {
    if (lines.isEmpty()) return
    val k = shown.width / picture.width
    val out = 2.dp.toPx()
    val round = CornerRadius(3.dp.toPx())
    // One shape for all the lines: where two of them touch, the colour isn't laid twice.
    val shape = Path()
    for (r in lines) {
        shape.addRoundRect(
            RoundRect(shown.left + r.left * k - out, shown.top + r.top * k, shown.left + r.right * k + out, shown.top + r.bottom * k, round),
        )
    }
    drawPath(shape, theme.listenMark, alpha = strength, blendMode = if (theme == PageTheme.NIGHT) BlendMode.Screen else BlendMode.Multiply)
}

private val PageTheme.listenMark: Color
    get() = when (this) {
        PageTheme.PAPER -> Color(0xFFFFE08A)
        PageTheme.SEPIA -> Color(0xFFFFE29A)
        PageTheme.NIGHT -> Color(0xFF40320A)
    }
