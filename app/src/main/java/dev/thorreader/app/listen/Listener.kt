package dev.thorreader.app.listen

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.TurnCause
import dev.thorreader.app.engine.ViewStep
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the bar says instead of its buttons. [warning]: something is wrong. [opens]: Android's settings can put it right. */
enum class ListenMessage(@StringRes val text: Int, val warning: Boolean = false, val opens: Boolean = false) {
    PREPARING(R.string.listen_preparing),
    MISSING(R.string.listen_missing, warning = true),
    BROKEN(R.string.listen_broken, warning = true),
    END(R.string.listen_end),
    TIMER(R.string.listen_timer),

    // The voice of Android.
    NO_ENGINE(R.string.listen_no_engine, warning = true, opens = true),
    NOT_INSTALLED(R.string.listen_not_installed, warning = true, opens = true),
    LANGUAGE(R.string.listen_language, warning = true, opens = true),
    INTERNET(R.string.listen_internet, warning = true, opens = true),
    CANT(R.string.listen_cant, warning = true),
    BOOK_END(R.string.listen_book_end),
    ;

    /** Nothing comes after: play does nothing. */
    val ended: Boolean get() = this == END || this == BOOK_END
}

/**
 * Listening to a book: what the bar, the pages and the media controls show and do, whoever reads. [AudioListener]: the
 * audio of a read-aloud EPUB. [VoiceListener]: Android's voice, for the other text books. Marks the sentence being read
 * and turns the pages with it. Belongs to the open book ([ReaderSession.listen]), so it goes on when the app is hidden
 * or the screens are off. Main thread only.
 */
abstract class Listener(protected val app: ThorApp, protected val session: ReaderSession, protected val openedAt: Anchor) {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    protected val prefs = app.getSharedPreferences("listen", Context.MODE_PRIVATE)
    private val placeKey = "place_${session.book.id}"

    /** This book can be listened to: everything else here is only for such books. */
    var available by mutableStateOf(false)
        protected set

    /** Listening is open: the bar shows, and touching a sentence plays it. */
    var on by mutableStateOf(false)
        private set

    /** It plays, or will as soon as the sound is ready. */
    var playing by mutableStateOf(false)
        private set
    var message by mutableStateOf<ListenMessage?>(null)
        protected set

    /** The pages go with the audio (false: the reader turned to other pages meanwhile). */
    var following by mutableStateOf(true)
        protected set

    /** The panel over the bar (speeds and sleep timer) is open. */
    var speedsOpen by mutableStateOf(false)

    /** Grows with each touch or button: the bar lights up again. */
    var touches by mutableIntStateOf(0)
        protected set

    /** The lines of the sentence being read. */
    var current by mutableStateOf<Lines?>(null)
        protected set

    class Lines(val chapter: Int, val marks: List<Mark>)

    protected var closed = false
        private set

    // ---- who reads ----------------------------------------------------------------------------

    /** Finds the first sentence and plays it: listening has just been opened. */
    protected abstract suspend fun begin()

    /** Plays from the sentence reached. */
    protected abstract fun resume()

    /** No sound any more, for now. */
    protected abstract fun hush()

    /** Listening is closed: gives everything back. */
    protected abstract fun release()

    /** There is a sentence to play from. */
    protected abstract val placed: Boolean

    /** What is saved as the place reached; null: none yet. */
    protected abstract val place: String?

    /** How much of the sentence was heard, 0..1 of its letters; null: no sentence. */
    protected abstract fun heard(): Float?

    /** Finds the lines of the sentence being read on the current pages, then [show]s them. */
    protected abstract fun findLines()

    /** The speed in the settings has changed. */
    protected abstract fun speedChanged()

    protected abstract fun step(forward: Boolean)

    /** A touch at [at] (pixels of the page's picture) on [unit]: plays the sentence there, if any ([slop] around it). */
    protected abstract fun touchedText(unit: SliceUnit, p: Pagination, at: Offset, slop: Float)

    // ---- open, close ------------------------------------------------------------------------

    private var startJob: Job? = null

    /** Opens listening and plays: from the sentence reached last time if it is here, else from the first one of the page. */
    fun start() {
        if (!available || on) return
        session.find.close()
        on = true
        following = true
        message = null
        touches++
        willPlay()
        preparing()
        ListenService.start(app)
        startJob?.cancel()
        startJob = scope.launch { begin() }
        watchPages()
    }

    /** B, the bar's cross...: the sound stops, its place is kept. */
    fun stop(reason: String) {
        if (!on) return
        Log.i(TAG, "Read-aloud: stopped ($reason)")
        on = false
        savePlace()
        stopPlaying()
        startJob?.cancel()
        watchJob?.cancel()
        message = null
        speedsOpen = false
        setTimer(SleepChoice.OFF)
        current = null
        steps = emptyList()
        release()
        ListenService.stop(app)
    }

