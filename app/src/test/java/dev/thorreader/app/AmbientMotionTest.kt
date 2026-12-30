package dev.thorreader.app

import androidx.compose.runtime.BroadcastFrameClock
import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.engine.Lab
import dev.thorreader.app.ui.Ambient
import dev.thorreader.app.ui.AmbientMath
import dev.thorreader.app.ui.AmbientMotion
import dev.thorreader.app.ui.AuroraArgb
import dev.thorreader.app.ui.FocusBands
import dev.thorreader.app.ui.FocusRing
import dev.thorreader.app.ui.GlassKind
import dev.thorreader.app.ui.GlassMath
import dev.thorreader.app.ui.readerVeil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** The moving background: when it asks for frames, where the light is, and that text reads on it. */
class AmbientMotionTest {
    private val frame = 1 / 30.0

    /** Steps until nothing moves; the seconds it took. */
    private fun AmbientMotion.finish(): Double {
        var t = 0.0
        while (active) {
            step(frame)
            t += frame
            check(t < 60) { "never stops" }
        }
        return t
    }

    // ---- the clockwork ---------------------------------------------------------------------------

    @Test
    fun aRunLastsTwentySecondsWithSoftEnds() {
        val m = AmbientMotion()
        assertFalse(m.active)
        m.run()
        var last = 0.0
        var speed = 0.0
        var top = 0.0
        while (m.active) {
            m.step(frame)
            assertTrue(m.phase >= last)
            assertTrue("speed jumps from $speed to ${m.speed}", abs(m.speed - speed) < 0.1)
            last = m.phase
            speed = m.speed
            top = max(top, speed)
        }
        assertEquals(1.0, top, 1e-9)
        assertEquals(0.0, m.speed, 1e-9)
        assertEquals(20.0, m.ran, 0.1)
        assertEquals(18.0, m.phase, 0.3) // a second up and three down count for half
        // Stopped: more steps change nothing.
        m.step(1.0)
        assertEquals(last, m.phase, 0.0)
    }

    @Test
    fun aNewBookDuringARunMovesTheEndBack() {
        val m = AmbientMotion()
        m.run()
        repeat(30 * 19) { m.step(frame) } // slowing down already
        assertTrue(m.speed < 0.5)
        val at = m.phase
        m.run()
        assertEquals(at, m.phase, 0.0)
        assertEquals(20.0, m.finish(), 0.1)
        assertEquals(39.0, m.ran, 0.2)
    }

    @Test
    fun aStopTakesLessThanAThirdOfASecondAndTheNextRunGoesOnFromThere() {
        val m = AmbientMotion()
        m.run()
        repeat(90) { m.step(frame) }
        m.stop()
        assertTrue(m.drifting)
        assertFalse(m.running)
        assertTrue(m.finish() <= 0.34)
        val at = m.phase
        m.run()
        m.step(frame)
        assertTrue(m.phase - at in 0.0..frame)
        // Told to stop before its first frame: nothing to slow down.
        AmbientMotion().apply { run(); stop(); assertFalse(active) }
    }

    @Test
    fun aLongGapWithoutFramesDoesNotJump() {
        val m = AmbientMotion()
        m.run()
        repeat(60) { m.step(frame) }
        val at = m.phase
        m.step(3600.0)
        assertTrue(m.phase - at <= AmbientMotion.MAX_STEP + 1e-9)
        assertTrue(m.running)
    }

    @Test
    fun theFadeTakes600MsAndFreezeEndsEverything() {
        val m = AmbientMotion()
        m.startFade()
        assertEquals(0f, m.fade, 0f)
        assertFalse(m.drifting)
        assertEquals(0.6, m.finish(), 0.04)
        assertEquals(1f, m.fade, 0f)
        assertEquals(0.0, m.phase, 0.0) // a fade is not a drift
        m.run()
        m.startFade()
        m.step(frame)
        m.freeze()
        assertFalse(m.active)
        assertEquals(1f, m.fade, 0f)
    }

    // ---- frames asked for ------------------------------------------------------------------------

    private class Rig(val scope: CoroutineScope) {
        val clock = BroadcastFrameClock()
        val host = Ambient.Host()
        var hold: String? = null
        var animations = true
        val log = ArrayList<String>()
        val a = Ambient(scope, { false }, { log += it }, { hold }, { animations })
        var now = 0L
        private var job: Job? = null
        private var seenRun = -1

