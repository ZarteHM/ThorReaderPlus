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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thorreader.app.PageTheme
import dev.thorreader.app.Screen
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.PageView
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.listen.ListenMessage
import dev.thorreader.app.listen.Listener
import kotlinx.coroutines.delay

/** The bar and the room it takes at the bottom of a page: 40 dp, 4 dp from the edge. */
val ListenRoom = 44.dp

/** While listening, a touch this near a page's side turns it (elsewhere it chooses a sentence). */
val ListenEdge = 32.dp

/** How far beside a sentence a touch still means it. */
val ListenSlop = 8.dp

private val BarWidth = 216.dp
private const val DIM_AFTER_MS = 6000L
private const val DIMMED = 0.45f

/** "1×", "1.25×". */
fun speedLabel(speed: Float): String = "%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.') + "×"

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
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (listen.speedsOpen) SpeedPills(readerGlass(true, app.settings.theme)) { listen.changeSpeed(it) }
        Row(
            Modifier
                .width(BarWidth)
                .height(40.dp)
                .alpha(if (dimmed) DIMMED else 1f)
                .clip(HouseStyle.Shape)
                .background(if (night) Glass.Opaque else HouseStyle.Background)
                // A touch between the buttons isn't one on the page.
                .tapOnly { listen.barTouched() }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val play: @Composable () -> Unit = {
                val ended = message == ListenMessage.END
                BarButton(
                    if (listen.playing) ThorIcons.Pause else ThorIcons.Play, if (listen.playing) "Pause" else "Play", 40.dp, if (ended) Ink.Disabled else icon,
                ) { listen.playPause() }
            }
            when {
                message != null -> {
                    play()
                    Text(
                        message.text, Modifier.weight(1f).padding(horizontal = 2.dp),
                        color = if (message == ListenMessage.MISSING || message == ListenMessage.BROKEN) Ink.WarningOnRow else icon,
                        style = TypeScale.LabelS, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                !listen.following -> {
                    play()
                    Row(
                        Modifier.weight(1f).fillMaxHeight().tapOnly { listen.returnToAudio() },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    ) {
                        ThorIcon(ThorIcons.BackToAudio, null, 18.dp, icon)
                        Text("Back to audio", color = icon, style = TypeScale.LabelS, maxLines = 1)
                    }
                }
                else -> {
                    BarButton(ThorIcons.PrevChapter, "Previous sentence", 40.dp, icon) { listen.previous() }
                    play()
                    BarButton(ThorIcons.NextChapter, "Next sentence", 40.dp, icon) { listen.next() }
                    Box(
                        Modifier.width(48.dp).fillMaxHeight().tapOnly {
                            listen.barTouched()
                            listen.speedsOpen = !listen.speedsOpen
                        }.semantics { contentDescription = "Playback speed" },
                        contentAlignment = Alignment.Center,
                    ) { Text(speedLabel(app.settings.listenSpeed), color = icon, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1) }
                }
            }
            BarButton(ThorIcons.Close, "Stop listening", 40.dp, icon) { listen.stop("bar") }
        }
    }
}

@Composable
internal fun BarButton(icon: ImageVector, what: String, width: Dp, tint: Color, onClick: () -> Unit) =
    Box(Modifier.width(width).fillMaxHeight().tapOnly(onClick), contentAlignment = Alignment.Center) { ThorIcon(icon, what, 20.dp, tint) }

@Composable
private fun SpeedPills(glass: GlassKind, onChoose: (Float) -> Unit) {
    val now = ThorApp.instance.settings.listenSpeed
    Row(Modifier.width(BarWidth).height(28.dp).glassPanel(glass, HouseStyle.Shape), verticalAlignment = Alignment.CenterVertically) {
        Settings.LISTEN_SPEEDS.forEach { s ->
            val chosen = s == now
            Box(
                Modifier.weight(1f).fillMaxHeight().padding(vertical = 3.dp).clip(HouseStyle.Shape)
                    .background(if (chosen) ChipColors.On else Color.Transparent).tapOnly { onChoose(s) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    speedLabel(s), color = if (chosen) ChipColors.OnText else Ink.Primary,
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
