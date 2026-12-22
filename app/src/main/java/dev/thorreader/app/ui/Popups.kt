package dev.thorreader.app.ui

import android.os.SystemClock
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The pop-ups in the centre of the library (PLAN.md "Pop-ups"). Menus next to their button: MenuPopup.

/**
 * A glass panel in the centre, over the darkened library; a tap outside is [onClose]. With the gamepad
 * one of its controls has the focus from the start ([panelStart], else [PanelHeader]'s Close), and the
 * d-pad stays in it.
 */
@Composable
internal fun PopupPanel(
    onClose: () -> Unit,
    maxWidth: Dp = 640.dp,
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val focus = rememberPanelFocus()
    CompositionLocalProvider(LocalPanelFocus provides focus) {
        Box(
            Modifier
                .fillMaxSize()
                .onFocusChanged { focus.inside = it.hasFocus }
                .popupFocus()
                .background(Glass.PopupVeil)
                .tapOnly { onClose() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .padding(12.dp)
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Panel))
                    .tapOnly {}
                    .then(modifier),
                verticalArrangement = Arrangement.spacedBy(spacing),
                content = content,
            )
        }
    }
}

/**
 * A double press, or a double tap, must not answer what the first one has only just brought: the question in
 * its place, the next book, the keyboard. [at] is true for a moment after [since]. Times in ms. Pure, unit-tested.
 */
internal class TooSoon(private val since: Long) {
    fun at(now: Long): Boolean = now - since < MOMENT

    companion object {
        const val MOMENT = 400L
    }
}

/** True for a moment after this comes on screen, and again when one of [keys] changes ([TooSoon]). */
@Composable
internal fun rememberTooSoon(vararg keys: Any?): () -> Boolean {
    val t = remember(*keys) { TooSoon(SystemClock.uptimeMillis()) }
    return { t.at(SystemClock.uptimeMillis()) }
}

/** A panel's title, and its round Close button. [startOnClose]: the gamepad starts there. */
@Composable
internal fun PanelHeader(title: String, onClose: () -> Unit, startOnClose: Boolean = false, closeLabel: String = "Close") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        PopupFocusAnchor()
        Text(title, color = Ink.Primary, style = TypeScale.TitleS, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        RoundIconButton(ThorIcons.Close, closeLabel, Modifier.panelClose().then(if (startOnClose) Modifier.panelStart() else Modifier), onClick = onClose)
    }
}

/** The buttons under a panel's content, always on screen: a quiet one on the left, the main one on the right. */
@Composable
internal fun PanelFooter(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Surface.Divider))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

/** A [PopupPanel] whose content scrolls between its title and its [footer]. */
@Composable
internal fun OverlayPanel(
    title: String,
    onClose: () -> Unit,
    /** Stays put above the scrolling content (e.g. Settings' tabs). */
    header: (@Composable () -> Unit)? = null,
    /** A new key starts the content scrolled to the top (e.g. another tab). */
    scrollKey: Any? = null,
    maxWidth: Dp = 640.dp,
    /** Nothing in the content is marked with [panelStart]. */
    startOnClose: Boolean = false,
    /** Stays put under it. */
    footer: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    PopupPanel(onClose, maxWidth) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = if (header != null) 4.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelHeader(title, onClose, startOnClose)
            header?.invoke()
        }
        key(scrollKey) {
            val scroll = rememberScrollState()
            KeepRingInView(before = ScrollFade, after = ScrollFade) {
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .then(if (footer != null) Modifier.scrollFade(scroll) else Modifier)
                        .verticalScroll(scroll)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content() }
            }
        }
        footer?.let { PanelFooter(content = it) }
    }
}

/** Marks the Close button of the panel around. */
@Composable
private fun Modifier.panelClose(): Modifier = LocalPanelFocus.current?.let { focusRequester(it.close) } ?: this

/** How far the content fades at an edge. */
internal val ScrollFade = 20.dp

/** Before `verticalScroll([state])`: the content fades out at the edge where there is more of it. */
internal fun Modifier.scrollFade(state: ScrollState): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val h = ScrollFade.toPx()
        val from = size.height - h
        val top = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), 0f, h)
        val bottom = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), from, size.height)
        onDrawWithContent {
            drawContent()
            if (state.canScrollBackward) drawRect(top, size = Size(size.width, h), blendMode = BlendMode.DstIn)
            if (state.canScrollForward) drawRect(bottom, Offset(0f, from), Size(size.width, h), blendMode = BlendMode.DstIn)
        }
    }
