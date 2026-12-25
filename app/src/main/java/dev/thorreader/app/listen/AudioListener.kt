package dev.thorreader.app.listen

import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.ChapterMarks
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReadAloudPages
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/** Listening to a read-aloud EPUB: plays the clips of its [book] one after the other. */
class AudioListener(app: ThorApp, session: ReaderSession, openedAt: Anchor, private val book: OverlayBook) : Listener(app, session, openedAt) {
    init {
        available = true
    }

    private var clips: List<Clip>? = null
    private var idsOf: Map<String, Set<String>> = emptyMap()
    private var stepMs = 0L
    private var index = -1

    private val clip: Clip? get() = clips?.getOrNull(index)

    private suspend fun loadClips(): List<Clip> {
        clips?.let { return it }
        val list = withContext(Dispatchers.IO) { book.clips() }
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

    override suspend fun begin() {
        val list = loadClips()
        if (list.isEmpty()) return fail(ListenMessage.BROKEN)
        val first = firstHere(list)
        if (first == null) {
            stopPlaying()
            message = ListenMessage.END
            return
        }
        go(first)
    }

    override fun release() {
        openJob?.cancel()
        marksJob?.cancel()
        prepareJob?.cancel()
        player.release()
        player.giveSoundBack()
        opened = null
    }

    override fun close() {
        if (closed) return
        super.close()
        // (Off the main thread, after a read still going on.)
        Thread { book.close() }.start()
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

    override val placed: Boolean get() = clip != null
    override val place: String? get() = clip?.key

    private fun savedClip(list: List<Clip>): Int? {
        val key = savedPlace() ?: return null
        return list.indexOfFirst { it.key == key }.takeIf { it >= 0 }
    }

    // ---- playing ------------------------------------------------------------------------------

    private var opened: String? = null
    private var openJob: Job? = null
    private var tickJob: Job? = null
    private var prepareJob: Job? = null

    private val player: ClipPlayer = ClipPlayer(app, object : ClipPlayer.Events {
        override fun ready() {
            // ("Timer ended" stays: the player only went back to the sentence to start again from.)
            prepared()
            if (playing) startPlayer()
        }

        override fun ended() {
            val list = clips ?: return
            if (!playing) return
            if (chapterEnds(list)) return timerEnded(chapterHeard = true)
            ClipOrder.afterFile(list, index, player.durationMs)?.let(::go) ?: end(ListenMessage.END)
        }

        override fun failed(what: String) {
            Log.w(TAG, "Read-aloud: can't play ${clip?.audio} ($what)")
            opened = null
            fail(ListenMessage.BROKEN)
        }

        override fun interrupted(back: Boolean) = soundTaken(back)
        override fun givenBack() = soundBack()
    })

    override fun soundTaken(back: Boolean) {
        if (playing && fading) return timerEnded()
        super.soundTaken(back)
    }

    private fun startPlayer() {
        if (!player.play(app.settings.listenSpeed)) {
            stopPlaying()
            return
        }
        ListenService.changed()
        sleep.run(SystemClock.elapsedRealtime())
        tick()
    }

    override fun hush() {
        tickJob?.cancel()
        player.pause()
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
            val source = try {
                withContext(Dispatchers.IO) { book.audio(c.audio) }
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
            prepareJob = scope.launch(Dispatchers.IO) { runCatching { book.prepare(next) } }
        }
    }

    /** While it plays: sleeps until the sentence ends or goes on to another page, no longer than a second. */
    private fun tick() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (playing) {
                count()
                val list = clips ?: return@launch
                val pos = player.positionMs
                val left = timerLeft(list, pos)
                if (left == 0L && sleepChoice != SleepChoice.CHAPTER) return@launch timerEnded()
                val at = if (player.ready) ClipOrder.at(list, index, pos) else index
                // (A long wait can have gone past the last sentence of the chapter.)
                if (sleepChoice == SleepChoice.CHAPTER && player.ready) {
                    val on = at ?: index
                    if (list[on].chapter != list[index].chapter || (chapterEnds(list, on) && list[on].endMs in 0..pos)) return@launch timerEnded(chapterHeard = true)
                }
                if (at == null) {
                    if (index + 1 > list.lastIndex) end(ListenMessage.END) else go(index + 1)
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

    /** The sentence the fade started on, or -1. */
    private var fadeFrom = -1
    private val fading: Boolean get() = fadeFrom >= 0

    override fun timerChosen() {
        // (The loop looks again right away: it may have been waiting for something else.)
        if (playing && player.ready) tick()
    }

    override fun setTimer(choice: SleepChoice) {
        super.setTimer(choice)
        stopFade()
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
     * same length: see [SleepTimer.startAgain].
     */
    private fun timerEnded(chapterHeard: Boolean = false) {
        val list = clips ?: return
        val from = SleepTimer.startAgain(list, index, fadeFrom, chapterHeard)
        Log.i(TAG, "Read-aloud: sleep timer ended")
        stopPlaying()
        setTimer(sleepChoice)
        setCurrent(from)
        savePlace()
        message = ListenMessage.TIMER
        if (opened == list[from].audio) player.seek(list[from].beginMs)
    }

    // ---- what the buttons do ----------------------------------------------------------------------

    override fun pause() {
        if (fading) return timerEnded()
        super.pause()
    }

    override fun resume() {
        val c = clip ?: return
        if (opened != c.audio) open(c) else if (player.ready) startPlayer()
    }

    override fun step(forward: Boolean) {
        val list = clips ?: return
        val c = clip ?: return
        val i = if (forward) ClipOrder.next(list, index, stepMs) ?: return
        else ClipOrder.previous(list, index, player.positionMs - c.beginMs, stepMs)
        fadeFrom = -1 // the reader is somewhere else now
        go(i)
    }

    override fun speedChanged() {
        if (playing && player.ready) startPlayer() else ListenService.changed()
    }

    override fun touchedText(unit: SliceUnit, p: Pagination, at: Offset, slop: Float) {
        scope.launch {
            val list = loadClips()
            val path = fileOf(unit.chapter) ?: return@launch
            val lines = marksIn(path)?.lines ?: return@launch
            val pl = SlicePlace.of(unit, p.config)
            val hit = list.indices.filter { list[it].chapter == path }.mapNotNull { i ->
                val d = lines[list[i].id].orEmpty().filter { ReadAloudPages.holds(unit, unit.chapter, it) }.minOfOrNull { distance(pl.rect(it), at) }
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

    private var marksJob: Job? = null

    private fun setCurrent(i: Int) {
        val chapterChanged = clips?.getOrNull(i)?.chapter != clip?.chapter
        index = i
        val rested = rested
        if (rested) savePlace()
        if (chapterChanged) current = null
        findLines()
        if (playing && rested) app.listening()
        ListenService.changed()
    }

    override fun findLines() {
        val c = clip ?: return
        marksJob?.cancel()
        marksJob = scope.launch {
            val m = marksIn(c.chapter)
            if (clip !== c) return@launch
            show(m?.let { Lines(it.chapter, it.lines[c.id].orEmpty()) })
        }
    }

    override fun heard(): Float? {
        val c = clip ?: return null
        val end = if (c.endMs >= 0) c.endMs else player.durationMs
        val pos = if (player.ready) player.positionMs else c.beginMs
        return ((pos - c.beginMs).toFloat() / (end - c.beginMs).coerceAtLeast(1)).coerceIn(0f, 1f)
    }
}
