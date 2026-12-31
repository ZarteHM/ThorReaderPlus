package dev.thorreader.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.thorreader.app.R
import dev.thorreader.app.Screen
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.BlankUnit
import dev.thorreader.app.engine.ReaderSession
import kotlinx.coroutines.delay

/** Only touches on this window start a new idle period. */
internal class PanelLight {
    private val wake = WakeTouch()
    var dark by mutableStateOf(false)
        private set
    var idle by mutableStateOf<Int?>(0)
        private set
    private var gesture = 0

    fun touch(down: Boolean, up: Boolean): Boolean {
        val taken = wake.takes(down, up, dark)
        if (down) {
            dark = false
            idle = null
        }
        if (up) idle = ++gesture
        return taken
    }

    fun appeared() {
        dark = false
        if (idle != null) idle = ++gesture
    }

    fun expire(period: Int) {
        if (period == idle) dark = true
    }
}

/** MainActivity is already on screen. Once released, only a new handover can offer it again. */
internal enum class TopControls {
    RELEASE, WAIT, SHOW;

    companion object {
        fun of(enabled: Boolean, reading: Boolean, yielded: Boolean, lookingUp: Boolean, animating: Boolean, busy: Boolean) = when {
            lookingUp || yielded -> RELEASE
            animating -> WAIT
            !enabled || !reading -> RELEASE
            busy -> WAIT
            else -> SHOW
        }
    }
}

internal enum class PanelAccess(val menu: Boolean, val close: Boolean, val read: Boolean) {
    MENU(true, false, false), OVERLAY(false, true, false), OPENING(true, true, false), READY(true, true, true);

    companion object {
        fun of(menu: Boolean, overlay: Boolean, ready: Boolean) = when {
            menu -> MENU
            overlay -> OVERLAY
            !ready -> OPENING
            else -> READY
        }
    }
}

@Composable
internal fun ReadingPanel(screen: Screen, light: PanelLight) {
    val app = ThorApp.instance
    val session = app.session ?: return
    val rotation = app.settings.mode.contentRotation
    key(session, rotation) {
        DisposableEffect(light) {
            light.appeared()
            onDispose { }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val idle = light.idle
        val dark = light.dark
        // Always composed, the test inside: an effect behind an "if" here made the next state read its slot (crash).
        LaunchedEffect(light, idle, dark, lifecycle) {
            if (idle == null || dark) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(15_000)
                light.expire(idle)
            }
        }
        val opacity by animateFloatAsState(
            if (light.dark) 0f else 1f, tween(if (light.dark) CardLight.FADE_OUT_MS else CardLight.FADE_IN_MS),
            label = "reading controls",
        )
        Box(Modifier.fillMaxSize().background(Color.Black).alpha(opacity)) {
            if (opacity > 0f) {
                if (rotation == 0f) {
                    Buttons(session, screen)
                } else {
                    RotatedBox(rotation) { Buttons(session, screen) }
                }
            }
        }
    }
}

@Composable
private fun Buttons(session: ReaderSession, screen: Screen) {
    val app = ThorApp.instance
    val settings = app.settings
    val menu = app.menuScreen != null
    val view = session.pagination?.views?.getOrNull(session.viewIndex)
    val access = PanelAccess.of(
        menu, session.words.active || session.links.active || session.next.open || session.scrubScreen != null,
        view != null && session.error == null && session.instead == null,
    )
    val gap = Arrangement.spacedBy(12.dp)
    val dim = if (access.read) 1f else 0.4f
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize(), verticalArrangement = gap) {
            Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = gap) {
                PanelButton(stringResource(if (menu) R.string.panel_close_menu else R.string.panel_menu), access.menu) {
                    app.toggleMenu(screen)
                }
                PanelButton(stringResource(R.string.panel_free_screen), true) { app.freeControlsScreen() }
                PanelButton(stringResource(R.string.close_book), access.close) { app.closeBookAnimated("reading controls") }
            }
            Row(Modifier.fillMaxWidth().height(56.dp), horizontalArrangement = gap) {
                PanelButton(stringResource(R.string.tile_contents), access.read) {
                    session.marksPanel.show(MarksPanel.Opener.PANEL, pad = false)
                }
                val marked = session.bookmarkHere
                PanelButton((if (marked) "✓  " else "") + stringResource(R.string.tile_bookmark), access.read) {
                    if (session.bookmarkHere) session.removeBookmarks("reading controls")
                    else view?.let { session.setBookmark(it.units.indexOfFirst { u -> u !is BlankUnit }.coerceAtLeast(0), "reading controls") }
                }
            }
            if (session.reflowable || session.scrolling) {
                Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
                    if (session.reflowable) {
                        val pt = settings.fontFor(screen)
                        Text(stringResource(R.string.text_size), Modifier.alpha(dim), color = Ink.Primary, style = TypeScale.Body)
                        PanelButton("A−", access.read) { settings.updateFontFor(screen, pt - 1f) }
                        Text(stringResource(R.string.points, pt.toInt().toString()), Modifier.alpha(dim), color = Ink.Primary, style = TypeScale.Body)
                        PanelButton("A+", access.read) { settings.updateFontFor(screen, pt + 1f) }
                    } else PanelButton(stringResource(R.string.zoom), access.read) { session.scrollZoom.cycle() }
                }
            }
            if (view != null) {
                ScrubTrack(session, Modifier.alpha(dim), inMenu = false, interactive = access.read, panel = true) {
                    session.endScrub(true)
                }
            }
            Row(Modifier.fillMaxWidth().weight(1f).heightIn(min = 160.dp), horizontalArrangement = gap) {
                val rtl = session.book.rtl
                for (next in listOf(rtl, !rtl)) {
                    PanelButton(stringResource(if (next) R.string.next else R.string.panel_previous), access.read) {
                        if (next) session.forward() else session.back()
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.PanelButton(label: String, enabled: Boolean, action: () -> Unit) {
    val shape = RoundedCornerShape(Radius.Tile)
    Box(
        Modifier.weight(1f).fillMaxHeight().alpha(if (enabled) 1f else 0.4f)
            .clip(shape).background(Surface.Row).border(1.dp, Glass.Hairline, shape)
            .then(if (enabled) Modifier.tapOnly(action) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Ink.Primary, style = TypeScale.Body, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
    }
}
