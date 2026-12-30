package dev.thorreader.app.ui

import dev.thorreader.app.engine.CoverPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The aurora's picture and timing as plain numbers (no Android, unit-tested): three round spots of
 * light on black under a dark veil. Everything is a share of the screen as the reader sees it (the
 * box it is drawn in is already turned for the mode), so the light is top right in every mode.
 */
object AmbientMath {
    const val SPOTS = 3
    /** The lightest spot ([CoverPalette.bg2]). */
    const val LIGHT = 1

    /** How far a spot drifts from its place, as a share of the screen. */
    const val DRIFT = 0.09f
    const val SWELL = 0.12f

    /** The veil's black at the top, the middle and the bottom. */
    const val VEIL_TOP = 0.30f
    const val VEIL_MIDDLE = 0.36f
    const val VEIL_BOTTOM = 0.80f

    private val X = floatArrayOf(0.30f, 0.78f, 0.50f)
    private val Y = floatArrayOf(0.30f, 0.22f, 0.95f)
    private val RADIUS = floatArrayOf(0.65f, 0.60f, 0.60f)
    private val ALPHA = floatArrayOf(1f, 1f, 0.85f)
    private val PERIOD = doubleArrayOf(52.0, 60.0, 46.0)
    private val START_X = doubleArrayOf(0.0, 2.1, 4.2)
    private val START_Y = doubleArrayOf(1.6, 3.7, 5.8)
    private val START_SIZE = doubleArrayOf(0.8, 2.9, 5.0)

    /** All three periods fit in this many seconds: the phase starts over there without a jump. */
    const val CYCLE = 17_940.0

    private fun wave(i: Int, phase: Float, start: Double): Float = sin(phase * 2 * PI / PERIOD[i] + start).toFloat()

    /** Spot [i]'s centre across, 0..1 of the width; [drift] 0 = at its own place ("Still"), 1 = drifting. */
    fun x(i: Int, phase: Float, drift: Float): Float = X[i] + DRIFT * drift * wave(i, phase, START_X[i])

    /** The same down the screen, 0..1 of the height. */
    fun y(i: Int, phase: Float, drift: Float): Float = Y[i] + DRIFT * drift * wave(i, phase, START_Y[i])

    /** Its radius, as a share of the longer side. */
    fun radius(i: Int, phase: Float, drift: Float): Float = RADIUS[i] * (1f + SWELL * drift * wave(i, phase, START_SIZE[i]))

    /** Its colour in the middle; it fades evenly to nothing at the radius. */
    fun color(i: Int, p: CoverPalette): Int {
        val c = when (i) { 0 -> p.bg1; 1 -> p.bg2; else -> p.bg3 }
        return (c and 0xFFFFFF) or ((ALPHA[i] * 255).roundToInt() shl 24)
    }

    fun veil(y: Float): Float =
        if (y < 0.5f) VEIL_TOP + (VEIL_MIDDLE - VEIL_TOP) * y * 2 else VEIL_MIDDLE + (VEIL_BOTTOM - VEIL_MIDDLE) * (y - 0.5f) * 2

    /** What the background shows at ([x], [y]), 0..1 of a [w] x [h] screen. For the tests: the app draws it with shaders. */
    fun colorAt(p: CoverPalette, x: Float, y: Float, w: Float, h: Float, phase: Float = 0f, drift: Float = 0f): Int {
        var c = AuroraArgb.INK_BASE
        for (i in 0 until SPOTS) {
            val d = hypot((x - x(i, phase, drift)) * w, (y - y(i, phase, drift)) * h) / (radius(i, phase, drift) * max(w, h))
            c = AuroraArgb.over(faded(color(i, p), 1f - min(d, 1f)), c)
        }
        return AuroraArgb.over(faded(0xFF000000.toInt(), veil(y)), c)
    }

    /** [argb] with its alpha times [k]. */
    fun faded(argb: Int, k: Float): Int = (argb and 0xFFFFFF) or (((argb ushr 24) * k).roundToInt().coerceIn(0, 255) shl 24)

