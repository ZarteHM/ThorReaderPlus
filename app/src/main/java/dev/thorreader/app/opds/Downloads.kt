package dev.thorreader.app.opds

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.facts
import dev.thorreader.app.fileSize
import dev.thorreader.app.percent
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Every download from a catalog (catalog window, Online shelf, a collection's missing volumes,
 * automatic downloads): waiting, running (bytes, size, speed), done, failed or cancelled - for
 * the Downloads screen, the library's badge and an Android notification with the progress.
 */
class Downloads(private val app: ThorApp) {
    enum class State { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

    /** Where a small picture of it is: the catalog's own, asked for only when its row shows. */
    data class Picture(val catalog: Catalog, val url: String) {
        companion object {
            fun of(c: Catalog, e: Opds.Entry): Picture? = e.thumbnail?.let { Picture(c, it) }
        }
    }

    class Job(val key: String, val title: String, val source: String, val picture: Picture? = null) {
        var state by mutableStateOf(State.QUEUED)
        var bytes by mutableLongStateOf(0L)
        /** Total size in bytes; -1 unknown. Page by page it is an estimate from the pages so far. */
        var total by mutableLongStateOf(-1L)
        /** [total] is that estimate. */
        var estimated by mutableStateOf(false)
        /** Bytes per second, over the last second or so. */
        var speed by mutableLongStateOf(0L)
        var error by mutableStateOf<UiText?>(null)
        var endedAt = 0L

        @Volatile var cancelled = false
        internal var retry: ((Job) -> Unit)? = null
        internal var lastAt = 0L
        internal var lastBytes = 0L

        val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else -1f
        val active: Boolean get() = state == State.QUEUED || state == State.RUNNING
        val canRetry: Boolean get() = (state == State.FAILED || state == State.CANCELLED) && retry != null
    }

    /** The rows, and what happens to them; without the app, so that it can be tested. Main thread only. */
    internal class JobList {
        /** Newest first. */
        val jobs = mutableStateListOf<Job>()

        private fun activeOne(key: String) = jobs.firstOrNull { it.key == key }?.takeIf { it.active }

        /** The row of [key] that is waiting or running, else a new one: [make]. */
        fun queue(key: String, make: () -> Job): Job = activeOne(key) ?: make().also(::add)

        /**
         * The row of a file that starts now: [job], its own if it had one, else the active one, else a new one.
         * Null: [job] was cancelled before it could start, and must not come back.
         */
        fun start(key: String, job: Job?, make: () -> Job): Job? {
            if (job?.cancelled == true) return null
            val j = queue(key, make)
            j.state = State.RUNNING
            j.cancelled = false
            j.error = null
            j.bytes = 0
            j.total = -1
            j.estimated = false
            j.speed = 0
            j.lastBytes = 0
            return j
        }

        /** True if it hadn't started: it ends here. A running one ends when its download sees it. */
        fun cancel(j: Job): Boolean {
            j.cancelled = true
            if (j.state != State.QUEUED) return false
            j.state = State.CANCELLED
            return true
        }

        private fun add(j: Job) {
            jobs.removeAll { it.key == j.key && !it.active }
            jobs.add(0, j)
            // Keep the screen short: the oldest finished ones go.
            while (jobs.size > MAX_JOBS) {
                val old = jobs.lastOrNull { !it.active } ?: break
                jobs.remove(old)
            }
        }
    }

    private val list = JobList()

    /** Newest first. */
    val jobs get() = list.jobs

    var screenOpen by mutableStateOf(false)

    val active: List<Job> get() = jobs.filter { it.active }

    private fun find(key: String) = jobs.firstOrNull { it.key == key }

    /** Waiting for its turn ("Download all", automatic downloads). */
    suspend fun queue(key: String, title: String, source: String, picture: Picture? = null): Job = withContext(Dispatchers.Main) {
        list.queue(key) { Job(key, title, source, picture) }
    }

