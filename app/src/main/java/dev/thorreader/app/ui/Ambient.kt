package dev.thorreader.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.thorreader.app.BackgroundMotion
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.io.CustomCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The colours of the book the app is about right now ([ThorApp.ambient]): the one with the
 * gamepad's focus, being inspected, or open; and the slow drift of the background that shows them
 * ([AmbientBackground]). Main thread only. While a palette is worked out the previous one stays.
 *
 * Frames are asked for only by [drive], while something moves ([AmbientMotion]): a 20 s drift after
 * a [trigger], a 600 ms fade to a new palette. Then it ends: no timer, nothing runs between two
 * calls. With no background on screen (reading) or the app hidden, colours change at once. Only a
 * window on screen counts ([attach]): a stopped one gets no frames, so it must never be the one that
 * asks for them.
 *
 * [busy]: a book is open or inspected, so the focus moving behind it doesn't count.
 * [hold]: why the background must not drift now (a pop-up, "Still"...), or null.
 * [animate]: false when the system's animations are off: no fade either.
 * [still]: the setting as the app starts; then [settle].
 */
class Ambient(
    private val scope: CoroutineScope,
    private val busy: () -> Boolean,
    private val log: (String) -> Unit,
    private val hold: () -> String? = { null },
    private val animate: () -> Boolean = { true },
    private var still: Boolean = false,
    private var fluid: Boolean = false,
) {
    /** The current book's palette (at once; the fade is in [from] and [fade]). */
    var palette by mutableStateOf(CoverPalette.NEUTRAL)
        private set

    /** The accent of [palette], on its own: what reads it redraws only when the accent changes. */
    var accent by mutableIntStateOf(CoverPalette.NEUTRAL.accent)
        private set

    /** The palette fading out ([palette] itself when there is no fade). */
    var from by mutableStateOf(CoverPalette.NEUTRAL)
        private set

    /** 0 = [from], 1 = [palette]. This and [phase] change with every frame: read them only while drawing. */
    var fade by mutableFloatStateOf(1f)
        private set

    /** Where the drift is ([AmbientMotion.phase]). */
    var phase by mutableFloatStateOf(0f)
        private set

    /** How much of the drift shows ([AmbientMotion.drift]). Only while drawing, like [phase]. */
    var drift by mutableFloatStateOf(if (still) 0f else 1f)
        private set

    /** Fluid over the aurora, read only while drawing. */
    var fluidAlpha by mutableFloatStateOf(if (fluid) 1f else 0f)
        private set

    /** The accent as faded right now. Only while drawing, like [fade]. */
    val accentShown: Int get() = if (fade >= 1f) accent else AmbientMath.mix(from.accent, accent, fade)

    /** Changes when frames are needed again: [AmbientBackground] then calls [drive]. */
    var runId by mutableIntStateOf(0)
        private set

    /** One window's background. */
    class Host {
        /** Where it is on screen. */
        var place: LayoutCoordinates? = null
    }

    /** The background's place on screen, for the glass panels that show it again ([glassPanel]). */
    val host: LayoutCoordinates? get() = hosts.lastOrNull()?.place

    private val motion = AmbientMotion().apply { settle(still, fluid); freeze() }
    private val hosts = ArrayList<Host>(2)
    private var visible = true

    /** Why to drift once a background is on screen: the app is told it is back before its window is. */
    private var late: String? = null
    private var driver: Any? = null

    private var shown: String? = null
    private var wanted: String? = null
    private var waiting = false
    private var job: Job? = null

    /** Take [book]'s colours: at once (Inspect, opening), or once the focus has settled on it ([focus]). */
    fun show(book: Book, focus: Boolean = false) =
        request("${book.id}:${CustomCovers.frontPath(book)}", book.title, focus) { ThorApp.instance.palettes.of(book) }

    /** No book to take colours from: the neutral ones, at once. */
    fun showNone() = request("none", "no cover", focus = false) { CoverPalette.NEUTRAL }

    /** The same for a catalog's book or series with the focus; [cover]: its picture as shown (null: it has none). */
    fun showOnline(key: String, title: String, cover: Bitmap?) = request("online:$key:${cover != null}", title, focus = true) {
        if (cover == null) CoverPalette.NEUTRAL else ThorApp.instance.palettes.ofOnline(key, title, cover)
    }

    /**
     * Ask for the palette [load] gives for [key]. A new request drops the one before, so running
     * through the library works out nothing until the focus rests for [Motion.FocusDebounce] ms.
     */
    fun request(key: String, title: String, focus: Boolean, load: suspend () -> CoverPalette) {
        // Already shown or on its way (but don't let "at once" wait for the focus delay).
        if (key == wanted && (focus || !waiting)) return
        job?.cancel()
        wanted = key
        waiting = focus
        job = scope.launch {
            if (focus) {
                delay(Motion.FocusDebounce.toLong())
                waiting = false
                if (busy()) {
                    wanted = shown
                    return@launch
                }
            }
            val p = load()
            shown = key
            log("Ambient: palette '$title' (${p.kind})")
            if (p != palette) {
                change(p)
                trigger("another book")
            }
        }
    }

    private fun change(p: CoverPalette) {
        val fades = hosts.isNotEmpty() && visible && animate()
        from = if (fades) AmbientMath.mix(from, palette, fade) else p
        palette = p
        accent = p.accent
        fade = if (fades) 0f else 1f
        if (fades) {
            motion.startFade()
            wake()
        }
    }

    /** Something changed on screen: drift for 20 s from now, unless something holds the background still. */
    fun trigger(reason: String) {
        if (hosts.isEmpty() || !visible || hold() != null) return
        if (!motion.drifting) log("Ambient: run start ($reason)")
        motion.run()
        wake()
    }

    /** Fade between styles and glide the spots to or from their resting places. */
    fun settle(still: Boolean, fluid: Boolean = false) {
        if (still == this.still && fluid == this.fluid) return
        this.fluid = fluid
        if (still) stop("Still")
        this.still = still
        motion.settle(still, fluid)
        if (hosts.isNotEmpty() && visible && animate()) wake() else freeze()
    }

    /** Slow down to a stop. Only a new [trigger] starts again. */
    fun stop(reason: String) {
        if (!motion.running) return
        log("Ambient: stopped ($reason)")
        motion.stop()
    }

    /** The app or the screens went away: freeze at once, with no last frames. */
    fun hidden(reason: String) {
        visible = false
        late = null
        if (motion.running) log("Ambient: stopped ($reason)")
        freeze()
    }

    /** On screen again; a [reason] also starts a drift. */
    fun shown(reason: String? = null) {
        visible = true
        if (reason == null) return
        if (hosts.isEmpty()) late = reason else trigger(reason)
    }

    /** [host] is on screen, in a window that is not stopped (until [detach]). */
    fun attach(host: Host) {
        hosts += host
        late?.let { trigger(it) }
        late = null
    }

    fun detach(host: Host) {
        hosts -= host
        driver = null
        if (hosts.isEmpty()) {
            if (motion.running) log("Ambient: stopped (library left)")
            freeze()
        } else if (motion.active) {
            runId++ // the other window's background carries on
        }
    }

    private fun freeze() {
        motion.freeze()
        drift = motion.drift
        fluidAlpha = motion.fluidAlpha
        from = palette
        fade = 1f
    }

    private fun wake() {
        if (driver == null) runId++
    }

    /** Asks for [host]'s frames while something moves, then returns. Two backgrounds for a moment: the last one drives. */
    suspend fun drive(host: Host) {
        if (!motion.active || host !in hosts) return
        val me = Any()
        driver = me
        var last = -1L
        try {
            while (driver === me && motion.active) {
                val now = withFrameNanos { it }
                if (driver !== me) return
                if (last >= 0 && now - last < AmbientMotion.MIN_FRAME_NS) continue
                val moved = motion.drifting
                val stopped = !motion.running
                if (last >= 0) motion.step((now - last) / 1e9)
                last = now
                phase = motion.phase.toFloat()
                fade = motion.fade
                drift = motion.drift
                fluidAlpha = motion.fluidAlpha
                if (moved && !stopped && !motion.drifting) log("Ambient: run end after ${motion.ran.roundToInt()} s")
            }
            if (!motion.active) from = palette
        } finally {
            if (driver === me) driver = null
        }
    }
}