        /** What [dev.thorreader.app.ui.AmbientBackground] does: a new run id starts `drive` again. */
        private suspend fun compose() {
            if (a.runId == seenRun) return
            seenRun = a.runId
            job?.cancelAndJoin()
            job = scope.launch(clock, CoroutineStart.UNDISPATCHED) { a.drive(host) }
        }

        /** Runs [seconds] of a 60 Hz screen; how many frames were asked for, and how many changed the picture. */
        suspend fun play(seconds: Double): Pair<Int, Int> {
            var asked = 0
            var changed = 0
            repeat((seconds * 60).toInt()) {
                compose()
                now += 16_666_667
                if (clock.hasAwaiters) {
                    asked++
                    val before = a.phase to a.fade
                    clock.sendFrame(now)
                    yield()
                    if (before != a.phase to a.fade) changed++
                }
            }
            return asked to changed
        }

        suspend fun book(n: Int) {
            a.request("$n", "Book $n", focus = false) { CoverPalette.NEUTRAL.copy(bg1 = 0xFF000000.toInt() + n * 16, accent = 0xFF808080.toInt() + n) }
            yield()
            yield()
        }

        suspend fun end() = job?.cancelAndJoin()
    }

    @Test
    fun framesStopAfterARunAndNoneIsAskedForAtRest() = runBlocking {
        val r = Rig(this)
        r.a.attach(r.host)
        assertEquals(0 to 0, r.play(2.0))
        r.a.trigger("library shown")
        val (_, changed) = r.play(25.0)
        assertTrue("$changed pictures", changed in 500..610) // 30 a second at most
        assertFalse(r.clock.hasAwaiters)
        assertEquals(0 to 0, r.play(60.0))
        assertTrue(r.log.toString(), r.log == listOf("Ambient: run start (library shown)", "Ambient: run end after 20 s"))
        // Another book: again, from the same place.
        val at = r.a.phase
        r.book(1)
        assertEquals(at, r.a.phase, 0f)
        assertTrue(r.play(25.0).second > 500)
        assertEquals(0 to 0, r.play(10.0))
        r.end()
        Unit
    }

    @Test
    fun aPopUpStopsItAndOnlyANewTriggerStartsItAgain() = runBlocking {
        val r = Rig(this)
        r.a.attach(r.host)
        r.a.trigger("library shown")
        r.play(5.0)
        r.hold = "pop-up"
        r.a.stop("pop-up")
        assertTrue(r.play(5.0).first <= 22)
        r.a.trigger("another book") // held: nothing
        assertEquals(0 to 0, r.play(5.0))
        r.hold = null
        assertEquals(0 to 0, r.play(5.0)) // closing it starts nothing
        r.a.trigger("another book")
        assertTrue(r.play(1.0).second > 0)
        r.end()
        Unit
    }

    @Test
    fun stillOnlyFades() = runBlocking {
        val r = Rig(this)
        r.hold = "Still"
        r.a.attach(r.host)
        r.a.trigger("library shown")
        assertEquals(0 to 0, r.play(2.0))
        r.book(1)
        val (asked, changed) = r.play(5.0)
        assertTrue("$asked asked, $changed drawn", asked in 30..42 && changed in 12..20)
        assertEquals(0f, r.a.phase, 0f)
        assertEquals(1f, r.a.fade, 0f)
        assertEquals(r.a.palette, r.a.from)
        r.end()
        Unit
    }

    @Test
    fun readingHiddenOrWithoutAnimationsNoFrameIsAskedFor() = runBlocking {
        val r = Rig(this)
        r.book(1) // no background on screen (a book is open)
        assertEquals(0 to 0, r.play(2.0))
        assertEquals(r.a.accent, r.a.accentShown)
        r.a.attach(r.host)
        r.a.trigger("library shown")
        r.play(2.0)
        val at = r.a.phase
        r.a.hidden("app hidden")
        r.play(0.1) // the frame already asked for
        assertEquals(at, r.a.phase, 0f)
        r.book(2)
        r.a.trigger("another book")
        assertEquals(0 to 0, r.play(5.0))
        r.a.shown() // the screen came on: no new run by itself
        assertEquals(0 to 0, r.play(2.0))
        r.a.shown("app shown")
        assertTrue(r.play(1.0).second > 0)
        // The library goes away (a book opens).
        r.a.detach(r.host)
        r.play(0.1)
        assertEquals(0 to 0, r.play(2.0))
        // System animations off: the colours change at once.
        r.a.attach(r.host)
        r.animations = false
        r.hold = "system animations off"
        r.book(3)
        assertEquals(1f, r.a.fade, 0f)
        assertEquals(0 to 0, r.play(2.0))
        r.end()
        Unit
    }

