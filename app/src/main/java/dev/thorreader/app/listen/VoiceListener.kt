package dev.thorreader.app.listen

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import dev.thorreader.app.AppLanguage
import dev.thorreader.app.HostActivity
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.Screen
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.Anchor
import dev.thorreader.app.engine.ChapterText
import dev.thorreader.app.engine.Pagination
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SlicePlace
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.io.SafFile
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Listening to a text book without audio of its own: Android's voice says its sentences one after the other. A sentence is
 * known by its letters in its chapter, so it is found again at every text size ([ChapterText]).
 */
class VoiceListener(app: ThorApp, session: ReaderSession) :
    Listener(app, session, Anchor(session.book.posChapter, session.book.posFraction)) {

    /** The sentences of a chapter, and where they are in the layout [layout]. */
    private class Chapter(val number: Int, val layout: String, val text: ChapterText, val sentences: List<Sentence>)

    /** Something the engine was asked to say. */
    private class Said(val chapter: Int, val sentence: Sentence)

    private var here: Chapter? = null
    private var index = -1

    /** The chapter with text that comes after the chapter [aheadOf], read ahead. */
    private var ahead: Chapter? = null
    private var aheadOf = -1

    private val sentence: Sentence? get() = here?.sentences?.getOrNull(index)

    // ---- the book ----------------------------------------------------------------------------------

    /** Looked up once the book is open: a book with its own audio is read by an [AudioListener] instead ([found]). */
    fun look(found: (AudioListener) -> Unit) {
        val b = session.book
        scope.launch {
            val audio = if (session.format != BookFormat.EPUB) null else withContext(Dispatchers.IO) {
                runCatching { OverlayBook.open(app, SafFile.open(app, Uri.parse(b.uri)), "b${b.id}-${b.sizeBytes}") }.getOrNull()
            }
            if (closed) {
                audio?.close()
                return@launch
            }
            if (audio != null) {
                Log.i(TAG, "Read-aloud: '${b.title}' has audio")
                return@launch found(AudioListener(app, session, openedAt, audio))
            }
            bookLanguage = VoiceLanguage.of(session.bookLanguage())
            available = true
        }
    }

    /** The language the book says it is in; null: it doesn't, or not clearly. */
    var bookLanguage by mutableStateOf<Locale?>(null)
        private set

    private val languageKey = "voice_device_${session.book.id}"

    /** Read in the language of the device whatever the book says (kept for this book). */
    var deviceLanguage by mutableStateOf(prefs.getBoolean(languageKey, false))
        private set

    /** The language of the console, not the one of the app: its voices are there. */
    val device: Locale = AppLanguage.ofConsole(app).first()

    val language: Locale get() = bookLanguage?.takeIf { !deviceLanguage } ?: device

    fun chooseLanguage(device: Boolean) {
        if (device == deviceLanguage) return
        stopSample()
        checkJob?.cancel()
        engine.close()
        deviceLanguage = device
        prefs.edit().putBoolean(languageKey, device).apply()
        settingsChanged()
    }

    /** The sentences of chapter [number] on the pages there are now. */
    private suspend fun load(number: Int): Chapter {
        while (true) {
            val layout = snapshotFlow { session.pagination?.layoutId }.first { it != null }!!
            val text = session.words.known(number, layout) ?: session.textOf(number, layout)
            if (text != null) {
                val html = withContext(Dispatchers.IO) { session.pageHtml(number) }
                val cutIn = language
                return withContext(Dispatchers.Default) {
                    Chapter(number, layout, text, Sentences.of(text.spoken(html?.let(text::paragraphs)), cutIn, VoiceEngine.MAX_TEXT))
                }.also { Log.d(TAG, "Voice: ${it.sentences.size} sentences in chapter ${number + 1}") }
            }
            // The text size is changing: the new pages come in a moment.
            withTimeoutOrNull(500) { snapshotFlow { session.pagination?.layoutId }.first { it != layout } }
        }
    }

    /** The first chapter with text from [number] on ([by] 1) or back (-1), or null. */
    private suspend fun loadFrom(number: Int, by: Int): Chapter? {
        var ch = number
        val count = session.chapterCount()
        while (ch in 0 until count) {
            load(ch).takeIf { it.sentences.isNotEmpty() }?.let { return it }
            ch += by
        }
        return null
    }

    private fun readAhead(after: Int) {
        if (aheadOf == after) return
        aheadJob?.cancel()
        aheadOf = after
        ahead = null
        aheadJob = scope.launch { ahead = loadFrom(after + 1, 1) }
    }

    private suspend fun chapterAfter(number: Int): Chapter? {
        if (aheadOf == number) aheadJob?.join()
        return ahead?.takeIf { aheadOf == number } ?: loadFrom(number + 1, 1)
    }

    // ---- where to start ------------------------------------------------------------------------------

    override suspend fun begin() {
        val first = firstHere()
        if (first == null) {
            stopPlaying()
            message = ListenMessage.BOOK_END
            return
        }
        retried = false
        go(first.first, first.second)
    }

    private suspend fun firstHere(pageOnly: Boolean = false): Pair<Chapter, Int>? {
        val p = snapshotFlow { session.pagination }.first { it != null }!!
        val units = p.views.getOrNull(session.viewIndex)?.units.orEmpty().filterIsInstance<SliceUnit>()
        val saved = if (pageOnly) null else VoicePlace.parse(savedPlace())
        if (saved != null && saved.chapter < session.chapterCount() && (untouched(p) || units.any { it.chapter == saved.chapter })) {
            val c = load(saved.chapter)
            val i = Sentences.at(c.sentences, saved.letter)
            if (i >= 0 && (untouched(p) || units.any { u -> u.chapter == c.number && c.on(u, i) })) return c to i
        }
        for (u in units) {
            val c = load(u.chapter)
            // (A sentence that began on the page before counts.)
            val word = c.text.wordsOn(u).firstOrNull() ?: continue
            Sentences.at(c.sentences, c.text.from(word)).takeIf { it >= 0 }?.let { return c to it }
        }
        if (pageOnly) return null
        // No text on this page (a cover, a picture): the next sentence.
        val at = units.lastOrNull() ?: return loadFrom(session.book.posChapter, 1)?.let { it to 0 }
        val c = load(at.chapter)
        val next = c.sentences.indexOfFirst { s ->
            c.text.lines(s.from, s.until).firstOrNull()?.let { it.page > at.page || (it.page == at.page && it.y0 >= at.y0) } == true
        }
        return if (next >= 0) c to next else loadFrom(at.chapter + 1, 1)?.let { it to 0 }
    }

    private fun Chapter.on(u: SliceUnit, i: Int): Boolean =
        text.lines(sentences[i].from, sentences[i].until).any { dev.thorreader.app.engine.ReadAloudPages.holds(u, number, it) }

    override val placed: Boolean get() = sentence != null
    override val place: String? get() = here?.let { c -> sentence?.let { VoicePlace(c.number, it.from).toString() } }

    // ---- saying ---------------------------------------------------------------------------------------

    private val sound = SoundShare(app, object : SoundShare.Events {
        override fun interrupted(back: Boolean) {
            stopSample()
            soundTaken(back)
        }
        override fun givenBack() = soundBack()
    })

    /** What the engine was asked to say, by its number; what comes from an earlier [round] isn't listened to. */
    private val asked = HashMap<String, Said>()
    private var round = 0
    private var last: String? = null
    private var saying: Said? = null
    private var startedAt = 0L

    /** The letter being said. */
    private var letter = 0

    /** Whatever looks for the next thing to say: only one at a time. */
    private var job: Job? = null
    private var aheadJob: Job? = null
    private var tickJob: Job? = null

    /** The engine was started again since a sentence was last heard to its end. */
    private var retried = false

    /** The buttons of the headphones are ours since it plays (see [SoundShare.claimButtons]). */
    private var claimed = false

    /** Grows with each answer of the engine. */
    private var answers = 0

    private val engine = VoiceEngine(app, object : VoiceEngine.Events {
        override fun started(id: String) {
            val said = asked[id] ?: return
            answers++
            count()
            prepared()
            // (Asked for before the time was up.)
            if (said.sentence !== saying?.sentence && saying != null && timeIsUp) return timerEnded(said.chapter, said.sentence)
            saying = said
            Log.d(TAG, "Voice: chapter ${said.chapter + 1}, letters ${said.sentence.from} to ${said.sentence.until}")
            letter = said.sentence.from
            startedAt = SystemClock.elapsedRealtime()
            sleep.run(startedAt)
            val c = here ?: return
            val i = Sentences.at(c.sentences, said.sentence.from)
            if (c.number == said.chapter && i != index) setCurrent(c, i)
            askNext()
        }

        override fun reached(id: String, offset: Int) {
            val said = asked[id]?.takeIf { it === saying } ?: return
            answers++
            count()
            letter = said.sentence.letterAt(offset)
            if (steps.size > 1) follow()
        }

        override fun done(id: String) {
            if (id !in asked) return
            answers++
            retried = false
            if (id == last) goOn()
        }

        override fun failed(id: String, problem: ListenMessage?) {
            if (id !in asked) return
            if (problem != null) fail(problem) else lost()
        }
    })

    private val timeIsUp: Boolean get() = sleep.left(SystemClock.elapsedRealtime()) == 0L

    private fun forget() {
        preparingVoice = false
        round++
        asked.clear()
        last = null
        saying = null
        tickJob?.cancel()
    }

    private fun ask(said: Said, after: Boolean): Boolean {
        val id = "$round.${asked.size}"
        asked[id] = said
        last = id
        return engine.say(id, said.sentence.text, app.settings.listenSpeed, after)
    }

    /** Says the sentence reached, from its start. */
    override fun resume() {
        job?.cancel()
        forget()
        engine.hush()
        sleep.hold(SystemClock.elapsedRealtime()) // until the voice is heard
        preparing()
        val mine = round
        preparingVoice = true
        job = scope.launch {
            val problem = engine.prepare(language)
            if (round != mine) return@launch // paused, or another sentence meanwhile
            preparingVoice = false
            if (problem != null) {
                engine.close()
                return@launch fail(problem)
            }
            val c = here ?: return@launch
            val s = sentence ?: return@launch
            if (!sound.take()) return@launch stopPlaying()
            if (!claimed) {
                claimed = true
                scope.launch(Dispatchers.IO) { runCatching { sound.claimButtons() }.onFailure { Log.w(TAG, "Voice: no headphone buttons (${it.message})") } }
            }
            letter = s.from
            if (ask(Said(c.number, s), after = false)) watchEngine() else lost()
        }
        ListenService.changed()
    }

    /** The sentence after this one waits in the engine, so that there is no gap. Not when listening may stop before it. */
    private fun askNext() {
        val c = here ?: return
        val s = sentence ?: return
        val next = c.sentences.getOrNull(index + 1)
        if (next == null) {
            readAhead(c.number)
            return
        }
        val left = sleep.left(SystemClock.elapsedRealtime())
        if (left != null && left < s.text.length * SLOW_MS / app.settings.listenSpeed) return
        ask(Said(c.number, next), after = true)
    }

    /** All that was asked for has been said: what comes next, in this chapter or the one after. */
    private fun goOn() {
        val c = here ?: return
        forget()
        sleep.hold(SystemClock.elapsedRealtime())
        if (index < c.sentences.lastIndex) {
            if (timeIsUp) return timerEnded(c.number, c.sentences[index + 1])
            setCurrent(c, index + 1)
            return resume()
        }
        preparing()
        val mine = round
        job?.cancel()
        job = scope.launch {
            val next = chapterAfter(c.number)
            if (round != mine) return@launch
            if (next == null) return@launch end(ListenMessage.BOOK_END)
            if (timeIsUp || sleepChoice == SleepChoice.CHAPTER) {
                here = next
                return@launch timerEnded(next.number, next.sentences[0])
            }
            setCurrent(next, 0)
            resume()
        }
    }

    /** Without an answer the engine may have died, which nothing tells: asked now and then, only while it reads. */
    private fun watchEngine() {
        tickJob?.cancel()
        tickJob = scope.launch {
            var silent = 0
            while (playing) {
                val before = answers
                delay(LOOK_MS)
                showMinutes()
                silent = if (engine.speaking() || answers != before) 0 else silent + 1
                if (silent >= 2) return@launch lost()
            }
        }
    }

    /** The engine gave up: started again once, then it is said. */
    private fun lost() {
        Log.w(TAG, "Voice: the engine stopped answering" + if (retried) " again" else "")
        engine.close()
        if (retried) return fail(ListenMessage.CANT)
        retried = true
        if (playing) resume()
    }

    override fun hush() {
        claimed = false
        job?.cancel()
        forget()
        engine.hush()
    }

    override fun release() {
        stopSample()
        aheadJob?.cancel()
        pagesJob?.cancel()
        checkJob?.cancel()
        ahead = null
        aheadOf = -1
        engine.close()
        sound.giveBack()
    }

    /** No fade: the sentence was said to its end. Play starts at the next one, [s]. */
    private fun timerEnded(chapter: Int, s: Sentence) {
        Log.i(TAG, "Read-aloud: sleep timer ended")
        stopPlaying()
        setTimer(sleepChoice)
        here?.takeIf { it.number == chapter }?.let { setCurrent(it, Sentences.at(it.sentences, s.from)) }
        savePlace()
        message = ListenMessage.TIMER
    }

    // ---- what the buttons do ----------------------------------------------------------------------------

    override fun play() {
        retried = false
        super.play()
    }

    /** Sentence [i] of [c] becomes the one being read. */
    private fun go(c: Chapter, i: Int) {
        setCurrent(c, i)
        savePlace()
        message = null
        if (playing) resume()
    }

    override fun step(forward: Boolean) {
        val c = here ?: return
        val elapsed = if (saying != null) SystemClock.elapsedRealtime() - startedAt else 0L
        val to = if (forward) index + 1 else if (elapsed > 2000) index else index - 1
        if (to in c.sentences.indices) return go(c, to)
        // Into another chapter: this sentence stops meanwhile.
        job?.cancel()
        forget()
        engine.hush()
        sleep.hold(SystemClock.elapsedRealtime())
        if (playing) preparing()
        val mine = round
        job = scope.launch {
            val other = if (forward) chapterAfter(c.number) else loadFrom(c.number - 1, -1)
            if (round != mine) return@launch
            prepared()
            // The first sentence of the book, or its last.
            if (other == null) { if (forward) end(ListenMessage.BOOK_END) else go(c, index) } else go(other, if (forward) 0 else other.sentences.lastIndex)
        }
    }

    override fun speedChanged() {
        if (playing && saying != null) resume() else ListenService.changed()
    }

    override fun touchedText(unit: SliceUnit, p: Pagination, at: Offset, slop: Float) {
        scope.launch {
            val c = here?.takeIf { it.number == unit.chapter && it.layout == p.layoutId } ?: load(unit.chapter)
            if (c.layout != p.layoutId) return@launch
            val pl = SlicePlace.of(unit, p.config)
            val word = c.text.wordNear(unit, pl.ptX(at.x), pl.ptY(at.y), slop / pl.scale) ?: return@launch
            val i = Sentences.at(c.sentences, c.text.from(word))
            if (!on || i < 0) return@launch
            following = true
            retried = false
            willPlay()
            go(c, i)
        }
    }

    // ---- choosing a voice -------------------------------------------------------------------------------

    private var settingsOpened = false
    private var checkJob: Job? = null
    private var preparingVoice = false
    private var sampleJob: Job? = null
    var sampleProblem by mutableStateOf<ListenMessage?>(null)
        private set
    var refresh by mutableStateOf(0)
        private set
    var chosenEngine by mutableStateOf(prefs.getString(VoiceEngine.ENGINE, null))
        private set

    private var fromBar = false

    override fun openSettings() {
        touches++
        speedsOpen = false
        fromBar = true
        app.menuScreen = if (app.settings.mode == ReadingMode.BOTTOM) Screen.BOTTOM else Screen.TOP
    }

    fun takeVoiceRequest(): Boolean = fromBar.also { fromBar = false }

    suspend fun engines() = engine.engines()
    suspend fun voices(name: String, locale: Locale) = engine.voices(name, locale)
    fun savedVoice(name: String): String? = prefs.getString(VoiceEngine.voiceKey(name, language), null)

    fun chooseEngine(name: String) {
        prefs.edit().putString(VoiceEngine.ENGINE, name).apply()
        chosenEngine = name
        applyChoice(name)
    }

    fun chooseVoice(name: String, voice: VoiceInfo?) {
        if (voice != null && !voice.installed) {
            stopSample()
            if (!show(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(name))) sampleProblem = ListenMessage.NOT_INSTALLED
            return
        }
        prefs.edit().putString(VoiceEngine.voiceKey(name, language), voice?.name).apply()
        applyChoice(name)
    }

    /** The same language can now mean a different voice. Forget the prepared engine too. */
    private fun applyChoice(name: String) {
        stopSample()
        checkJob?.cancel()
        engine.close()
        if (playing) return settingsChanged()
        val locale = language
        sampleJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val text = sentence?.text ?: firstHere(pageOnly = true)?.let { (chapter, i) -> chapter.sentences[i].text }
                if (text == null) {
                    sampleProblem = ListenMessage.CANT
                    return@launch
                }
                val excerpt = text.take(200).dropLastWhile { it.isHighSurrogate() }
                sampleProblem = engine.sample(name, locale, excerpt, app.settings.listenSpeed, sound::take)
                if (message?.opens == true && sampleProblem != ListenMessage.CANT) message = sampleProblem
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Voice: cannot play sample", e)
                sampleProblem = ListenMessage.CANT
            } finally {
                if (sampleJob == coroutineContext[Job]) {
                    sampleJob = null
                    sound.giveBack()
                }
            }
        }
        sampleJob?.start()
    }

    fun stopSample() {
        sampleProblem = null
        val job = sampleJob ?: return
        sampleJob = null
        job.cancel()
        sound.giveBack()
    }

    override fun willPlay() {
        stopSample()
        super.willPlay()
    }

    override fun close() {
        stopSample()
        super.close()
    }

    fun openStore() {
        if (!show(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.tts"))) &&
            !show(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.tts")))) {
            sampleProblem = ListenMessage.NO_ENGINE
        }
    }

    /** Android's page of the speech engines and their voices, or the nearest there is. */
    fun openVoiceSettings() {
        listOf("com.android.settings.TTS_SETTINGS", Settings.ACTION_ACCESSIBILITY_SETTINGS, Settings.ACTION_SETTINGS).firstOrNull { show(Intent(it)) }
    }

    private fun show(what: Intent): Boolean {
        val from = HostActivity.front() ?: return false
        return runCatching { from.startActivity(what) }
            .onSuccess { settingsOpened = true }
            .onFailure { Log.w(TAG, "Voice: ${what.action} did not open (${it.message})") }.isSuccess
    }

    override fun appBack() {
        if (!settingsOpened && message?.opens != true) return
        if (settingsOpened) refresh++
        settingsOpened = false
        stopSample()
        engine.close() // another engine may have been chosen
        settingsChanged()
    }

    /** Another voice, engine or language: heard at once if it reads; if something was wrong, looks whether it still is. */
    private fun settingsChanged() {
        if (!on) return
        // (Between two chapters nothing is being said: the next sentence gets the new voice.)
        if (playing) {
            if (preparingVoice || asked.isNotEmpty()) resume()
            return
        }
        val before = message?.takeIf { it.opens } ?: return
        checkJob?.cancel()
        checkJob = scope.launch {
            val now = engine.prepare(language)
            if (!playing && message == before) message = now
        }
    }

    // ---- the pages ------------------------------------------------------------------------------------------

    private var pagesJob: Job? = null

    private fun setCurrent(c: Chapter, i: Int) {
        val rested = rested
        here = c
        index = i
        letter = c.sentences[i].from
        if (rested) savePlace()
        findLines()
        if (playing && rested) app.listening()
        ListenService.changed()
    }

    override fun findLines() {
        val c = here ?: return
        val s = sentence ?: return
        pagesJob?.cancel()
        if (c.layout == session.pagination?.layoutId) return show(Lines(c.number, c.text.lines(s.from, s.until, whole = true)))
        // Other pages since: the same letters, somewhere else.
        show(null)
        pagesJob = scope.launch {
            val new = load(c.number)
            val now = sentence ?: return@launch
            if (here !== c) return@launch
            here = new
            index = Sentences.at(new.sentences, now.from)
            findLines()
        }
    }

    override fun heard(): Float? = here?.let { c -> sentence?.let { c.text.share(it.from, it.until, letter) } }

    private companion object {
        /** A slow voice, for each character at normal speed. */
        const val SLOW_MS = 100L
        const val LOOK_MS = 3000L
    }
}
