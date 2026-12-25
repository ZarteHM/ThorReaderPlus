package dev.thorreader.app.listen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlinx.coroutines.delay

/** Shares the sound with the other apps, for the audio of a book and for the voice. Main thread only. */
class SoundShare(private val context: Context, private val events: Events) {
    interface Events {
        /** Another app takes the sound, or the headphones are gone. [back]: it will be given back. */
        fun interrupted(back: Boolean)

        /** The sound is ours again after an interruption with `back`. */
        fun givenBack()

        /** Another app plays a short sound over ours, or is done. */
        fun lowered(low: Boolean) {}
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private var ours = false
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(SPEECH)
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    giveBack()
                    events.interrupted(back = false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> events.interrupted(back = true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> events.lowered(true)
                AudioManager.AUDIOFOCUS_GAIN -> {
                    events.lowered(false)
                    events.givenBack()
                }
            }
        }
        .build()

    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = events.interrupted(back = false)
    }

    /** False: another app keeps the sound (a call). */
    fun take(): Boolean {
        if (ours) return true
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        ours = true
        context.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED)
        return true
    }

    /**
     * Android gives the buttons of headphones to the app heard last, and the voice is heard from the engine's app: a moment
     * of silence of our own makes them ours. Not on the main thread.
     */
    suspend fun claimButtons() {
        val silence = ByteArray(SILENCE_HZ * 2 * SILENCE_MS / 1000)
        val track = AudioTrack.Builder()
            .setAudioAttributes(SPEECH)
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SILENCE_HZ).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(silence.size).build()
        try {
            track.write(silence, 0, silence.size)
            track.play()
            delay(SILENCE_MS + 100L)
        } finally {
            track.release()
        }
    }

    /** Listening is over: other apps can go on. */
    fun giveBack() {
        if (!ours) return
        ours = false
        audio.abandonAudioFocusRequest(request)
        runCatching { context.unregisterReceiver(unplugged) }
    }

    companion object {
        private const val SILENCE_HZ = 8000
        private const val SILENCE_MS = 200

        val SPEECH: AudioAttributes =
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }
}