    /** The app opened twice (Android's installer, then the home screen): the first copy is stopped, under the second. */
    @Test
    fun aStoppedWindowNeverKeepsTheColoursFromChanging() = runBlocking {
        val r = Rig(this)
        val stopped = Ambient.Host()
        val paused = BroadcastFrameClock() // gives no frame, like a stopped window's
        r.a.attach(stopped)
        r.a.attach(r.host)
        r.book(1)
        r.play(0.1)
        val first = launch(paused, CoroutineStart.UNDISPATCHED) { r.a.drive(stopped) } // the last to ask: it drives
        r.a.detach(stopped)
        r.play(1.0)
        assertEquals(r.a.accent, r.a.accentShown)
        r.book(2)
        r.play(1.0)
        assertEquals(1f, r.a.fade, 0f)
        assertEquals(r.a.accent, r.a.accentShown)
        // Asked again while stopped: it leaves the frames to the window on screen.
        r.a.trigger("another book")
        assertTrue(launch(paused, CoroutineStart.UNDISPATCHED) { r.a.drive(stopped) }.isCompleted)
        r.book(3)
        r.play(1.0)
        assertEquals(1f, r.a.fade, 0f)
        // The second copy goes, with a book open over the first: no fade that nobody would draw.
        r.a.detach(r.host)
        r.book(4)
        assertEquals(r.a.accent, r.a.accentShown)
        first.cancelAndJoin()
        r.end()
        Unit
    }

    @Test
    fun comingBackDriftsOnceTheWindowIsOnScreen() = runBlocking {
        val r = Rig(this)
        r.a.attach(r.host)
        r.a.detach(r.host) // the window stops, then the app is told
        r.a.hidden("app hidden")
        r.a.shown("app shown") // told before its window starts
        assertEquals(0 to 0, r.play(1.0))
        r.a.attach(r.host)
        assertTrue(r.play(1.0).second > 0)
        r.end()
        Unit
    }

    @Test
    fun aFadeInterruptedByAnotherGoesOnFromTheColoursShown() = runBlocking {
        val r = Rig(this)
        r.a.attach(r.host)
        r.book(10)
        r.play(0.2)
        val shown = AmbientMath.mix(r.a.from, r.a.palette, r.a.fade)
        val accent = r.a.accentShown
        r.book(200)
        assertEquals(shown.bg1, r.a.from.bg1)
        assertEquals(accent, r.a.accentShown)
        r.play(1.0)
        assertEquals(r.a.accent, r.a.accentShown)
        r.end()
        Unit
    }

    @Test
    fun choosingStillOrGentleMovesTheSpotsWithoutAJump() = runBlocking {
        val r = Rig(this)
        r.a.attach(r.host)
        r.a.trigger("library shown")
        r.play(14.0) // well away from their own places
        r.hold = "pop-up" // Settings
        r.a.stop("pop-up")
        r.play(1.0)
        val phase = r.a.phase
        assertEquals(1f, r.a.drift, 0f)
        for (still in listOf(true, false)) {
            r.a.settle(still)
            r.a.settle(still) // told twice: the same
            var last = r.a.drift
            var steps = 0
            repeat(60) {
                r.play(1 / 60.0 + 1e-6)
                assertTrue("from $last to ${r.a.drift}", abs(r.a.drift - last) < 0.12f)
                if (r.a.drift != last) steps++
                last = r.a.drift
            }
            assertEquals(if (still) 0f else 1f, last, 0f)
            assertTrue("$steps", steps in 12..22)
            assertEquals("no drift under Settings", phase, r.a.phase, 0f)
            assertEquals(0 to 0, r.play(5.0))
        }
        // Changed again half way: it turns round from there.
        r.a.settle(true)
        r.play(0.3)
        val half = r.a.drift
        assertTrue("$half", half > 0f && half < 1f)
        r.a.settle(false)
        r.play(0.05)
        assertTrue(abs(r.a.drift - half) < 0.25f)
        r.play(1.0)
        assertEquals(1f, r.a.drift, 0f)
        // No animations, or hidden: at once, with no frame.
        r.animations = false
        r.a.settle(true)
        assertEquals(0f, r.a.drift, 0f)
        assertEquals(0 to 0, r.play(2.0))
        r.end()
        // The app starts with "Still".
        assertEquals(0f, Ambient(this, { false }, {}, still = true).drift, 0f)
    }