    /** Starting now, in its waiting row [job] if it has one. Null: that one was cancelled meanwhile, don't download it. */
    suspend fun start(
        key: String, title: String, source: String, picture: Picture? = null, job: Job? = null, retry: (Job) -> Unit,
    ): Job? = withContext(Dispatchers.Main) {
        val j = list.start(key, job) { Job(key, title, source, picture) } ?: return@withContext null
        j.lastAt = System.currentTimeMillis()
        j.retry = retry
        askForNotifications()
        notifyNow()
        j
    }

    /** Bytes so far (and the size, when known). Speed and the notification follow, a few times a second at most. */
    fun progress(j: Job, bytes: Long, total: Long) {
        val now = System.currentTimeMillis()
        j.bytes = bytes
        if (total > 0) j.total = total
        val dt = now - j.lastAt
        if (dt >= 1000) {
            val instant = (bytes - j.lastBytes) * 1000 / dt
            j.speed = if (j.speed == 0L) instant else (j.speed + instant) / 2
            j.lastAt = now
            j.lastBytes = bytes
            app.scope.launch { notifyNow() }
        }
    }

    suspend fun finish(j: Job, error: UiText?) = withContext(Dispatchers.Main) {
        j.state = when {
            j.cancelled -> State.CANCELLED
            error == null -> State.DONE
            else -> State.FAILED
        }
        if (j.state == State.DONE && (j.total <= 0 || j.estimated)) j.total = j.bytes
        j.error = error.takeIf { j.state == State.FAILED }
        j.speed = 0
        j.endedAt = System.currentTimeMillis()
        // A retry from this screen goes straight to Catalogs: the Online rows learn it worked here.
        if (j.state == State.DONE) app.online.downloadDone(j.key)
        notifyNow()
    }

    fun cancel(j: Job) {
        if (list.cancel(j)) {
            j.endedAt = System.currentTimeMillis()
            notifyNow()
        }
    }

    /** Its row stays where it is, waiting again: nothing moves under a finger. */
    fun retry(j: Job) {
        if (!j.canRetry) return
        j.cancelled = false
        j.error = null
        j.speed = 0
        j.state = State.QUEUED
        notifyNow()
        j.retry?.invoke(j)
    }

    /** A retry of [key] has ended with [error] (null: well). If it never started (it was in the library already), its row says so. */
    suspend fun retried(key: String, error: UiText?) {
        if (error != null) withContext(Dispatchers.Main) { app.online.downloadFailed(key, error) }
        withContext(Dispatchers.Main) { find(key)?.takeIf { it.state == State.QUEUED } }?.let { finish(it, error) }
    }

    fun clearFinished() {
        jobs.removeAll { !it.active }
        notifyNow()
    }

    // ---- Android notification ----------------------------------------------------------------------

    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private var channelMade = false
    private var finishedShown = false

    private fun allowed() = app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Android 13+: ask once, the first time something downloads. */
    private fun askForNotifications() {
        if (allowed()) return
        val prefs = app.getSharedPreferences("opds", Context.MODE_PRIVATE)
        if (prefs.getBoolean("notif_asked", false)) return
        val ask = app.askNotifications ?: return
        prefs.edit().putBoolean("notif_asked", true).apply()
        ask()
    }

    /** The app has another language: the channel's name in it, and the notification if it is showing. */
    fun languageChanged() {
        if (channelMade || nm.getNotificationChannel(CHANNEL) != null) runCatching { makeChannel() }
        if (jobs.any { it.active }) notifyNow()
        else if (finishedShown && nm.activeNotifications.any { it.id == NOTIFICATION_ID }) {
            finishedShown = false
            notifyNow()
        }
    }

    private fun makeChannel() = nm.createNotificationChannel(
        NotificationChannel(CHANNEL, app.words.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW).apply {
            description = app.words.getString(R.string.downloads_channel)
        },
    )

