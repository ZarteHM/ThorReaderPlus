package dev.thorreader.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.BuildConfig
import dev.thorreader.app.HostActivity
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File

/**
 * Updates of the app itself, from its releases on GitHub. Checked when the app comes to the front,
 * never by a timer or in the background; downloading and installing are two separate things the
 * user asks for. The last answer, "Later" and the downloaded file are kept: Android may end the app
 * when it is allowed to install. Main thread only.
 */
class Updates(private val app: ThorApp) {
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val installer = ApkInstaller(app)
    private val installed = AppVersion.parse(BuildConfig.VERSION_NAME)

    /** The version running now. */
    val installedName: String get() = BuildConfig.VERSION_NAME

    /** When GitHub last answered (0: never). */
    var answeredAt by mutableLongStateOf(prefs.getLong("answered_at", 0L))
        private set

    var state by mutableStateOf<UpdateState>(
        UpdateLogic.restored(installed, Release.fromJson(prefs.getString("release", null)), prefs.getBoolean("ready", false), answeredAt),
    )
        private set

    private var hidden by mutableStateOf(prefs.getString("later", null))
    private var hiddenAt by mutableLongStateOf(prefs.getLong("later_at", 0L))

    /**
     * The version to announce in the library now, or null: the setting is off, "Later" was chosen,
     * or something is under way. [state] says whether it is already downloaded.
     */
    val offer: Release? get() = UpdateLogic.offer(state, app.settings.updateCheck, hidden, hiddenAt, System.currentTimeMillis())

    /** The version the pop-up was last about, or that Settings showed: once per start of the app is enough. */
    private var told by mutableStateOf<String?>(null)

    /** [offer], if the pop-up hasn't been about it yet. */
    val news: Release? get() = offer?.takeIf { it.name != told }

    /** What there is to announce is on screen. */
    fun told() { state.release?.let { told = it.name } }

    /** Books are being added: [install] waits, or it would cut them off. */
    val installBlocked: Boolean get() = app.importer.importing || app.downloads.active.isNotEmpty()

    // ---- check ----------------------------------------------------------------------------------

    private var checkJob: Job? = null

    private var triedAt = 0L

    /** GitHub asked to wait until then, on the clock that is never set back (elapsedRealtime). */
    private var limitedUntil = 0L
    private val limited: Boolean get() = SystemClock.elapsedRealtime() < limitedUntil

    /** "Check now": always asks, whatever the setting. */
    fun check() {
        if (UpdateLogic.busy(state)) return
        state = UpdateState.Checking(state.base)
        if (checkJob?.isActive != true) startCheck()
    }

    /** The app came to the front, or a book was closed. */
    fun checkIfDue() {
        if (!app.settings.updateCheck || app.session != null || UpdateLogic.busy(state) || checkJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!UpdateLogic.due(now, answeredAt, triedAt) || limited || offline()) return
        startCheck()
    }

    private fun offline() = app.getSystemService(ConnectivityManager::class.java).activeNetwork == null

    private fun startCheck() {
        checkJob = app.scope.launch {
            try {
                if (offline()) throw UpdateException(UpdateFail.OFFLINE, "no network")
                if (limited) throw UpdateException(UpdateFail.LIMIT, "still waiting")
                triedAt = System.currentTimeMillis()
                val found = withContext(Dispatchers.IO) {
                    val text = UpdateHttp(UpdateEndpoint.server(app)).releases()
                    try {
                        installed?.let { UpdateLogic.newest(text, it) }
                    } catch (e: JSONException) {
                        throw UpdateException(UpdateFail.SERVER, "unreadable answer")
                    }
                }
                answered(found)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Whatever it is: an update never takes the app down.
                val reason = (e as? UpdateException)?.reason ?: UpdateFail.SERVER
                Log.w(TAG, "Update check: $reason ($e)")
                if (e is UpdateException && e.waitMs > 0) limitedUntil = SystemClock.elapsedRealtime() + e.waitMs
                (state as? UpdateState.Checking)?.let { state = UpdateState.Failed(it.base, reason) }
            }
        }
    }

    private fun answered(found: Release?) {
        // A download started during a silent check goes on with the version it knows.
        if (state !is UpdateState.Checking && UpdateLogic.busy(state)) return
        answeredAt = System.currentTimeMillis()
        val before = state.base
        val next = UpdateLogic.answered(before, found)
        Log.i(TAG, "Update check: ${found?.name ?: "up to date"}")
        // A silent answer that changes nothing leaves a download's message or a question where it is.
        if (state is UpdateState.Checking || next != before || (state as? UpdateState.Failed)?.reason?.ofCheck == true) state = next
        keep(next)
        if (next !is UpdateState.Ready) inTurn { withContext(Dispatchers.IO) { clean(null) } }
    }

    private fun keep(s: UpdateState.Settled) {
        prefs.edit().putLong("answered_at", answeredAt).putString("release", s.release?.toJson()).putBoolean("ready", s is UpdateState.Ready).apply()
    }