    @Test
    fun theSettingIsKept() {
        val prefs = TypeModeTest.Prefs()
        assertEquals(BackgroundMotion.GENTLE, Settings(prefs).backgroundMotion)
        Settings(prefs).updateBackgroundMotion(BackgroundMotion.STILL)
        assertEquals("STILL", prefs.m["ambient_motion"])
        assertEquals(BackgroundMotion.STILL, Settings(prefs).backgroundMotion)
        Settings(prefs).updateBackgroundMotion(BackgroundMotion.FLUID)
        assertEquals(BackgroundMotion.FLUID, Settings(prefs).backgroundMotion)
        prefs.m["ambient_motion"] = "FUTURE"
        assertEquals(BackgroundMotion.GENTLE, Settings(prefs).backgroundMotion)
    }

    // ---- the picture -----------------------------------------------------------------------------

    /** The library as laid out, in dp: sideways (turned with its content), top screen, bottom screen. */
    private val screens = listOf(468f to 832f, 832f to 468f, 538f to 468f)

    /** The lightest palettes a cover can give, all around the colour wheel. */
    private val palettes: List<CoverPalette> = (0 until 24).map { i ->
        fun c(l: Double): Int {
            var chroma = 0.12
            while (!Lab.lch(l, chroma, i * 15.0).inGamut()) chroma -= 0.005
            return Lab.lch(l, chroma, i * 15.0).argb()
        }
        CoverPalette(c(0.30), c(0.38), c(0.28), AccentMath.DEFAULT, AccentMath.DEFAULT)
    } + CoverPalette.NEUTRAL

    @Test
    fun theLightStaysTopRightForTheReader() {
        for (s in 0..2000 step 3) {
            val x = AmbientMath.x(AmbientMath.LIGHT, s.toFloat(), 1f)
            val y = AmbientMath.y(AmbientMath.LIGHT, s.toFloat(), 1f)
            assertTrue(x > 0.65f && x < 1f && y > 0f && y < 0.35f)
        }
        for ((w, h) in screens) {
            var best = -1.0
            var at = 0f to 0f
            for (i in 0..40) for (j in 0..40) {
                val l = AccentMath.luminance(AmbientMath.colorAt(CoverPalette.NEUTRAL, i / 40f, j / 40f, w, h))
                if (l > best) { best = l; at = i / 40f to j / 40f }
            }
            assertTrue("$w x $h: lightest at $at", at.first > 0.6f && at.second < 0.35f)
        }
    }

    @Test
    fun thePhaseStartsOverWithoutAJumpAndStillIsAtTheSpotsOwnPlace() {
        for (i in 0 until AmbientMath.SPOTS) {
            assertEquals(AmbientMath.x(i, 0f, 1f), AmbientMath.x(i, AmbientMath.CYCLE.toFloat(), 1f), 1e-4f)
            assertEquals(AmbientMath.y(i, 0f, 1f), AmbientMath.y(i, AmbientMath.CYCLE.toFloat(), 1f), 1e-4f)
            assertEquals(AmbientMath.x(i, 0f, 0f), AmbientMath.x(i, 77f, 0f), 0f)
        }
        assertEquals(0.78f, AmbientMath.x(AmbientMath.LIGHT, 5f, 0f), 0f)
        assertEquals(0.22f, AmbientMath.y(AmbientMath.LIGHT, 5f, 0f), 0f)
    }

    private fun reads(ink: Int, bg: Int) = AccentMath.contrast(AuroraArgb.over(ink, bg), bg)

    /** The lowest contrast met for each kind of place and ink. */
    private val worst = java.util.TreeMap<String, Double>()

