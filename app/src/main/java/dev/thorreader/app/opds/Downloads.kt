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
import dev.thorreader.app.ThorApp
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

    class Job(val key: String, val title: String, val source: String) {
        var state by mutableStateOf(State.QUEUED)
        var bytes by mutableLongStateOf(0L)
        /** Total size in bytes; -1 unknown. Page by page it is an estimate from the pages so far. */
        var total by mutableLongStateOf(-1L)
        /** Bytes per second, over the last second or so. */
        var speed by mutableLongStateOf(0L)
        var error by mutableStateOf<String?>(null)
        var endedAt = 0L

        @Volatile var cancelled = false
        internal var retry: (() -> Unit)? = null
        internal var lastAt = 0L
        internal var lastBytes = 0L

        val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else -1f
        val active: Boolean get() = state == State.QUEUED || state == State.RUNNING
        val canRetry: Boolean get() = (state == State.FAILED || state == State.CANCELLED) && retry != null
    }

    /** Newest first. */
    val jobs = mutableStateListOf<Job>()

    var screenOpen by mutableStateOf(false)

    val active: List<Job> get() = jobs.filter { it.active }

    private fun find(key: String) = jobs.firstOrNull { it.key == key }

    /** Waiting for its turn ("Download all", automatic downloads). */
    suspend fun queue(key: String, title: String, source: String): Job = withContext(Dispatchers.Main) {
        find(key)?.takeIf { it.active } ?: Job(key, title, source).also { add(it) }
    }

    /** Starting now (reuses its waiting entry). */
    suspend fun start(key: String, title: String, source: String, retry: () -> Unit): Job = withContext(Dispatchers.Main) {
        val j = find(key)?.takeIf { it.active } ?: Job(key, title, source).also { add(it) }
        j.state = State.RUNNING
        j.cancelled = false
        j.error = null
        j.bytes = 0
        j.total = -1
        j.speed = 0
        j.lastAt = System.currentTimeMillis()
        j.lastBytes = 0
        j.retry = retry
        askForNotifications()
        notifyNow()
        j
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

    suspend fun finish(j: Job, error: String?) = withContext(Dispatchers.Main) {
        j.state = when {
            j.cancelled -> State.CANCELLED
            error == null -> State.DONE
            else -> State.FAILED
        }
        if (j.state == State.DONE && j.total <= 0) j.total = j.bytes
        j.error = error.takeIf { j.state == State.FAILED }
        j.speed = 0
        j.endedAt = System.currentTimeMillis()
        // A retry from this screen goes straight to Catalogs: the Online rows learn it worked here.
        if (j.state == State.DONE) app.online.downloadDone(j.key)
        notifyNow()
    }

    fun cancel(j: Job) {
        j.cancelled = true
        if (j.state == State.QUEUED) {
            j.state = State.CANCELLED
            j.endedAt = System.currentTimeMillis()
            notifyNow()
        }
    }

    fun retry(j: Job) {
        val r = j.retry ?: return
        jobs.remove(j)
        r()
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

    private fun notifyNow() {
        if (!allowed()) return
        runCatching {
            if (!channelMade) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Books and chapters downloading from your catalogs"
                })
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
                val title = "Downloading ${running.size + waiting}" + if (waiting > 0) " ($waiting waiting)" else ""
                b.setSmallIcon(android.R.drawable.stat_sys_download).setOngoing(true).setContentTitle(title)
                if (j != null) {
                    b.setContentText(j.title + " · " + statusLine(j))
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
                    .setContentTitle("Downloads finished")
                    .setContentText("$done in your library" + if (failed > 0) " · $failed failed" else "")
                nm.notify(NOTIFICATION_ID, b.build())
            }
        }
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4242
        private const val MAX_JOBS = 100
        const val EXTRA_OPEN = "open_downloads"

        /** "1.2 MB", "340 KB". */
        fun size(b: Long): String = when {
            b >= 1L shl 30 -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
            b >= 1L shl 20 -> "%.1f MB".format(b / (1024.0 * 1024))
            b >= 1L shl 10 -> "${b shr 10} KB"
            else -> "$b B"
        }

        /** "45 % · 12.3 / 27.0 MB · 3.1 MB/s", "Waiting…", "Done · 27.0 MB"… */
        fun statusLine(j: Job): String = when (j.state) {
            State.QUEUED -> "Waiting…"
            State.RUNNING -> listOfNotNull(
                j.fraction.takeIf { it >= 0f }?.let { "${(it * 100).toInt()} %" },
                if (j.total > 0) "${size(j.bytes)} / ${size(j.total)}" else size(j.bytes),
                j.speed.takeIf { it > 0 }?.let { "${size(it)}/s" },
            ).joinToString(" · ")
            State.DONE -> "Done · ${size(j.total.coerceAtLeast(j.bytes))}"
            State.FAILED -> "Failed: ${j.error ?: "unknown error"}"
            State.CANCELLED -> "Cancelled"
        }
    }
}