    /** Between colours [a] ([t] = 0) and [b] ([t] = 1). */
    fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val x = a ushr shift and 0xFF
            val y = b ushr shift and 0xFF
            return (x + (y - x) * t).roundToInt().coerceIn(0, 255) shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    /** The palette on screen when the fade from [a] to [b] is at [t]: a new fade can start from it with no jump. */
    fun mix(a: CoverPalette, b: CoverPalette, t: Float): CoverPalette = when {
        t >= 1f || a == b -> b
        t <= 0f -> a
        else -> b.copy(
            bg1 = mix(a.bg1, b.bg1, t), bg2 = mix(a.bg2, b.bg2, t), bg3 = mix(a.bg3, b.bg3, t),
            accent = mix(a.accent, b.accent, t), accent2 = mix(a.accent2, b.accent2, t),
        )
    }
}

/**
 * The clockwork of the background: a drift that starts, slows down and stops by itself, and the
 * fade between two palettes. It has no timer: someone calls [step] for each frame while [active],
 * and asks for no frame at all once it isn't. Pure, unit-tested.
 */
class AmbientMotion {
    /** Seconds drifted so far. Kept from one run to the next, so nothing jumps. */
    var phase = 0.0
        private set

    /** Seconds since this run started. */
    var ran = 0.0
        private set

    /** The palette fade, 0..1 with its curve. */
    val fade: Float get() = if (fadeAt >= 1.0) 1f else Motion.ContentEasing.transform(fadeAt.toFloat())

    /** How much of the drift shows: 1 = all of it ("Gentle"), 0 = every spot at its own place ("Still"). */
    val drift: Float get() = ((1 - cos(PI * sway)) / 2).toFloat()

    /** Crossfade the two pictures independently of the book colours. */
    val fluidAlpha: Float get() = ((1 - cos(PI * blend)) / 2).toFloat()

    private var blend = 0.0
    private var blendTo = 0.0
    private var sway = 1.0
    private var swayTo = 1.0
    private var left = 0.0
    private var level = 0.0
    private var stopping = false
    private var fadeAt = 1.0

    val drifting: Boolean get() = left > 0 || level > 0
    /** Drifting and not told to [stop]. */
    val running: Boolean get() = drifting && !stopping
    val active: Boolean get() = drifting || fadeAt < 1 || sway != swayTo || blend != blendTo

    /** Drift for [Motion.AmbientRun] from now; already drifting: the end moves back. */
    fun run() {
        if (!drifting) ran = 0.0
        left = RUN
        stopping = false
    }

    /** Slow down and stop within [Motion.AmbientStop]. */
    fun stop() {
        left = 0.0
        stopping = true
    }

    fun startFade() {
        fadeAt = 0.0
    }

    /** The spots glide to their own places ([still]) or back into the drift, as long as a fade takes. */
    fun settle(still: Boolean, fluid: Boolean = false) {
        blendTo = if (fluid) 1.0 else 0.0
        swayTo = if (still) 0.0 else 1.0
    }

    /** Stop where it is, with no more frames; a fade and a glide jump to their end. */
    fun freeze() {
        blend = blendTo
        sway = swayTo
        left = 0.0
        level = 0.0
        fadeAt = 1.0
    }

    /** [seconds] have passed (a long gap - no frames for a while - counts as a short one). */
    fun step(seconds: Double) {
        val dt = seconds.coerceIn(0.0, MAX_STEP)
        if (drifting) {
            left = (left - dt).coerceAtLeast(0.0)
            // Up in a second, down over the last three.
            level = if (stopping) level - dt / STOP else min(level + dt / RISE, left / FALL)
            level = level.coerceIn(0.0, 1.0)
            if (level < 1e-6 && left <= 0) level = 0.0
            phase = (phase + dt * speed) % AmbientMath.CYCLE
            ran += dt
        }
        if (fadeAt < 1) fadeAt = min(1.0, fadeAt + dt / FADE)
        sway = approach(sway, swayTo, dt / FADE)
        blend = approach(blend, blendTo, dt / FADE)
    }

    private fun approach(value: Double, target: Double, step: Double): Double {
        return value + (target - value).coerceIn(-step, step)
    }

    /** 0..1, with soft ends. */
    val speed: Double get() = (1 - cos(PI * level)) / 2

    companion object {
        private const val RUN = Motion.AmbientRun / 1000.0
        private const val RISE = Motion.AmbientRise / 1000.0
        private const val FALL = Motion.AmbientFall / 1000.0
        private const val STOP = Motion.AmbientStop / 1000.0
        private const val FADE = Motion.Palette / 1000.0
        const val MAX_STEP = 0.1

        /** At most 30 updates a second, at 60 or 120 Hz (a little under 1/30 s: frames aren't exact). */
        const val MIN_FRAME_NS = 29_000_000L
    }
}
