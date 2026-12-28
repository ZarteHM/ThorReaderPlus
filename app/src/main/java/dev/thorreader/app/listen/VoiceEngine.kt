package dev.thorreader.app.listen

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import dev.thorreader.app.AppLanguage
import dev.thorreader.app.TAG
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SpeechEngines(val all: List<SpeechEngine>, val current: SpeechEngine?)

/**
 * The player lives on the main thread. Lookups and samples have their own connections on IO.
 * Answers from a player that has since closed are ignored.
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

    private val prefs = context.getSharedPreferences("listen", Context.MODE_PRIVATE)

    suspend fun engines(): SpeechEngines = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
        val all = pm.queryIntentServices(intent, 0).mapNotNull { result ->
            val service = result.serviceInfo ?: return@mapNotNull null
            val app = service.applicationInfo
            SpeechEngine(service.packageName, app.loadLabel(pm).toString(), app.flags and ApplicationInfo.FLAG_SYSTEM != 0)
        }.distinctBy { it.packageName }
        val default = Settings.Secure.getString(context.contentResolver, "tts_default_synth")
        SpeechEngines(all, SpeechEngine.pick(all, prefs.getString(ENGINE, null), default))
    }

    /** A separate connection so a slow list doesn't hold up the next sentence. */
    suspend fun voices(engine: String, language: Locale): List<NumberedVoice>? = withContext(Dispatchers.IO) {
        val t = connect(engine) ?: return@withContext null
        try {
            VoiceChoice.numbered(wanted(t, language), t.voices?.filterNotNull()?.map(::info) ?: return@withContext null)
        } finally {
            runCatching { t.shutdown() }
        }
    }

    /** A sample owns its connection until completion or cancellation. It never queues a second sentence. */
    suspend fun sample(engine: String, language: Locale, text: String, speed: Float, takeSound: () -> Boolean): ListenMessage? =
        withContext(Dispatchers.IO) {
            val t = connect(engine) ?: return@withContext ListenMessage.CANT
            try {
                choose(t, language, engine, connected())?.let { return@withContext it }
                val done = CompletableDeferred<Int>()
                t.setAudioAttributes(SoundShare.SPEECH)
                t.setSpeechRate(speed)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String) {}
                    override fun onDone(id: String) { done.complete(TextToSpeech.SUCCESS) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String) { done.complete(TextToSpeech.ERROR) }
                    override fun onError(id: String, code: Int) { done.complete(code) }
                    override fun onStop(id: String, interrupted: Boolean) { done.complete(TextToSpeech.ERROR) }
                })
                if (!withContext(Dispatchers.Main) { takeSound() }) return@withContext ListenMessage.CANT
                ensureActive()
                if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sample") != TextToSpeech.SUCCESS) return@withContext ListenMessage.CANT
                val result = withTimeoutOrNull(60_000L) { done.await() }
                if (result == TextToSpeech.SUCCESS) null else problem(result) ?: ListenMessage.CANT
            } finally {
                runCatching { t.stop() }
                runCatching { t.shutdown() }
            }
        }

    private fun problem(code: Int?) = when (code) {
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> ListenMessage.NOT_INSTALLED
        TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> ListenMessage.INTERNET
        else -> null
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var readyFor: Locale? = null
    private var connectedWhenReady = false
    private val one = Mutex()

    /** The package of the engine used last. */
    var packageName: String? = null
        private set

    /** Starts the engine if needed and gives it a voice for [language]; what is wrong, or null. */
    suspend fun prepare(language: Locale): ListenMessage? = one.withLock {
        try {
            // (One that is there but doesn't start isn't a missing one.)
            val t = tts ?: open() ?: return if (engines().current == null) ListenMessage.NO_ENGINE else ListenMessage.CANT
            val name = requireNotNull(packageName)
            val network = withContext(Dispatchers.IO) { connected() }
            if (readyFor == language && connectedWhenReady == network) return null
            readyFor = null
            val problem = withContext(Dispatchers.IO) { choose(t, language, name, network) }
            if (tts !== t) return ListenMessage.CANT
            connectedWhenReady = network
            readyFor = language.takeIf { problem == null }
            problem
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Voice: cannot prepare", e)
            ListenMessage.CANT
        }
    }

    private suspend fun connect(engine: String): TextToSpeech? {
        val up = CompletableDeferred<Int>()
        val t = TextToSpeech(context, { up.complete(it) }, engine)
        var ok = false
        try {
            ok = withTimeoutOrNull(START_MS) { up.await() } == TextToSpeech.SUCCESS
            return if (ok) t else null
        } finally {
            if (!ok) runCatching { t.shutdown() }
        }
    }

    private suspend fun open(): TextToSpeech? {
        val engine = engines().current?.packageName ?: return null
        var opened: TextToSpeech? = null
        val t = try {
            withContext(Dispatchers.IO) { connect(engine).also { opened = it } } ?: return null
        } catch (e: CancellationException) {
            opened?.let(::shutdown)
            throw e
        }
        packageName = engine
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
                events.failed(id, problem(code))
            }

            // (Ours are not asked about any more: see VoiceListener. Another reason is an engine that gave up.)
            override fun onStop(id: String, interrupted: Boolean) = tell { events.failed(id, null) }
        })
        tts = t
        return t
    }

    private fun connected() = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

    private fun wanted(t: TextToSpeech, language: Locale) =
        VoiceLanguage.withCountry(language, listOfNotNull(runCatching { t.defaultVoice }.getOrNull()?.locale) + AppLanguage.ofConsole(context))

    /** Some engines report missing language data even though the chosen voice is installed. */
    private fun choose(t: TextToSpeech, language: Locale, engine: String, network: Boolean): ListenMessage? {
        val wanted = wanted(t, language)
        val saved = prefs.getString(voiceKey(engine, language), null)
        val all by lazy { runCatching { t.voices }.getOrNull().orEmpty().filterNotNull() }
        val voices by lazy { all.map(::info) }
        if (saved != null && VoiceChoice.preferred(saved, wanted, voices, network) != null) {
            if (t.setVoice(all.first { it.name == saved }) == TextToSpeech.SUCCESS) return null
            return ListenMessage.CANT
        }
        when (t.setLanguage(wanted)) {
            TextToSpeech.LANG_MISSING_DATA -> return ListenMessage.NOT_INSTALLED
            TextToSpeech.LANG_NOT_SUPPORTED -> return ListenMessage.LANGUAGE
        }
        val chosen = runCatching { t.voice }.getOrNull()
        val choice = VoiceChoice.of(chosen?.let(::info), voices, network)
        Log.i(TAG, "Voice: $wanted, ${choice.name ?: choice.problem ?: "the engine's own"} ($engine)")
        choice.problem?.let { return it }
        if (choice.name != null && choice.name != chosen?.name) {
            val voice = all.first { it.name == choice.name }
            if (t.setVoice(voice) != TextToSpeech.SUCCESS) return ListenMessage.CANT
        }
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
        shutdown(t)
    }

    /** shutdown can wait for an outstanding voice request, even after its coroutine was cancelled. */
    private fun shutdown(t: TextToSpeech) {
        CoroutineScope(Dispatchers.IO).launch { runCatching { t.shutdown() } }
    }

    companion object {
        const val ENGINE = "voice_engine"
        fun voiceKey(engine: String, language: Locale) = "voice_of_${engine}_${language.language}"

        private const val START_MS = 10_000L

        val MAX_TEXT: Int get() = TextToSpeech.getMaxSpeechInputLength()
    }
}
