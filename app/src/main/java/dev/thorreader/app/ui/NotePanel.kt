package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.thorreader.app.AccentMath
import dev.thorreader.app.Dir
import dev.thorreader.app.PageTheme
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.LinkTarget
import dev.thorreader.app.engine.PageColors
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.read
import dev.thorreader.app.ui
import kotlinx.coroutines.launch

/** How far beside a link a touch still means it. */
val LinkSlop = 12.dp

/** The outline of the link chosen, over a page's picture of [picture] pixels, drawn in [shown]. */
internal fun DrawScope.drawLinkOutline(links: BookLinkReader, unit: PageUnit, p: Pagination, theme: PageTheme, picture: Size, shown: Rect) {
    val lines = links.outlinesOn(unit, p)
    if (lines.isEmpty()) return
    val k = shown.width / picture.width
    val out = 3.dp.toPx()
    val stroke = Stroke(2.dp.toPx())
    // A cover's accent can be as pale as the paper: the ink of the page then.
    val accent = accentArgb()
    val color = if (AccentMath.contrast(accent, theme.paper.toArgb()) >= SEEN) Color(accent) else theme.ink
    for (r in lines) {
        drawRoundRect(
            color, Offset(shown.left + r.left * k - out, shown.top + r.top * k - out), Size(r.width * k + 2 * out, r.height * k + 2 * out),
            CornerRadius(4.dp.toPx()), stroke,
        )
    }
}

/** Over the pages: a note or a web address, where it doesn't cover its link; else a few words at the bottom. */
@Composable
internal fun BoxScope.NoteHost(session: ReaderSession, screen: Screen, mode: ReadingMode) {
    val links = session.links
    val panel = links.panel
    val place = links.place
    if (panel == null || place == null) {
        val words = (if (links.asks) ui(R.string.link_ask) else links.message ?: return).read()
        if (screen == links.messageOn) HouseBadge(words, Modifier.align(Alignment.BottomCenter).padding(bottom = if (session.barShown) 50.dp else 36.dp), maxLines = 4)
        return
    }
    // A touch anywhere else closes it, on both screens, and turns nothing.
    Box(Modifier.fillMaxSize().presses(links.gate)) {
        Box(
            Modifier.fillMaxSize()
                .background(if (mode.isBook && screen == place.screen) Color(readerVeil(readerGlass(true, ThorApp.instance.settings.theme))) else Color.Transparent)
                .touchCloses(links.gate, links::close),
        )
        if (screen == place.screen) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val beside = place.side == NotePlace.Side.LEFT || place.side == NotePlace.Side.RIGHT
                Box(
                    Modifier
                        .align(
                            when (place.side) {
                                NotePlace.Side.MIDDLE -> Alignment.Center
                                NotePlace.Side.LEFT -> Alignment.CenterStart
                                NotePlace.Side.RIGHT -> Alignment.CenterEnd
                                NotePlace.Side.TOP -> Alignment.TopCenter
                                NotePlace.Side.BOTTOM -> Alignment.BottomCenter
                            },
                        )
                        .widthIn(max = if (beside) maxWidth / 2 else maxWidth)
                        .heightIn(max = maxHeight * place.room),
                    contentAlignment = Alignment.Center,
                ) { key(panel) { NotePanel(session, panel, screen, wide = place.side == NotePlace.Side.TOP || place.side == NotePlace.Side.BOTTOM) } }
            }
        }
    }
}

/** The warm filter of the pages, over the whole panel (solid, of this [corner]). */
internal fun Modifier.warmed(tint: Color, corner: Dp): Modifier =
    if (tint == Color.Unspecified) this
    else drawWithContent {
        drawContent()
        drawRoundRect(tint, cornerRadius = CornerRadius(corner.toPx()), blendMode = BlendMode.Modulate)
    }