/**
 * The current book's colours drift slowly on black behind the whole library.
 * In its own layer and read only while drawing: a frame of it redraws nothing else
 * and recomposes nothing.
 */
@Composable
fun AmbientBackground(modifier: Modifier = Modifier) {
    val app = ThorApp.instance
    val host = remember { Ambient.Host() }
    AmbientDriver(host)
    Spacer(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { host.place = it }
            .graphicsLayer {}
            .drawBehind { drawIntoCanvas { AmbientPainter.draw(it.nativeCanvas, size.width, size.height, app, density) } },
    )
}

/** Gives [Ambient] its frames, and stops the drift as soon as something holds it ([ThorApp.ambientHold]). */
@Composable
private fun AmbientDriver(host: Ambient.Host) {
    val app = ThorApp.instance
    val ambient = app.ambient
    // Not while its window is stopped, even if another one of the app is on screen.
    LifecycleStartEffect(host) {
        ambient.attach(host)
        onStopOrDispose { ambient.detach(host) }
    }
    val hold = app.ambientHold()
    LaunchedEffect(hold) { if (hold != null) ambient.stop(hold) }
    val mode = app.settings.backgroundMotion
    LaunchedEffect(mode) { ambient.settle(mode == BackgroundMotion.STILL, mode == BackgroundMotion.FLUID) }
    LaunchedEffect(ambient.runId) { ambient.drive(host) }
    LaunchedEffect(Unit) {
        // Back from a book: once its cover has landed.
        snapshotFlow { app.bookAnim }.first { it == null }
        ambient.trigger("library shown")
    }
}

