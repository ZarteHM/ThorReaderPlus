package dev.thorreader.app.listen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.util.Log
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the app alive while a book is listened to with the screens off or another app in front, and
 * gives Android its media controls (notification, lock screen, headphone buttons). It holds nothing
 * itself: the open book's [Listener] does the work. Runs from "Listen" to its end, paused or not.
 */
class ListenService : Service() {
    private lateinit var media: MediaSession
    private var cover: Bitmap? = null
    private var coverOf: Long = -1
    private var coverJob: Job? = null

    private val listener: Listener? get() = ThorApp.instance.session?.listen?.takeIf { it.on }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        makeChannel()
        media = MediaSession(this, "Thor Reader+").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { listener?.play() }
                override fun onPause() { listener?.let { if (it.playing) it.playPause() } }
                override fun onSkipToNext() { listener?.next() }
                override fun onSkipToPrevious() { listener?.previous() }
                override fun onStop() { listener?.stop("media controls") }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always, even to stop right after: Android asks for it once startForegroundService was called.
        try {
            startForeground(NOTIFICATION_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Read-aloud: Android refused the media notification", e)
        }
        when (intent?.action) {
            PLAY_PAUSE -> listener?.playPause()
            NEXT -> listener?.next()
            PREVIOUS -> listener?.previous()
        }
        if (listener == null) stopSelf()
        return START_NOT_STICKY
    }

    /** Swiped away from the recent apps: the reader is done. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        listener?.stop("app swiped away")
        stopSelf()
    }

    override fun onDestroy() {
        if (running === this) running = null
        coverJob?.cancel()
        media.release()
        super.onDestroy()
    }

    private var shown: Any? = null

    /** The sentence, the state or the speed changed. */
    private fun update() {
        val l = listener ?: return
        val now = listOf(l.playing, ThorApp.instance.settings.listenSpeed, chapter())
        if (now == shown) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build())
    }

    private fun chapter(): String? = ThorApp.instance.session?.let { s -> s.pagination?.labelAt(s.viewIndex) }

    private fun build(): Notification {
        val app = ThorApp.instance
        val words = app.words
        val book = app.session?.book
        val playing = listener?.playing == true
        val chapter = chapter()
        shown = listOf(playing, app.settings.listenSpeed, chapter)
        if (book != null && coverOf != book.id) loadCover(book.id, book.coverPath)
        media.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (playing) app.settings.listenSpeed else 0f,
                )
                .build(),
        )
        media.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, book?.title ?: "Thor Reader+")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, chapter ?: book?.author)
                .apply { cover?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
                .build(),
        )
        // The app as it is: its own launch intent brings back the screen the book is on.
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_listen)
            .setContentTitle(book?.title)
            .setContentText(chapter ?: book?.author)
            .setLargeIcon(cover)
            .setContentIntent(open)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(android.R.drawable.ic_media_previous, words.getString(R.string.previous_sentence), PREVIOUS))
            .addAction(
                if (playing) action(android.R.drawable.ic_media_pause, words.getString(R.string.pause), PLAY_PAUSE)
                else action(android.R.drawable.ic_media_play, words.getString(R.string.play), PLAY_PAUSE),
            )
            .addAction(action(android.R.drawable.ic_media_next, words.getString(R.string.next_sentence), NEXT))
            .setStyle(Notification.MediaStyle().setMediaSession(media.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun action(icon: Int, title: String, what: String): Notification.Action = Notification.Action.Builder(
        Icon.createWithResource(this, icon), title,
        PendingIntent.getForegroundService(this, 0, Intent(this, ListenService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE),
    ).build()

    private fun loadCover(id: Long, path: String?) {
        coverOf = id
        coverJob = ThorApp.instance.scope.launch {
            cover = withContext(Dispatchers.IO) { path?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() } } ?: return@launch
            shown = null
            update()
        }
    }

    companion object {
        private const val CHANNEL = "listening"

        /** Made again, it only takes the new name. */
        private fun makeChannel() = ThorApp.instance.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, ThorApp.instance.words.getString(R.string.listening), NotificationManager.IMPORTANCE_LOW).apply {
                description = ThorApp.instance.words.getString(R.string.listening_channel)
                setShowBadge(false)
            },
        )
        private const val NOTIFICATION_ID = 4243
        private const val PLAY_PAUSE = "play_pause"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"

        private var running: ListenService? = null

        fun start(app: ThorApp) {
            runCatching { app.startForegroundService(Intent(app, ListenService::class.java)) }
                .onFailure { Log.w(TAG, "Read-aloud: no media notification (${it.message})") }
        }

        fun changed() {
            running?.update()
        }

        /** The app has another language: its channel and its notification too. */
        fun languageChanged() {
            // (Its name is in Android's settings of the app, also while nobody listens.)
            val channels = ThorApp.instance.getSystemService(NotificationManager::class.java)
            if (running != null || channels.getNotificationChannel(CHANNEL) != null) makeChannel()
            running?.let {
                it.shown = null
                it.update()
            }
        }

        // (Not started yet: onStartCommand finds nobody listening and ends by itself.)
        fun stop(@Suppress("UNUSED_PARAMETER") app: ThorApp) {
            running?.let {
                it.stopForeground(STOP_FOREGROUND_REMOVE)
                it.stopSelf()
            }
        }
    }
}