    /** The book closes. */
    open fun close() {
        stop("book closed")
        closed = true
        scope.cancel()
    }

    // ---- the place reached, kept for the next time --------------------------------------------

    private var savedAt = 0L

    /** A while since the place was saved. (Word by word, sentences would follow each other several times a second.) */
    protected val rested: Boolean get() = SystemClock.elapsedRealtime() - savedAt > 3000

    protected fun savePlace() {
        val key = place ?: return
        savedAt = SystemClock.elapsedRealtime()
        prefs.edit().putString(placeKey, "${session.book.posChapter}|${session.book.posFraction}|$key").apply()
    }

    protected fun savedPlace(): String? = prefs.getString(placeKey, null)?.split('|', limit = 3)?.getOrNull(2)

    /** The book is still where the audio left it (it may have gone on with the screens off, before its pages were laid out). */
    protected fun untouched(p: Pagination): Boolean {
        val (ch, f) = prefs.getString(placeKey, null)?.split('|', limit = 3)?.takeIf { it.size == 3 } ?: return false
        return ch.toIntOrNull() == openedAt.chapter && f.toFloatOrNull() == openedAt.fraction && p.findView(openedAt) == session.viewIndex
    }

    // ---- playing ------------------------------------------------------------------------------

    private var preparingJob: Job? = null
    private var resumeAfter = false

    /** Keeps the processor awake with the screens off, also between two audio files. */
    private val awake = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ThorReader:listen").apply { setReferenceCounted(false) }

    @android.annotation.SuppressLint("WakelockTimeout") // released by [stopPlaying], whatever ends the listening
    protected fun willPlay() {
        resumeAfter = false
        playing = true
        awake.acquire()
        countedAt = 0
        count()
    }

    private var countedAt = 0L

    /** The journal's time, while it plays: called often, counted every few seconds. */
    protected fun count() {
        val now = SystemClock.elapsedRealtime()
        if (!playing || now - countedAt < COUNT_MS) return
        countedAt = now
        app.heard()
    }

    protected fun stopPlaying() {
        if (playing) app.heard(stopped = true)
        playing = false
        sleep.hold(SystemClock.elapsedRealtime())
        resumeAfter = false
        awake.release()
        prepared()
        hush()
        ListenService.changed()
    }

    protected fun fail(m: ListenMessage) {
        stopPlaying()
        message = m
    }

    protected fun end(m: ListenMessage) {
        stopPlaying()
        setTimer(SleepChoice.OFF)
        savePlace()
        message = m
    }

    /** The sound is asked for: after a moment without it, the bar says so. */
    protected fun preparing() {
        preparingJob?.cancel()
        preparingJob = scope.launch {
            delay(300)
            message = ListenMessage.PREPARING
        }
    }

    /** It is here, or not wanted any more. */
    protected fun prepared() {
        preparingJob?.cancel()
        if (message == ListenMessage.PREPARING) message = null
    }

    /** Another app takes the sound, or the headphones are gone. [back]: it will be given back. */
    protected open fun soundTaken(back: Boolean) {
        if (!playing) {
            if (!back) resumeAfter = false
            return
        }
        stopPlaying()
        resumeAfter = back
        savePlace()
    }

    protected fun soundBack() {
        if (resumeAfter && on) play()
    }

    // ---- the sleep timer --------------------------------------------------------------------------

    protected val sleep = SleepTimer()

    /** What the sleep timer is set to: never saved, off again when the listening stops. */
    var sleepChoice by mutableStateOf(SleepChoice.OFF)
        private set

    /** Whole minutes left, for the bar and the menu (nothing for "End of chapter"). */
    var sleepMinutes by mutableIntStateOf(0)
        private set

    /** A choice in the bar's panel or in the menu: from its whole length again, at full volume. */
    fun chooseSleep(choice: SleepChoice) {
        touches++
        speedsOpen = false
        if (!on) return
        setTimer(choice)
        timerChosen()
    }

    protected open fun timerChosen() {}

    protected open fun setTimer(choice: SleepChoice) {
        sleep.choose(choice, SystemClock.elapsedRealtime())
        sleepChoice = choice
        showMinutes()
    }

    protected fun showMinutes() {
        sleepMinutes = sleep.left(SystemClock.elapsedRealtime())?.let(SleepTimer::minutes) ?: 0
    }

    // ---- what the buttons do ----------------------------------------------------------------------

    fun playPause() {
        touches++
        if (playing) pause() else play()
    }

    protected open fun pause() {
        stopPlaying()
        savePlace()
    }

    open fun play() {
        if (!on || playing || message?.ended == true) return
        if (!placed) return retry()
        willPlay()
        message = null
        returnToAudio()
        resume()
        ListenService.changed()
    }