    /** Not announced again for 7 days (a newer one is). It stays in [state]. */
    fun later() {
        val r = state.release ?: return
        hidden = r.name
        hiddenAt = System.currentTimeMillis()
        prefs.edit().putString("later", hidden).putLong("later_at", hiddenAt).apply()
    }

    private fun forgetLater() {
        if (hidden == null) return
        hidden = null
        prefs.edit().remove("later").remove("later_at").apply()
    }

    // ---- download -------------------------------------------------------------------------------

    /** What touches the file, one after the other: a cancelled download lets go of it first. */
    private var work: Job? = null

    private fun inTurn(block: suspend CoroutineScope.() -> Unit) {
        val before = work
        work = app.scope.launch {
            before?.join()
            block()
        }
    }

    private var http: UpdateHttp? = null

    private val dir get() = File(app.cacheDir, "updates")

    /** Named by its checksum: never the file of another version. */
    private fun file(r: Release) = File(dir, "${r.sha256}.apk")

    /** Deletes everything downloaded but [keep]. */
    private fun clean(keep: File?) {
        dir.listFiles()?.forEach { if (it != keep) it.delete() }
    }

    fun download() {
        if (UpdateLogic.busy(state)) return
        val base = state.base as? UpdateState.Available ?: return
        val r = base.release
        forgetLater()
        state = UpdateState.Downloading(base, if (r.size > 0) 0 else -1)
        val net = UpdateHttp(UpdateEndpoint.server(app)).also { http = it }
        inTurn {
            val ui = this
            attempt(base) {
                withContext(Dispatchers.IO) { fetch(net, r, ui) }
                state = UpdateState.Verifying(base)
                verify(r)
                val ready = UpdateState.Ready(r)
                keep(ready)
                state = ready
                Log.i(TAG, "Update ${r.name} downloaded and checked")
            }
        }
    }

    private fun fetch(net: UpdateHttp, r: Release, ui: CoroutineScope) {
        clean(null)
        dir.mkdirs()
        val free = dir.usableSpace
        if (free < UpdateLogic.spaceNeeded(r.size)) throw UpdateException(UpdateFail.SPACE, "$free bytes free")
        val part = File(dir, "${System.nanoTime()}.part") // its own: a cancelled download may still hold the last one
        try {
            var shownAt = SystemClock.uptimeMillis()
            net.download(r, part) { bytes ->
                val now = SystemClock.uptimeMillis()
                if (r.size > 0 && now - shownAt >= PROGRESS_MS) {
                    shownAt = now
                    // In the job's own scope: a cancelled download shows nothing more.
                    ui.launch { (state as? UpdateState.Downloading)?.let { state = it.copy(percent = (bytes * 100 / r.size).toInt()) } }
                }
            }
            if (!part.renameTo(file(r))) throw UpdateException(UpdateFail.SPACE, "cannot rename the file")
        } finally {
            part.delete()
        }
    }

    /** Stops the download. */
    fun cancel() {
        val s = state as? UpdateState.Downloading ?: return
        work?.cancel()
        http?.let { app.scope.launch(Dispatchers.IO) { runCatching { it.abort() } } } // closing a connection is network work
        state = s.base
    }

    /** Size, checksum, app, version and signature; a file that fails is deleted. */
    private suspend fun verify(r: Release) = withContext(Dispatchers.IO) {
        if (!file(r).isFile) throw UpdateException(UpdateFail.MISSING, "no file")
        val why = try {
            installer.problem(file(r), r)
        } catch (e: Exception) {
            e.toString() // what can't be checked is refused
        } ?: return@withContext
        clean(null)
        throw UpdateException(UpdateFail.BAD_FILE, why)
    }

