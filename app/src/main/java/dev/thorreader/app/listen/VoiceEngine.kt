package dev.thorreader.app.listen

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import dev.thorreader.app.AppLanguage
import dev.thorreader.app.TAG
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android's speech engine. Main thread only; its answers come back there too, and those of an engine that was closed
 * meanwhile are ignored.
 */
class VoiceEngine(private val context: Context, private val events: Events) {
    interface Events {
        /** The sound of [id] starts. */
        fun started(id: String)

        /** The word at the character [offset] of [id] is being said (not every engine tells). */
        fun reached(id: String, offset: Int)
        fun done(id: String)

        /** [problem]: what is missing, or null for anything else. */
        fun failed(id: String, problem: ListenMessage?)
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var readyFor: Locale? = null
    private val one = Mutex()

    /** The package of the engine used last. */
    var packageName: String? = null
        private set

    /** Starts the engine if needed and gives it a voice for [language]; what is wrong, or null. */
    suspend fun prepare(language: Locale): ListenMessage? = one.withLock {
        val t = tts ?: open() ?: return ListenMessage.NO_ENGINE
        if (readyFor == language) return null
        val problem = withContext(Dispatchers.IO) { choose(t, language) }
        if (tts !== t) return ListenMessage.CANT
        readyFor = language.takeIf { problem == null }
        return problem
    }

    private suspend fun open(): TextToSpeech? {
        val up = CompletableDeferred<Int>()
        val t = TextToSpeech(context) { up.complete(it) }
        var ok = false
        try {
            ok = withTimeoutOrNull(START_MS) { up.await() } == TextToSpeech.SUCCESS
        } finally {
            if (!ok) runCatching { t.shutdown() }
        }
        if (!ok) {
            Log.w(TAG, "Voice: no speech engine")
            return null
        }
        packageName = t.defaultEngine
        t.setAudioAttributes(SoundShare.SPEECH)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun tell(what: () -> Unit) {
                main.post { if (tts === t) what() }
            }

            override fun onStart(id: String) = tell { events.started(id) }
            override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) = tell { events.reached(id, start) }
            override fun onDone(id: String) = tell { events.done(id) }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String) = tell { events.failed(id, null) }
            override fun onError(id: String, code: Int) = tell {
                Log.w(TAG, "Voice: error $code")
                events.failed(
                    id,
                    when (code) {
                        TextToSpeech.ERROR_NOT_INSTALLED_YET -> ListenMessage.NOT_INSTALLED
                        TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> ListenMessage.INTERNET
                        else -> null
                    },
                )
            }

            // (Ours are not asked about any more: see VoiceListener. Another reason is an engine that gave up.)
            override fun onStop(id: String, interrupted: Boolean) = tell { events.failed(id, null) }
        })
        tts = t
        return t
    }

    /** Asks the engine, which can take a while: not on the main thread. */
    private fun choose(t: TextToSpeech, language: Locale): ListenMessage? {
        val wanted = VoiceLanguage.withCountry(language, listOfNotNull(runCatching { t.defaultVoice }.getOrNull()?.locale) + AppLanguage.ofConsole(context))
        when (t.setLanguage(wanted)) {
            TextToSpeech.LANG_MISSING_DATA -> return ListenMessage.NOT_INSTALLED
            TextToSpeech.LANG_NOT_SUPPORTED -> return ListenMessage.LANGUAGE
        }
        val chosen = runCatching { t.voice }.getOrNull()
        val all = runCatching { t.voices }.getOrNull().orEmpty().filterNotNull()
        val choice = VoiceChoice.of(chosen?.let(::info), all.map(::info), network = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null)
        Log.i(TAG, "Voice: $wanted, ${choice.name ?: choice.problem ?: "the engine's own"} ($packageName)")
        choice.problem?.let { return it }
        if (choice.name != null && choice.name != chosen?.name) all.firstOrNull { it.name == choice.name }?.let { t.voice = it }
        return null
    }

    private fun info(v: Voice) = VoiceInfo(
        v.name, v.locale, v.isNetworkConnectionRequired, TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty(), v.quality,
    )

    /** Says [text], alone or after what is being said. The [speed] is kept by the engine for this text. False: the engine is gone. */
    fun say(id: String, text: String, speed: Float, after: Boolean): Boolean {
        val t = tts ?: return false
        t.setSpeechRate(speed)
        return t.speak(text, if (after) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS
    }

    /** Is something being said? False also when the engine died, which it doesn't tell. */
    suspend fun speaking(): Boolean {
        val t = tts ?: return false
        return withContext(Dispatchers.IO) { runCatching { t.isSpeaking }.getOrDefault(false) }
    }

    fun hush() {
        tts?.let { runCatching { it.stop() } }
    }

    /** The next [prepare] starts the engine again, with what was changed in Android's settings. */
    fun close() {
        val t = tts ?: return
        tts = null
        readyFor = null
        runCatching { t.shutdown() }
    }

    companion object {
        private const val START_MS = 10_000L

        val MAX_TEXT: Int get() = TextToSpeech.getMaxSpeechInputLength()
    }
}
