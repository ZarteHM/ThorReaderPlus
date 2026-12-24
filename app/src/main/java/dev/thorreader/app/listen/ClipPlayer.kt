package dev.thorreader.app.listen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.util.Log
import dev.thorreader.app.TAG

/**
 * Plays one audio file at a time with Android's own MediaPlayer, and shares the sound with the other
 * apps. Main thread only. Every answer of a player that was replaced meanwhile is ignored.
 */
class ClipPlayer(private val context: Context, private val events: Events) {
    interface Events {
        /** Ready at the place asked for (after [open] or [seek]). */
        fun ready()
        fun ended()
        fun failed(what: String)

        /** Another app takes the sound, or the headphones are gone. [back]: it will be given back. */
        fun interrupted(back: Boolean)

        /** The sound is ours again after an interruption with `back`. */
        fun givenBack()
    }

    private var mp: MediaPlayer? = null
    private var prepared = false
    private var seeking = false

    /** Where to start once the file is ready: another sentence can be asked for before that. */
    private var startAt = 0L

    /** Lowered by the system for another app's short sound; multiplied with [fade]. */
    private var duck = 1f

    /** 1, or lower while the sleep timer fades the sound out. Once paused, heard only from the next [play] on. */
    var fade = 1f
        set(value) {
            if (field == value) return
            field = value
            if (runCatching { prepared && mp?.isPlaying == true }.getOrDefault(false)) applyVolume()
        }

    private fun applyVolume() {
        val v = duck * fade
        runCatching { mp?.setVolume(v, v) }
    }

    val ready: Boolean get() = prepared && !seeking
    val positionMs: Long get() = if (prepared) mp?.currentPosition?.toLong() ?: 0L else 0L
    val durationMs: Long get() = if (prepared) mp?.duration?.toLong() ?: 0L else 0L

    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    fun open(source: MediaDataSource, atMs: Long) {
        release()
        val p = MediaPlayer()
        mp = p
        startAt = atMs
        try {
            p.setAudioAttributes(attributes)
            p.setOnPreparedListener {
                if (mp === p) {
                    prepared = true
                    seek(startAt)
                }
            }
            p.setOnSeekCompleteListener {
                if (mp === p && seeking) {
                    seeking = false
                    events.ready()
                }
            }
            p.setOnCompletionListener { if (mp === p && !seeking) events.ended() }
            p.setOnErrorListener { _, what, extra ->
                if (mp === p) {
                    release()
                    events.failed("$what / $extra")
                }
                true
            }
            p.setDataSource(source)
            p.prepareAsync()
        } catch (e: Exception) {
            release()
            events.failed(e.message ?: e.javaClass.simpleName)
        }
    }

    fun seek(ms: Long) {
        val p = mp ?: return
        if (!prepared) {
            startAt = ms
            return
        }
        seeking = true
        p.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
    }

    /** Starts (or changes the speed of what plays). False: another app keeps the sound (a call). */
    fun play(speed: Float): Boolean {
        val p = mp ?: return false
        if (!prepared) return false
        if (!takeSound()) return false
        return try {
            duck = 1f
            applyVolume()
            // (Setting a speed also starts it.) The voice keeps its pitch.
            p.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f).setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_DEFAULT)
            p.start()
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Read-aloud: could not start", e)
            false
        }
    }

    fun pause() {
        runCatching { mp?.takeIf { prepared && it.isPlaying }?.pause() }
    }

    fun release() {
        val p = mp ?: return
        mp = null
        prepared = false
        seeking = false
        runCatching { p.release() }
    }

    // ---- sharing the sound --------------------------------------------------------------------

    private val audio = context.getSystemService(AudioManager::class.java)
    private var hasSound = false
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    giveSoundBack()
                    events.interrupted(back = false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> events.interrupted(back = true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    duck = 0.25f
                    applyVolume()
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    duck = 1f
                    applyVolume()
                    events.givenBack()
                }
            }
        }
        .build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = events.interrupted(back = false)
    }

    private fun takeSound(): Boolean {
        if (hasSound) return true
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        hasSound = true
        context.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED)
        return true
    }

    /** Listening is over: other apps can go on. */
    fun giveSoundBack() {
        if (!hasSound) return
        hasSound = false
        audio.abandonAudioFocusRequest(request)
        runCatching { context.unregisterReceiver(unplugged) }
    }
}