    /** Runs a step from [base]; what goes wrong ends in [UpdateState.Failed]. */
    private suspend fun attempt(base: UpdateState.Settled, step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // cancelled: the closed connection's error isn't a failure
            // Whatever it is: an update never takes the app down.
            val reason = (e as? UpdateException)?.reason ?: if (base is UpdateState.Ready) UpdateFail.INSTALL else UpdateFail.DOWNLOAD
            Log.w(TAG, "Update: $reason ($e)")
            val now = UpdateLogic.afterFailure(base, reason)
            keep(now)
            state = UpdateState.Failed(now, reason)
        }
    }

    // ---- install --------------------------------------------------------------------------------

    /** The session Android is dealing with, or -1. */
    private var session = -1

    /**
     * Checks the file again, saves the reading place, then has Android ask its question. On a yes,
     * Android ends the app to replace it; the user opens it again.
     */
    fun install() {
        if (UpdateLogic.busy(state) || installBlocked) return
        val ready = (state.base as? UpdateState.Ready)?.copy(note = ReadyNote.NONE) ?: return
        forgetLater()
        if (!installer.allowed) {
            state = UpdateState.NeedsPermission(ready)
            return
        }
        state = UpdateState.Verifying(ready)
        session = -1 // a session left without an answer ends now: that isn't a "no" to this one
        inTurn {
            attempt(ready) {
                verify(ready.release)
                val free = withContext(Dispatchers.IO) { dir.usableSpace }
                if (free < UpdateLogic.spaceToInstall(file(ready.release).length())) throw UpdateException(UpdateFail.SPACE, "$free bytes free")
                app.session?.saveNow()
                val id = onInstaller { installer.prepare(file(ready.release)) }
                session = id
                onInstaller { installer.commit(id) } // the answer: onInstallStatus
            }
        }
    }

    private suspend fun <T> onInstaller(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: Exception) {
            // IOException, SecurityException, IllegalStateException: it varies with the Android version.
            throw UpdateException(UpdateFail.INSTALL, e.toString())
        }
    }

    internal fun onInstallStatus(id: Int, status: Int, detail: String?, question: Intent?) {
        Log.i(TAG, "Update: install session $id, status $status ${detail.orEmpty()}")
        // An older session, or this process is new (updated, or ended meanwhile): the state is right already.
        if (id < 0 || id != session) return
        val ready = state.base as? UpdateState.Ready ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val host = HostActivity.front()
                if (host == null || question == null || app.session != null || app.bookAnim != null) {
                    // Hidden, or a book opened meanwhile: no window over a page, or out of nowhere later.
                    // "Install" is still there.
                    abandon(id)
                    state = ready
                    return
                }
                state = UpdateState.Confirming(ready)
                // From the activity, without a new task: it opens on the screen the app is on.
                runCatching { host.startActivity(question) }.onFailure {
                    Log.w(TAG, "Android's install window didn't open", it)
                    abandon(id)
                    state = UpdateState.Failed(ready, UpdateFail.INSTALL)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> session = -1 // Android ends the app now
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                session = -1
                state = ready.copy(note = ReadyNote.DECLINED)
            }
            else -> {
                session = -1
                state = UpdateState.Failed(ready, if (status == PackageInstaller.STATUS_FAILURE_STORAGE) UpdateFail.SPACE else UpdateFail.INSTALL)
            }
        }
    }

    /** Ends a session that got no answer, with its copy of the file. */
    private fun abandon(id: Int) {
        session = -1
        app.scope.launch(Dispatchers.IO) { installer.abandon(id) }
    }

    /** Android's page to allow installs, on the screen the app is on. */
    fun openPermission() {
        val asking = state as? UpdateState.NeedsPermission ?: return
        val host = HostActivity.front() ?: return
        runCatching { host.startActivity(installer.permissionPage()) }.onFailure {
            Log.w(TAG, "No page to allow installs", it)
            state = UpdateState.Failed(asking.base, UpdateFail.INSTALL)
        }
    }

    /** "Cancel" in the question about that permission. */
    fun dismissPermission() {
        (state as? UpdateState.NeedsPermission)?.let { state = it.base }
    }

    /** "Try again": the step that failed. */
    fun retry() {
        val f = state as? UpdateState.Failed ?: return
        when (UpdateLogic.retry(f)) {
            UpdateLogic.Step.CHECK -> check()
            UpdateLogic.Step.DOWNLOAD -> download()
            UpdateLogic.Step.INSTALL -> install()
        }
    }

    // ---- the app's life ---------------------------------------------------------------------------

    private var tidied = false

    /** The app came to the front. */
    fun shown() {
        if (!tidied) {
            tidied = true
            tidy()
        }
        checkIfDue()
    }

    /** Once per start: what an ended download or an installed version left behind. */
    private fun tidy() {
        if (UpdateLogic.busy(state)) return
        val base = state.base
        if (base.release == null && prefs.contains("release")) keep(base)
        inTurn {
            val missing = withContext(Dispatchers.IO) {
                installer.abandonAll()
                val f = (base as? UpdateState.Ready)?.let { file(it.release) }
                clean(f)
                f != null && !f.isFile // Android empties caches when space is short
            }
            if (missing && state == base) {
                state = UpdateState.Available(base.release!!).also(::keep)
            }
        }
    }

    /** One of the app's windows is in front again: back from Android's page or window. */
    fun resumed() {
        val s = state
        if (s is UpdateState.NeedsPermission) state = if (installer.allowed) s.base.copy(note = ReadyNote.ALLOWED) else s.base
        if (s !is UpdateState.Confirming || s.installing) return
        // Its window is closed. After a yes Android is at work: wait for its answer, however long. Closed
        // without an answer: don't stay stuck on "answer it".
        val id = session
        app.scope.launch {
            repeat(NO_ANSWER_TRIES) {
                delay(NO_ANSWER_MS)
                val atWork = withContext(Dispatchers.IO) { installer.installing(id) }
                if (session != id || state !== s) return@launch
                if (atWork) {
                    state = s.copy(installing = true)
                    return@launch
                }
            }
            if (HostActivity.front()?.inFront != true) return@launch
            abandon(id)
            state = s.base
        }
    }

    private companion object {
        const val PROGRESS_MS = 500L

        /** 5 seconds in all, then there was no answer. */
        const val NO_ANSWER_MS = 500L
        const val NO_ANSWER_TRIES = 10
    }
}