    private fun notifyNow() {
        if (!allowed()) return
        runCatching {
            if (!channelMade) {
                makeChannel()
                channelMade = true
            }
            val open = PendingIntent.getActivity(
                app, 0,
                Intent(app, dev.thorreader.app.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_OPEN, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val running = jobs.filter { it.state == State.RUNNING }
            val waiting = jobs.count { it.state == State.QUEUED }
            val b = Notification.Builder(app, CHANNEL).setContentIntent(open).setOnlyAlertOnce(true)
            if (running.isNotEmpty() || waiting > 0) {
                finishedShown = false
                val j = running.firstOrNull()
                val title = (if (waiting > 0) ui(R.string.downloading_waiting, running.size + waiting, waiting) else ui(R.string.downloading_count, running.size)).read(app.words)
                b.setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setContentTitle(title)
                if (j != null) {
                    b.setContentText(facts(plain(j.title), statusLine(j))!!.read(app.words))
                    val f = j.fraction
                    if (f >= 0f) b.setProgress(1000, (f * 1000).toInt(), false) else b.setProgress(0, 0, true)
                }
                nm.notify(NOTIFICATION_ID, b.build())
            } else {
                val done = jobs.count { it.state == State.DONE }
                val failed = jobs.count { it.state == State.FAILED }
                if (done + failed == 0 || finishedShown) {
                    if (done + failed == 0) nm.cancel(NOTIFICATION_ID)
                    return
                }
                finishedShown = true
                b.setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true)
                    .setContentTitle(app.words.getString(R.string.downloads_finished))
                    .setContentText(facts(ui(R.string.n_in_your_library, done), failed.takeIf { it > 0 }?.let { uiCount(R.plurals.downloads_failed, it) })!!.read(app.words))
                nm.notify(NOTIFICATION_ID, b.build())
            }
        }
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4242
        private const val MAX_JOBS = 100
        const val EXTRA_OPEN = "open_downloads"

        /** "3.1 MB/s". */
        fun speed(bytes: Long): UiText = ui(R.string.per_second, fileSize(bytes))

        /** The Downloads screen's line under a title: "12.4 MB of 30.0 MB · 1.2 MB/s". Only what is known. */
        fun rowLine(j: Job): UiText = if (j.state != State.RUNNING) statusLine(j) else facts(
            when {
                j.total > 0 -> ui(if (j.estimated) R.string.size_of_about else R.string.size_of, fileSize(j.bytes), fileSize(j.total))
                j.bytes > 0 -> fileSize(j.bytes)
                else -> null
            },
            j.speed.takeIf { it > 0 }?.let(::speed),
        ) ?: ui(R.string.starting)

        /** "2 running · 3 waiting · 3.1 MB/s". */
        fun summary(running: Int, waiting: Int, speed: Long): UiText = facts(
            uiCount(R.plurals.n_running, running).takeIf { running > 0 }, waiting(waiting).takeIf { waiting > 0 }, speed(speed).takeIf { speed > 0 },
        ) ?: ui(R.string.nothing_downloading)

        /** "4 waiting". */
        fun waiting(n: Int): UiText = uiCount(R.plurals.n_waiting, n)

        /** "45% · 12.3 / 27.0 MB · 3.1 MB/s", "Waiting…", "Done · 27.0 MB"… */
        fun statusLine(j: Job): UiText = when (j.state) {
            State.QUEUED -> ui(R.string.waiting)
            State.RUNNING -> facts(
                j.fraction.takeIf { it >= 0f }?.let { percent((it * 100).toInt()) },
                if (j.total > 0) facts(fileSize(j.bytes), fileSize(j.total), between = " / ") else fileSize(j.bytes),
                j.speed.takeIf { it > 0 }?.let(::speed),
            )!!
            State.DONE -> facts(ui(R.string.download_done), fileSize(j.total.coerceAtLeast(j.bytes)))!!
            State.FAILED -> j.error?.let { ui(R.string.download_failed_why, if (j.canRetry) Catalogs.besideRetry(it) else it) } ?: ui(R.string.download_failed)
            State.CANCELLED -> ui(R.string.download_cancelled)
        }
    }
}