    private fun retry() {
        on = false
        start()
    }

    /** A, or a touch on the bar's message: what puts it right, else play / pause. */
    fun mainButton() {
        if (message?.opens == true) openSettings() else playPause()
    }

    /** Opens what [message] needs (see [ListenMessage.opens]). */
    protected open fun openSettings() {}

    /** The app is in front again: something may have changed in Android's settings. */
    open fun appBack() {}

    fun next() = move(forward = true)
    fun previous() = move(forward = false)

    private fun move(forward: Boolean) {
        touches++
        if (!on) return
        // On other pages: the first press only comes back to the sentence.
        if (!following) return returnToAudio()
        step(forward)
    }

    /** "Back to audio": the pages go to the sentence being read, and with it again. */
    fun returnToAudio() {
        touches++
        following = true
        follow()
        scrollTo++
    }

    fun changeSpeed(speed: Float) {
        app.settings.updateListenSpeed(speed)
        speedsOpen = false
        touches++
        speedChanged()
    }

    /** A touch beside the bar's buttons, or on the page: the panel closes. */
    fun barTouched() {
        touches++
        speedsOpen = false
    }

    /** A touch at [at] (pixels of the page's picture) on [unit]: plays the sentence there, if any ([slop] around it). */
    fun touched(unit: PageUnit, p: Pagination, at: Offset, slop: Float) {
        barTouched()
        if (unit is SliceUnit) touchedText(unit, p, at, slop)
    }

    // ---- the pages ----------------------------------------------------------------------------------

    private var watchJob: Job? = null

    /** The views the sentence goes through. */
    protected var steps: List<ViewStep> = emptyList()
        private set

    /** Grows when the scrolling screen has to show the sentence again. */
    var scrollTo by mutableIntStateOf(0)
        private set

    protected fun show(lines: Lines?) {
        current = lines
        findSteps()
        // The audio reaches the pages the reader went to.
        if (!following && steps.any { it.view == session.viewIndex }) following = true
        follow()
    }

    private fun findSteps() {
        val p = session.pagination
        val c = current
        steps = when {
            p == null || c == null -> emptyList()
            c.marks.isNotEmpty() -> ReadAloudPages.steps(p, c.chapter, c.marks)
            // No text of its own (a picture): at least the right chapter.
            p.views.getOrNull(session.viewIndex)?.units?.any { it is SliceUnit && it.chapter == c.chapter } == true -> emptyList()
            p.views.any { v -> v.units.any { it is SliceUnit && it.chapter == c.chapter } } -> listOf(ViewStep(p.findView(Anchor(c.chapter, 0f)), 0f))
            else -> emptyList()
        }
    }

    /** Turns to the page being read, if the pages go with the audio. */
    protected fun follow() {
        if (!on || !following || session.scrolling || session.scrubbing || steps.isEmpty()) return
        val at = ReadAloudPages.stepAt(steps, heard() ?: return)
        // (A page ahead of the voice but still on the sentence: the reader reads faster.)
        if (steps.drop(at).any { it.view == session.viewIndex }) return
        val view = steps[at].view
        followedTo = view
        session.goTo(view, if (abs(view - session.viewIndex) == 1) TurnCause.NORMAL else TurnCause.JUMP, animate = app.shown)
    }

    private var followedTo = -1

    /** New pages (text size, mode, more chapters laid out), or pages turned by hand. */
    private fun watchPages() {
        watchJob?.cancel()
        watchJob = scope.launch {
            var pages = session.pagination
            var layout = pages?.layoutId
            var view = session.viewIndex
            snapshotFlow { session.pagination to session.viewIndex }.collect { (p, v) ->
                if (p !== pages) {
                    pages = p
                    view = v
                    if (p?.layoutId != layout) {
                        layout = p?.layoutId
                        current = null
                        findLines()
                    } else {
                        findSteps()
                        follow()
                    }
                } else if (v != view) {
                    view = v
                    if (session.scrolling) return@collect
                    if (v == followedTo) followedTo = -1
                    else following = steps.isEmpty() && following || steps.any { it.view == v }
                }
            }
        }
    }

    /** The scrolling screen was moved by hand; [visible]: the sentence is still in view. */
    fun scrolledByHand(visible: Boolean) {
        following = visible
    }

    /** Lines of the sentence on [unit], in pixels of its picture. */
    fun linesOn(unit: PageUnit, p: Pagination): List<Rect> {
        val c = current ?: return emptyList()
        if (!on || unit !is SliceUnit || unit.chapter != c.chapter) return emptyList()
        val pl = SlicePlace.of(unit, p.config)
        return c.marks.filter { ReadAloudPages.holds(unit, c.chapter, it) }.map { pl.rect(it) }
    }

    private companion object {
        const val COUNT_MS = 10_000L
    }
}