/**
 * Draws the aurora with dithered gradients (no visible steps in the dark parts). The shaders have a
 * radius / height of 1 and are moved and scaled by the canvas: they are made once per palette, and
 * a frame allocates nothing. Main thread only.
 */
internal object AmbientPainter {
    private class Spots(val palette: CoverPalette) {
        val paints = Array(AmbientMath.SPOTS) { i ->
            val c = AmbientMath.color(i, palette)
            Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, c, c and 0xFFFFFF, Shader.TileMode.CLAMP) }
        }
    }

    private var newer: Spots? = null
    private var older: Spots? = null

    private fun spots(p: CoverPalette): Spots {
        newer?.let { if (it.palette == p) return it }
        older?.let { if (it.palette == p) return it }
        older = newer
        return Spots(p).also { newer = it }
    }

    private val veil by lazy {
        fun black(a: Float) = AmbientMath.faded(AuroraArgb.INK_BASE, a)
        Paint(Paint.DITHER_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(black(AmbientMath.VEIL_TOP), black(AmbientMath.VEIL_MIDDLE), black(AmbientMath.VEIL_BOTTOM)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }
    }

    /** The background as it is now, [w] x [h]. */
    fun draw(c: Canvas, w: Float, h: Float, app: ThorApp, density: Float) {
        val a = app.ambient
        val drift = a.drift
        val fade = a.fade
        val phase = a.phase
        c.save()
        c.clipRect(0f, 0f, w, h)
        val fluid = a.fluidAlpha
        if (fluid < 1f) drawAurora(c, w, h, a, phase, drift, fade)
        if (fluid > 0f) {
            if (fluid < 1f) c.saveLayerAlpha(0f, 0f, w, h, (fluid * 255).toInt())
            FluidPainter.draw(c, w, h, density, phase, a.from, a.palette, fade)
            if (fluid < 1f) c.restore()
        }
        c.restore()
    }

    private fun drawAurora(c: Canvas, w: Float, h: Float, a: Ambient, phase: Float, drift: Float, fade: Float) {
        if (fade < 1f) {
            // The new picture over the old one: exactly the colours in between.
            drawSpots(c, w, h, a.from, phase, drift)
            c.saveLayerAlpha(0f, 0f, w, h, (fade * 255).toInt())
            drawSpots(c, w, h, a.palette, phase, drift)
            c.restore()
        } else {
            drawSpots(c, w, h, a.palette, phase, drift)
        }
        drawVeil(c, w, h)
    }

    /** The open book's background, frozen and see-through ([alpha]): the reader menu's glass. */
    fun drawFrozen(c: Canvas, w: Float, h: Float, app: ThorApp, alpha: Float, density: Float) {
        c.saveLayerAlpha(0f, 0f, w, h, (alpha * 255).toInt())
        val p = app.ambient.palette
        if (app.settings.backgroundMotion == BackgroundMotion.FLUID) {
            FluidPainter.draw(c, w, h, density, app.ambient.phase, p, p, 1f)
        } else {
            drawSpots(c, w, h, p, 0f, 0f)
            drawVeil(c, w, h)
        }
        c.restore()
    }

    private fun drawVeil(c: Canvas, w: Float, h: Float) {
        c.save()
        c.scale(w, h)
        c.drawRect(0f, 0f, 1f, 1f, veil)
        c.restore()
    }

    private fun drawSpots(c: Canvas, w: Float, h: Float, p: CoverPalette, phase: Float, drift: Float) {
        val paints = spots(p).paints
        c.drawColor(AuroraArgb.INK_BASE)
        for (i in 0 until AmbientMath.SPOTS) {
            val r = AmbientMath.radius(i, phase, drift) * maxOf(w, h)
            c.save()
            c.translate(AmbientMath.x(i, phase, drift) * w, AmbientMath.y(i, phase, drift) * h)
            c.scale(r, r)
            c.drawRect(-1f, -1f, 1f, 1f, paints[i])
            c.restore()
        }
    }
}

/**
 * While this (or something in it) has the focus, the app takes the colours of [book]'s cover, and the
 * card on the bottom screen is about [card] (for a stacked series: the volume it is at).
 */
fun Modifier.ambientFocus(book: Book, card: Book = book): Modifier =
    whileFocused("${book.id}:${card.id}:${CustomCovers.frontPath(book)}") {
        ThorApp.instance.ambient.show(book, focus = true)
        ThorApp.instance.card.follow(card.id)
    }

/** Runs [action] when this gets the focus, and again if [key] changes while it has it. */
fun Modifier.whileFocused(key: Any?, action: () -> Unit): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(action)
    LaunchedEffect(focused, key) { if (focused) current() }
    onFocusChanged { focused = it.hasFocus }
}