    private fun check(what: String, bg: Int, vararg inks: Int) {
        for (ink in inks) worst.merge("$what, ink ${Integer.toHexString(ink)}", reads(ink, bg)) { x, y -> minOf(x, y) }
    }

    /** Small accent text is made for [AuroraArgb.LIGHTEST_ROW]: no row may be lighter. */
    private fun lightest(row: Int) {
        worst.merge("room for accent text", AccentMath.luminance(AuroraArgb.LIGHTEST_ROW) - AccentMath.luminance(row) + 4.5) { x, y -> minOf(x, y) }
    }

    private fun allRead() = assertTrue(worst.filter { it.value < 4.5 }.toString(), worst.values.all { it >= 4.5 })

    @Test
    fun textReadsOnTheLightestBackgroundAndGlass() {
        val primary = AuroraArgb.INK_PRIMARY
        val secondary = AuroraArgb.INK_SECONDARY
        val tertiary = AuroraArgb.INK_TERTIARY
        val warning = AuroraArgb.INK_WARNING
        for ((w, h) in screens) for (p in palettes) for (phase in 0..60 step 12) {
            for (i in 0..12) for (j in 0..12) {
                val x = i / 12f
                val y = j / 12f
                val bg = AmbientMath.colorAt(p, x, y, w, h, phase.toFloat(), 1f)
                val row = AuroraArgb.over(AuroraArgb.SURFACE_ROW, bg)
                check("background", bg, primary, secondary, tertiary, warning)
                check("row", row, primary, secondary, tertiary)
                check("focused row", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, row), primary, secondary)
                lightest(row)
                // A panel filling the screen: its light corner is the background's.
                val glass = GlassMath.frostedAt(bg, x, y, w, h)
                check("glass", glass, primary, secondary, tertiary)
                if (y < 0.15f) continue // the panel's title: rows start under it
                val glassRow = AuroraArgb.over(AuroraArgb.SURFACE_ROW, glass)
                check("row on glass", glassRow, primary, secondary, tertiary)
                check("focused row on glass", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, glassRow), primary, secondary)
                // Warnings and "Remove" in pop-ups; the focused one is on its fill.
                check("warning on glass", glass, AuroraArgb.INK_WARNING_ON_ROW)
                check("warning on glass", glassRow, AuroraArgb.INK_WARNING_ON_ROW)
                check("focused warning on glass", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, glassRow), AuroraArgb.INK_WARNING_ON_FOCUS)
                // The chosen mode, a picked book, a chosen match: they get no focused fill, only the ring.
                val chosen = AuroraArgb.over(AuroraArgb.SURFACE_SELECTED, glass)
                check("chosen on glass", chosen, primary, AuroraArgb.INK_ON_FOCUS)
                // A setting's segments, in their row; a focused one has white text.
                check("chosen segment", AuroraArgb.over(AuroraArgb.SURFACE_SELECTED, glassRow), primary)
                val segment = AuroraArgb.over(AuroraArgb.SURFACE_ROW, glassRow)
                check("segment", segment, primary, secondary)
                check("focused segment", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, segment), primary)
                for (c in AccentMath.PRESETS) {
                    val icon = AccentMath.contrast(AccentMath.readableOn(c, AuroraArgb.LIGHTEST_ROW), chosen)
                    assertTrue("the chosen mode's drawing: $icon", icon >= 3.0)
                }
                lightest(glassRow)
            }
        }
        allRead()
    }

    /** The journal's calendar, on the Settings sheet: the numbers, the levels, the ring on the lightest day. */
    @Test
    fun theCalendarReadsOnGlass() {
        val heats = listOf(AuroraArgb.HEAT_1, AuroraArgb.HEAT_2, AuroraArgb.HEAT_3)
        val least = DoubleArray(3) { 99.0 }
        for ((w, h) in screens) for (p in palettes) for (phase in 0..60 step 12) for (i in 0..12) for (j in 2..12) {
            val x = i / 12f
            val y = j / 12f
            val glass = GlassMath.frostedAt(AmbientMath.colorAt(p, x, y, w, h, phase.toFloat(), 1f), x, y, w, h)
            var before = AccentMath.luminance(AuroraArgb.over(AuroraArgb.SURFACE_ROW, glass))
            heats.forEachIndexed { n, heat ->
                val cell = AuroraArgb.over(heat, glass)
                least[n] = minOf(least[n], reads(AuroraArgb.INK_PRIMARY, cell))
                assertTrue("each level is lighter", AccentMath.luminance(cell) > before)
                before = AccentMath.luminance(cell)
                // (The two lighter ones get no focused fill.)
                val focused = if (n == 0) AuroraArgb.over(heat, AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, glass)) else cell
                least[n] = minOf(least[n], reads(AuroraArgb.INK_PRIMARY, focused))
                assertEquals(FocusRing.Inside, FocusBands.ringOn(focused))
            }
        }
        assertTrue("${least.toList()}", least.all { it >= 4.5 })
    }

    @Test
    fun textReadsOnTheReaderMenuOverAWhitePage() {
        val primary = AuroraArgb.INK_PRIMARY
        for (p in palettes) for (i in 0..12) for (j in 0..12) for (warm in listOf(false, true)) {
            // A white page (Paper, or a comic) under the menu's veil.
            val page = AuroraArgb.over(readerVeil(if (warm) GlassKind.Warm else GlassKind.AmbientOpaque), 0xFFFFFFFF.toInt())
            val glass = GlassMath.readerAt(page, p, warm, i / 12f, j / 12f, 600f, 440f)
            val row = AuroraArgb.over(AuroraArgb.SURFACE_ROW, glass)
            check("reader glass", glass, primary, AuroraArgb.INK_SECONDARY, AuroraArgb.INK_TERTIARY)
            check("reader row", row, primary, AuroraArgb.INK_SECONDARY, AuroraArgb.INK_TERTIARY)
            check("reader row", row, AuroraArgb.INK_WARNING_ON_ROW)
            check("reader glass", glass, AuroraArgb.INK_WARNING)
            check("focused reader row", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, row), primary, AuroraArgb.INK_ON_FOCUS)
            // A tile whose pane is open, a chosen mode in its pane (on a row). With the focus they only get
            // the ring, not the focused fill: on both, white text was under 4.5:1.
            val chosen = AuroraArgb.over(AuroraArgb.SURFACE_SELECTED, row)
            check("chosen reader tile", chosen, primary, AuroraArgb.INK_ON_FOCUS)
            val segment = AuroraArgb.over(AuroraArgb.SURFACE_ROW, row)
            check("reader segment", segment, primary, AuroraArgb.INK_SECONDARY)
            check("focused reader segment", AuroraArgb.over(AuroraArgb.SURFACE_FOCUSED, segment), primary)
            for (c in AccentMath.PRESETS) {
                val icon = AccentMath.contrast(AccentMath.readableOn(c, AuroraArgb.LIGHTEST_ROW), chosen)
                assertTrue("the chosen mode's drawing: $icon", icon >= 3.0)
            }
            lightest(row)
        }
        allRead()
    }

    @Test
    fun smallAccentTextReadsWhateverTheAccent() {
        for (c in AccentMath.PRESETS + listOf(0xFFF2F2F2.toInt(), 0xFFB00020.toInt(), 0xFF000000.toInt())) {
            val t = AccentMath.readableOn(c, AuroraArgb.LIGHTEST_ROW)
            assertTrue(AccentMath.contrast(t, AuroraArgb.LIGHTEST_ROW) >= 4.5)
        }
        // Light enough already: unchanged.
        assertEquals(AccentMath.PRESETS[2], AccentMath.readableOn(AccentMath.PRESETS[2], AuroraArgb.LIGHTEST_ROW))
    }

    @Test
    fun theGlassEdgeIsLitFromTheTopRight() {
        for ((w, h) in screens + (250f to 420f)) {
            val (ex, ey) = GlassMath.highlightEnd(w, h)
            // How far along the fade a point is: 0 = brightest, 1 = nothing left.
            fun at(x: Float, y: Float) = ((x - w) * (ex - w) + y * ey) / ((ex - w) * (ex - w) + ey * ey)
            assertEquals(0f, at(w, 0f), 1e-3f)
            assertEquals(1f, at(0f, 0f), 1e-3f)
            assertEquals(1f, at(w, h), 1e-3f)
            assertTrue(at(0f, h) > 1f)
            assertTrue(at(w / 2, 0f) in 0.4f..0.6f)
        }
        assertTrue(GlassMath.grain().contentEquals(GlassMath.grain()))
    }
}