/** [wide]: over or under its link, where height is short: as wide as the screen, with its buttons beside the title. */
@Composable
private fun NotePanel(session: ReaderSession, panel: LinkTarget, screen: Screen, wide: Boolean) {
    val app = ThorApp.instance
    val links = session.links
    fun pressed(act: () -> Unit) { if (links.gate.click()) act() }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    // The size of the text on this screen: 1 point is 1/72 inch, 1 dp 1/160.
    val size = with(density) { (app.settings.fontFor(screen) * 160f / 72f).dp.toSp() }
    val line = with(density) { size.toPx() * LINE }
    DisposableEffect(panel) {
        val mine: (Boolean, Boolean) -> Unit = { down, held ->
            val by = if (down) line else -line
            scope.launch { if (held) scroll.scrollBy(by) else scroll.animateScrollBy(3 * by) }
        }
        links.scroller = mine
        onDispose { if (links.scroller === mine) links.scroller = null }
    }
    BoxWithConstraints(Modifier.padding(12.dp).widthIn(max = if (wide) Dp.Unspecified else 360.dp).fillMaxWidth()) {
        val narrow = maxWidth < 300.dp
        val oneRow = wide && maxWidth >= 440.dp
        val web = panel as? LinkTarget.Web
        val many = links.spots.size > 1 && links.index >= 0
        val act: @Composable () -> Unit = {
            if (web != null) GlassButton(stringResource(if (links.copied) R.string.copied else R.string.copy_link)) { pressed(links::copy) }
            else if (links.chosen != null) GlassButton(stringResource(R.string.go_to_note)) { pressed(links::follow) }
        }
        Column(
            Modifier.fillMaxWidth()
                .warmed(PageColors.warmth(app.settings.warmFilter), Radius.Panel)
                // (Under the glass: the words of the page showed through it, behind the note's.)
                .background(Ink.Base, RoundedCornerShape(Radius.Panel))
                .glassPanel(readerGlass(true, app.settings.theme), RoundedCornerShape(Radius.Panel)).tapOnly {}
                // (No focus ring: each button of the gamepad has its own role here, see ThorApp.handleNoteKey.)
                .focusProperties { canFocus = false },
        ) {
            Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(
                    if (panel is LinkTarget.Note) panel.title.read() else stringResource(R.string.web_link), Modifier.weight(1f), color = Ink.Primary, style = TypeScale.TitleS,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (oneRow) {
                    if (many) Around(links, session.book.rtl, ::pressed)
                    act()
                }
                RoundIconButton(ThorIcons.Close, stringResource(R.string.close)) { pressed(links::close) }
            }
            val most = with(density) { (TypeScale.Body.lineHeight.toDp() * WEB_LINES) + 24.dp }
            Column(
                Modifier.weight(1f, fill = false).then(if (web != null) Modifier.heightIn(max = most) else Modifier)
                    .scrollFade(scroll).verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (web != null) Text(web.address, color = Ink.Primary, style = TypeScale.Body)
                if (panel is LinkTarget.Note) {
                    val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = size, lineHeight = LINE.em)
                    remember(panel) { panel.text.split("\n\n") }.forEach { Text(it, color = Ink.Primary, style = style) }
                }
            }
            if (!oneRow && (many || links.chosen != null || web != null)) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
                    if (narrow) {
                        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                            if (many) Around(links, session.book.rtl, ::pressed)
                            act()
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (many) Around(links, session.book.rtl, ::pressed)
                            Spacer(Modifier.weight(1f))
                            act()
                        }
                    }
                }
            }
        }
    }
}

/** The links before and after, on the side they are on for the d-pad. */
@Composable
private fun Around(links: BookLinkReader, rtl: Boolean, pressed: (() -> Unit) -> Unit) {
    val i = links.index
    val last = links.spots.lastIndex
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (dir in listOf(Dir.LEFT, Dir.RIGHT)) {
            val to = LinkPick.step(i, last + 1, dir, rtl)
            RoundIconButton(
                if (dir == Dir.LEFT) ThorIcons.PrevChapter else ThorIcons.NextChapter, stringResource(if (to >= i && i < last) R.string.next_link else R.string.previous_link),
                enabled = to != i,
            ) { pressed { links.step(dir) } }
            if (dir == Dir.LEFT) Text(stringResource(R.string.n_of_total, i + 1, last + 1), color = Ink.Secondary, style = TypeScale.LabelS.merge(TypeScale.Number), maxLines = 1)
        }
    }
}

private const val LINE = 1.35f

/** The least contrast at which an outline shows. */
private const val SEEN = 1.8
private const val WEB_LINES = 6
