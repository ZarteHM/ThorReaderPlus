package dev.thorreader.app.listen

import android.content.Context
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.ChapterMarks
import dev.thorreader.app.engine.PageUnit
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.TurnCause
import dev.thorreader.app.engine.ViewStep
import dev.thorreader.app.io.SafFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import kotlin.math.abs

/** What the bar says instead of its buttons. */
enum class ListenMessage(val text: String) {
    PREPARING("Preparing audio…"),
    MISSING("Audio file missing"),
    BROKEN("Can’t play this audio"),
    END("End of audio"),
    TIMER("Timer ended"),
}

/**
 * Listening to a read-aloud EPUB: plays its clips one after the other, marks the sentence being
 * read and turns the pages with it. Belongs to the open book ([ReaderSession.listen]), so it goes
 * on when the app is hidden or the screens are off. Main thread only.
 */
class Listener(private val app: ThorApp, private val session: ReaderSession) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = app.getSharedPreferences("listen", Context.MODE_PRIVATE)
    private val placeKey = "place_${session.book.id}"

    /** This book has audio: everything else here is only for such books. */
    var available by mutableStateOf(false)
        private set

    /** Listening is open: the bar shows, and touching a sentence plays it. */
    var on by mutableStateOf(false)
        private set

    /** It plays, or will as soon as the audio is ready. */
    var playing by mutableStateOf(false)
        private set
    var message by mutableStateOf<ListenMessage?>(null)
        private set

    /** The pages go with the audio (false: the reader turned to other pages meanwhile). */
    var following by mutableStateOf(true)
        private set

    /** The panel over the bar (speeds and sleep timer) is open. */
    var speedsOpen by mutableStateOf(false)

    /** Grows with each touch or button: the bar lights up again. */
    var touches by mutableIntStateOf(0)
        private set

    /** The lines of the sentence being read. */
    var current by mutableStateOf<Lines?>(null)
        private set

    class Lines(val chapter: Int, val marks: List<Mark>)

    private var book: OverlayBook? = null
    private var clips: List<Clip>? = null
    private var idsOf: Map<String, Set<String>> = emptyMap()
    private var stepMs = 0L
    private var index = -1
    private var closed = false

    private val clip: Clip? get() = clips?.getOrNull(index)

    // ---- finding the audio ------------------------------------------------------------------

    /** Does the book have audio? Looked up once the book is open. */
    fun look() {
        val b = session.book
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching { OverlayBook.open(app, SafFile.open(app, Uri.parse(b.uri)), "b${b.id}-${b.sizeBytes}") }.getOrNull()
            } ?: return@launch
            if (closed) {
                found.close()
                return@launch
            }
            book = found
            available = true
            Log.i(TAG, "Read-aloud: '${b.title}' has audio")
        }
    }

    private suspend fun loadClips(): List<Clip> {
        clips?.let { return it }
        val b = book ?: return emptyList()
        val list = withContext(Dispatchers.IO) { b.clips() }
        idsOf = list.filter { it.id != null }.groupBy({ it.chapter }, { it.id!! }).mapValues { it.value.toSet() }
        stepMs = ClipOrder.stepMs(list)
        chapterNumbers = session.chaptersOf(idsOf.keys + list.map { it.chapter })
        clips = list
        Log.i(TAG, "Read-aloud: ${list.size} clips in ${idsOf.size} chapters")
        return list
    }

    /** The book's chapter files with audio, in reading order, and their numbers. */
    private var chapterNumbers: Map<String, Int> = emptyMap()

    private suspend fun marksIn(chapter: String): ChapterMarks? = session.marksOf(chapter, idsOf[chapter] ?: emptySet())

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
        startJob = scope.launch {
            val list = loadClips()
            if (list.isEmpty()) return@launch fail(ListenMessage.BROKEN)
            val first = firstHere(list)
            if (first == null) {
                stopPlaying()
                message = ListenMessage.END
                return@launch
            }
            go(first)
        }
        watchPages()
    }

    /** B, the bar's cross...: the audio stops, its place is kept. */
    fun stop(reason: String) {
        if (!on) return
        Log.i(TAG, "Read-aloud: stopped ($reason)")
        on = false
        savePlace()
        stopPlaying()
        startJob?.cancel()
        watchJob?.cancel()
        openJob?.cancel()
        marksJob?.cancel()
        prepareJob?.cancel()
        message = null
        speedsOpen = false
        setTimer(SleepChoice.OFF)
        current = null
        steps = emptyList()
        player.release()
        player.giveSoundBack()
        opened = null
        ListenService.stop(app)
    }

    /** The book closes. */
    fun close() {
        stop("book closed")
        closed = true
        scope.cancel()
        val b = book ?: return
        book = null
        // (Off the main thread, after a read still going on.)
        Thread { b.close() }.start()
    }

    private fun fileOf(chapter: Int): String? = chapterNumbers.entries.firstOrNull { it.value == chapter }?.key

    private suspend fun firstHere(list: List<Clip>): Int? {
        val p = session.pagination ?: return 0
        val view = p.views.getOrNull(session.viewIndex) ?: return 0
        val units = view.units.filterIsInstance<SliceUnit>()
        val saved = savedClip(list)
        if (saved != null && untouched(p)) return saved
        for (u in units) {
            val path = fileOf(u.chapter) ?: continue
            val lines = marksIn(path)?.lines ?: continue
            fun here(i: Int) = list[i].chapter == path && lines[list[i].id]?.any { ReadAloudPages.holds(u, u.chapter, it) } == true
            if (saved != null && here(saved)) return saved
            list.indices.firstOrNull(::here)?.let { return it }
        }
        // No audio on this page (a cover, a picture): the next place that has some.
        val at = units.lastOrNull() ?: return saved ?: 0
        val lines = fileOf(at.chapter)?.let { marksIn(it)?.lines }
        return list.indices.firstOrNull { i ->
            val ch = chapterNumbers[list[i].chapter] ?: -1
            ch > at.chapter || (ch == at.chapter && lines?.get(list[i].id)?.firstOrNull()?.let { it.page > at.page || (it.page == at.page && it.y0 >= at.y0) } == true)
        }
    }

    // ---- the place reached, kept for the next time --------------------------------------------

    private val openedAt = Anchor(session.book.posChapter, session.book.posFraction)

    private var savedAt = 0L

    private fun savePlace() {
        val c = clip ?: return
        savedAt = SystemClock.elapsedRealtime()
        prefs.edit().putString(placeKey, "${session.book.posChapter}|${session.book.posFraction}|${c.key}").apply()
    }

    private fun savedClip(list: List<Clip>): Int? {
        val key = prefs.getString(placeKey, null)?.split('|', limit = 3)?.getOrNull(2) ?: return null
        return list.indexOfFirst { it.key == key }.takeIf { it >= 0 }
    }

    /** The book is still where the audio left it (it may have gone on with the screens off, before its pages were laid out). */
    private fun untouched(p: Pagination): Boolean {
        val (ch, f) = prefs.getString(placeKey, null)?.split('|', limit = 3)?.takeIf { it.size == 3 } ?: return false
        return ch.toIntOrNull() == openedAt.chapter && f.toFloatOrNull() == openedAt.fraction && p.findView(openedAt) == session.viewIndex
    }

    // ---- playing ------------------------------------------------------------------------------

    private var opened: String? = null
    private var openJob: Job? = null
    private var tickJob: Job? = null
    private var preparingJob: Job? = null
    private var prepareJob: Job? = null
    private var resumeAfter = false

    private val player: ClipPlayer = ClipPlayer(app, object : ClipPlayer.Events {
        override fun ready() {
            preparingJob?.cancel()
            // ("Timer ended" stays: the player only went back to the sentence to start again from.)
            if (message == ListenMessage.PREPARING) message = null
            if (playing) startPlayer()
        }

        override fun ended() {
            val list = clips ?: return
            if (!playing) return
            if (chapterEnds(list)) return timerEnded()
            ClipOrder.afterFile(list, index, player.durationMs)?.let(::go) ?: end()
        }

        override fun failed(what: String) {
            Log.w(TAG, "Read-aloud: can't play ${clip?.audio} ($what)")
            opened = null
            fail(ListenMessage.BROKEN)
        }

        override fun interrupted(back: Boolean) {
            if (!playing) {
                if (!back) resumeAfter = false
                return
            }
            if (fading) return timerEnded()
            stopPlaying()
            resumeAfter = back
            savePlace()
        }

        override fun givenBack() {
            if (resumeAfter && on) play()
        }
    })

    private fun startPlayer() {
        if (!player.play(app.settings.listenSpeed)) {
            stopPlaying()
            return
        }
        ListenService.changed()
        sleep.run(SystemClock.elapsedRealtime())
        tick()
    }

    /** Keeps the processor awake with the screens off, also between two audio files. */
    private val awake = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ThorReader:listen").apply { setReferenceCounted(false) }

    @android.annotation.SuppressLint("WakelockTimeout") // released by [stopPlaying], whatever ends the listening
    private fun willPlay() {
        resumeAfter = false
        playing = true
        awake.acquire()
    }

    private fun stopPlaying() {
        playing = false
        sleep.hold(SystemClock.elapsedRealtime())
        resumeAfter = false
        awake.release()
        tickJob?.cancel()
        preparingJob?.cancel()
        if (message == ListenMessage.PREPARING) message = null
        player.pause()
        ListenService.changed()
    }

    private fun fail(m: ListenMessage) {
        stopPlaying()
        message = m
    }

    private fun end() {
        stopPlaying()
        setTimer(SleepChoice.OFF)
        savePlace()
        message = ListenMessage.END
    }

    private fun preparing() {
        preparingJob?.cancel()
        preparingJob = scope.launch {
            delay(300)
            message = ListenMessage.PREPARING
        }
    }

    /** Clip [i] becomes the one being read, wherever its audio is. */
    private fun go(i: Int) {
        val c = clips?.getOrNull(i) ?: return
        setCurrent(i)
        savePlace()
        message = null
        tickJob?.cancel()
        sleep.hold(SystemClock.elapsedRealtime()) // until the sound is back
        if (opened == c.audio) {
            openJob?.cancel()
            player.pause()
            player.seek(c.beginMs)
            return
        }
        open(c)
    }

    private fun open(c: Clip) {
        opened = null
        player.release()
        preparing()
        openJob?.cancel()
        openJob = scope.launch {
            val b = book ?: return@launch
            val source = try {
                withContext(Dispatchers.IO) { b.audio(c.audio) }
            } catch (e: FileNotFoundException) {
                Log.w(TAG, "Read-aloud: no ${c.audio} in the book")
                return@launch fail(ListenMessage.MISSING)
            } catch (e: java.io.IOException) {
                Log.w(TAG, "Read-aloud: can't read ${c.audio}", e)
                return@launch fail(ListenMessage.BROKEN)
            }
            opened = c.audio
            // (The sentence can have changed meanwhile, within the same file.)
            player.open(source, (clip?.takeIf { it.audio == c.audio } ?: c).beginMs)
            val next = clips?.drop(index)?.firstOrNull { it.audio != c.audio }?.audio ?: return@launch
            prepareJob?.cancel()
            prepareJob = scope.launch(Dispatchers.IO) { runCatching { b.prepare(next) } }
        }
    }

    /** While it plays: sleeps until the sentence ends or goes on to another page, no longer than a second. */
    private fun tick() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (playing) {
                val list = clips ?: return@launch
                val pos = player.positionMs
                val left = timerLeft(list, pos)
                if (left == 0L && sleepChoice != SleepChoice.CHAPTER) return@launch timerEnded()
                val at = if (player.ready) ClipOrder.at(list, index, pos) else index
                // (A long wait can have gone past the last sentence of the chapter.)
                if (sleepChoice == SleepChoice.CHAPTER && player.ready) {
                    val on = at ?: index
                    if (list[on].chapter != list[index].chapter || (chapterEnds(list, on) && list[on].endMs in 0..pos)) return@launch timerEnded()
                }
                if (at == null) {
                    if (index + 1 > list.lastIndex) end() else go(index + 1)
                    return@launch
                }
                if (at != index) setCurrent(at)
                follow()
                fadeOut(left)
                val c = list[index]
                val end = if (c.endMs >= 0) c.endMs else player.durationMs
                val turn = steps.map { c.beginMs + ((end - c.beginMs) * it.from).toLong() }.filter { it > pos }.minOrNull() ?: Long.MAX_VALUE
                val next = list.getOrNull(index + 1)?.takeIf { ClipOrder.follows(c, it) && !chapterEnds(list) }?.beginMs?.takeIf { it > pos }
                val due = minOf(next ?: end, turn)
                val wait = ((due - pos) / app.settings.listenSpeed).toLong()
                delay((if (left == null) wait else minOf(wait, SleepTimer.nextLook(left))).coerceIn(20, 1000))
            }
        }
    }

    // ---- the sleep timer --------------------------------------------------------------------------

    private val sleep = SleepTimer()

    /** What the sleep timer is set to: never saved, off again when the listening stops. */
    var sleepChoice by mutableStateOf(SleepChoice.OFF)
        private set

    /** Whole minutes left, for the bar and the menu (nothing for "End of chapter"). */
    var sleepMinutes by mutableIntStateOf(0)
        private set

    /** The sentence the fade started on, or -1. */
    private var fadeFrom = -1
    private val fading: Boolean get() = fadeFrom >= 0

    /** A choice in the bar's panel or in the menu: from its whole length again, at full volume. */
    fun chooseSleep(choice: SleepChoice) {
        touches++
        speedsOpen = false
        if (!on) return
        setTimer(choice)
        // (The loop looks again right away: it may have been waiting for something else.)
        if (playing && player.ready) tick()
    }

    private fun setTimer(choice: SleepChoice) {
        sleep.choose(choice, SystemClock.elapsedRealtime())
        sleepChoice = choice
        showMinutes()
        stopFade()
    }

    private fun showMinutes() {
        sleepMinutes = sleep.left(SystemClock.elapsedRealtime())?.let(SleepTimer::minutes) ?: 0
    }

    private fun stopFade() {
        fadeFrom = -1
        player.fade = 1f
    }

    /** "End of chapter" and clip [i] is the last one to read. */
    private fun chapterEnds(list: List<Clip>, i: Int = index): Boolean = sleepChoice == SleepChoice.CHAPTER && SleepTimer.endsChapter(list, i)

    /** Milliseconds until the timer ends; null when it is off or that isn't known. */
    private fun timerLeft(list: List<Clip>, pos: Long): Long? {
        showMinutes()
        if (sleepChoice != SleepChoice.CHAPTER) return sleep.left(SystemClock.elapsedRealtime())
        if (!player.ready) return null
        val speed = app.settings.listenSpeed
        val enough = ((SleepTimer.FADE_MS + 2000) * speed).toLong()
        return SleepTimer.chapterLeft(list, index, pos, player.durationMs, enough)?.let { (it / speed).toLong() }
    }

    private fun fadeOut(left: Long?) {
        if (left == null || left > SleepTimer.FADE_MS) {
            if (fading) stopFade()
            return
        }
        if (!fading) fadeFrom = index
        player.fade = SleepTimer.volume(left)
    }

    /**
     * The time is up, or the listening was paused during the fade: a pause, ready to start again with the
     * same length from the sentence the fade started on (or from the next chapter).
     */
    private fun timerEnded() {
        val list = clips ?: return
        val from = (if (sleepChoice == SleepChoice.CHAPTER) SleepTimer.nextChapter(list, index) else null) ?: if (fading) fadeFrom else index
        Log.i(TAG, "Read-aloud: sleep timer ended")
        stopPlaying()
        setTimer(sleepChoice)
        setCurrent(from)
        savePlace()
        message = ListenMessage.TIMER
        if (opened == list[from].audio) player.seek(list[from].beginMs)
    }

    // ---- what the buttons do ----------------------------------------------------------------------

    fun playPause() {
        touches++
        if (playing) {
            if (fading) return timerEnded()
            stopPlaying()
            savePlace()
        } else {
            play()
        }
    }

    fun play() {
        if (!on || playing || message == ListenMessage.END) return
        val c = clip ?: return retry()
        willPlay()
        message = null
        returnToAudio()
        if (opened != c.audio) open(c) else if (player.ready) startPlayer()
        ListenService.changed()
    }

    private fun retry() {
        on = false
        start()
    }

    fun next() = move { list, i, _ -> ClipOrder.next(list, i, stepMs) }
    fun previous() = move { list, i, elapsed -> ClipOrder.previous(list, i, elapsed, stepMs) }

    private fun move(to: (List<Clip>, Int, Long) -> Int?) {
        touches++
        if (!on) return
        // On other pages: the first press only comes back to the sentence.
        if (!following) return returnToAudio()
        val list = clips ?: return
        val c = clip ?: return
        val i = to(list, index, player.positionMs - c.beginMs) ?: return
        fadeFrom = -1 // the reader is somewhere else now
        go(i)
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
        if (playing && player.ready) startPlayer() else ListenService.changed()
    }

    /** A touch beside the bar's buttons, or on the page: the panel closes. */
    fun barTouched() {
        touches++
        speedsOpen = false
    }

    /** A touch at [at] (pixels of the page's picture) on [unit]: plays the sentence there, if any ([slop] around it). */
    fun touched(unit: PageUnit, p: Pagination, at: Offset, slop: Float) {
        touches++
        speedsOpen = false
        val u = unit as? SliceUnit ?: return
        scope.launch {
            val list = loadClips()
            val path = fileOf(u.chapter) ?: return@launch
            val lines = marksIn(path)?.lines ?: return@launch
            val pl = SlicePlace.of(u, p.config)
            val hit = list.indices.filter { list[it].chapter == path }.mapNotNull { i ->
                val d = lines[list[i].id].orEmpty().filter { ReadAloudPages.holds(u, u.chapter, it) }.minOfOrNull { distance(pl.rect(it), at) }
                d?.let { i to it }
            }.minByOrNull { it.second }?.takeIf { it.second <= slop } ?: return@launch
            if (!on) return@launch
            following = true
            fadeFrom = -1
            willPlay()
            go(hit.first)
        }
    }

    private fun distance(r: Rect, o: Offset): Float =
        maxOf(maxOf(r.left - o.x, o.x - r.right, 0f), maxOf(r.top - o.y, o.y - r.bottom, 0f))

    // ---- the pages ----------------------------------------------------------------------------------

    private var steps: List<ViewStep> = emptyList()
    private var marksJob: Job? = null
    private var watchJob: Job? = null

    /** Grows when the scrolling screen has to show the sentence again. */
    var scrollTo by mutableIntStateOf(0)
        private set

    private fun setCurrent(i: Int) {
        val chapterChanged = clips?.getOrNull(i)?.chapter != clip?.chapter
        index = i
        // (Word by word, sentences would follow each other several times a second.)
        val rested = SystemClock.elapsedRealtime() - savedAt > 3000
        if (rested) savePlace()
        if (chapterChanged) current = null
        place()
        if (playing && rested) app.listening()
        ListenService.changed()
    }

    /** Finds the lines of the sentence being read on the current pages. */
    private fun place() {
        val c = clip ?: return
        marksJob?.cancel()
        marksJob = scope.launch {
            val m = marksIn(c.chapter)
            if (clip !== c) return@launch
            val lines = m?.lines?.get(c.id).orEmpty()
            current = m?.let { Lines(it.chapter, lines) }
            findSteps()
            // The audio reaches the pages the reader went to.
            if (!following && steps.any { it.view == session.viewIndex }) following = true
            follow()
        }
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
    private fun follow() {
        if (!on || !following || session.scrolling || session.scrubbing || steps.isEmpty()) return
        val c = clip ?: return
        val end = if (c.endMs >= 0) c.endMs else player.durationMs
        val pos = if (player.ready) player.positionMs else c.beginMs
        val at = ReadAloudPages.stepAt(steps, ((pos - c.beginMs).toFloat() / (end - c.beginMs).coerceAtLeast(1)).coerceIn(0f, 1f))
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
                        place()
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
}
