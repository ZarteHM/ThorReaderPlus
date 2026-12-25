package dev.thorreader.app.ui

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.view.Display
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.MainActivity
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupCatalog
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupZip
import dev.thorreader.app.backup.HereBook
import dev.thorreader.app.backup.folderOf
import dev.thorreader.app.backup.matchBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32

// Settings → Backup: save everything but the books to a file, and put it back.

/** A restore waiting for "yes": the backup read, and how much of it is already here. */
internal class RestoreQuestion(val data: BackupData, val here: Int, val common: Int, val empty: Boolean)

/** What Settings → Backup does; it lives as long as the app, so closing Settings stops nothing. */
class BackupModel(private val app: ThorApp) {
    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)

    /** Title and line while working, else null. */
    internal var busy by mutableStateOf<Pair<String, String>?>(null)
        private set

    /** Title, line and "is it a failure" of what just happened. */
    internal var said by mutableStateOf<Triple<String, String, Boolean>?>(null)

    internal var question by mutableStateOf<RestoreQuestion?>(null)
        private set

    /** What still waits for a file, a folder or a sign-in. */
    internal var waiting by mutableStateOf<BackupData?>(null)
        private set

    /** The catalog being completed: Catalogs opens its form with it. */
    var setup by mutableStateOf<BackupCatalog?>(null)

    fun fileName(): String = "Thor Reader+ ${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.${BackupZip.EXTENSION}"

    fun refresh() {
        app.scope.launch { waiting = withContext(Dispatchers.IO) { app.backup.pending() } }
    }

    fun save(uri: Uri) {
        if (busy != null) return
        busy = "Saving the backup…" to "This takes a moment."
        said = null
        app.scope.launch {
            val result = withContext(Dispatchers.IO) { write(uri) }
            busy = null
            said = result
        }
    }

    private suspend fun write(uri: Uri): Triple<String, String, Boolean> {
        val temp = File(app.cacheDir, "backup.tmp")
        // Still there at the next start: the app stopped while writing.
        prefs.edit().putBoolean("writing", true).commit()
        return try {
            val (data, images) = app.backup.collect()
            temp.outputStream().use { BackupZip.write(it, data, images) }
            val out = app.contentResolver.openOutputStream(uri, "wt") ?: error("no stream")
            out.use { o -> temp.inputStream().use { it.copyTo(o) } }
            // Read back: "saved" is only said of a file that is really there.
            check(checksum(app.contentResolver.openInputStream(uri) ?: error("no stream")) == checksum(temp.inputStream())) {
                "the copy differs"
            }
            val name = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: fileName()
            prefs.edit().putLong("saved_at", data.madeAt).putInt("saved_books", data.books.size).putString("saved_name", name)
                .remove("restored_made_at").remove("restore_failed").commit()
            val mb = (temp.length() + (1L shl 20) - 1) shr 20
            Triple("Backup saved", "${books(data.books.size)}, $mb MB. Keep a copy away from this console.", false)
        } catch (e: Exception) {
            Log.w(TAG, "Backup not saved", e)
            runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
            val detail = if (full(e)) "Not enough free space. Free some, or choose another place."
            else "The file couldn't be written. Try another place."
            Triple("Backup not saved", detail, true)
        } finally {
            temp.delete()
            prefs.edit().remove("writing").commit()
        }
    }

    private fun checksum(input: java.io.InputStream): Pair<Long, Long> = input.use {
        val crc = CRC32()
        var size = 0L
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            crc.update(buffer, 0, n)
            size += n
        }
        size to crc.value
    }

    private fun full(e: Throwable): Boolean = generateSequence(e) { it.cause }
        .any { it is ErrnoException && it.errno == OsConstants.ENOSPC || it.message?.contains("ENOSPC") == true }

    fun read(uri: Uri) {
        if (busy != null) return
        busy = "Reading the backup…" to "Nothing has changed yet."
        said = null
        app.scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { stage(uri) } }
            busy = null
            result.onSuccess { question = it }.onFailure { e ->
                Log.w(TAG, "Backup not read", e)
                val why = (e as? BackupZip.Refused)?.why
                val detail = when {
                    full(e) -> "Not enough free space. Nothing here has changed."
                    why == BackupZip.Refusal.NOT_A_BACKUP -> "This file isn't a Thor Reader+ backup."
                    why == BackupZip.Refusal.DAMAGED -> "This backup is damaged. Nothing here has changed."
                    why == BackupZip.Refusal.NEWER -> "This backup needs a newer Thor Reader+. Update the app first."
                    else -> "The file couldn't be read. Try again."
                }
                said = Triple("Nothing was restored", detail, true)
            }
        }
    }

    private suspend fun stage(uri: Uri): RestoreQuestion {
        val temp = File(app.cacheDir, "restore.tmp")
        try {
            (app.contentResolver.openInputStream(uri) ?: error("no stream")).use { input ->
                temp.outputStream().use { input.copyTo(it) }
            }
            val data = app.backup.stage(temp)
            val here = app.db.books().all().map { HereBook(it, folderOf(it.uri)) }
            return RestoreQuestion(data, here.size, matchBackup(data.books, here).size, app.backup.isEmptyHere())
        } finally {
            temp.delete()
        }
    }

    fun cancel() {
        question = null
        app.scope.launch(Dispatchers.IO) { app.backup.discard() }
    }

    /** Apply the backup: the app closes and opens again, on this tab. */
    fun confirm(useBackup: Boolean) {
        if (question == null) return
        question = null
        busy = "Restoring…" to "The app closes and opens again."
        app.scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    app.backup.decide(useBackup)
                    prefs.edit().putBoolean("reopen", true).commit()
                }.isSuccess
            }
            if (!ok) {
                busy = null
                said = Triple("Nothing was restored", "Not enough free space. Nothing here has changed.", true)
                return@launch
            }
            val intent = Intent.makeRestartActivityTask(ComponentName(app, MainActivity::class.java))
            app.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
            Process.killProcess(Process.myPid())
        }
    }

    /** At start: open Settings → Backup after a restore. */
    fun reopenAfterRestore() {
        if (!prefs.getBoolean("reopen", false)) return
        prefs.edit().remove("reopen").apply()
        app.settingsTab = SettingsTab.BACKUP
        app.settingsOpen = true
    }

    // ---- what the status block says --------------------------------------------------------------

    internal fun status(): Triple<String, String, Boolean> {
        busy?.let { return Triple(it.first, it.second, false) }
        said?.let { return it }
        if (prefs.getBoolean("restore_failed", false)) {
            return Triple("The restore didn't finish", "Some things may be missing. Restore the backup again.", true)
        }
        if (prefs.getBoolean("writing", false)) return Triple("The last backup didn't finish", "Don't keep that file. Save a new one.", true)
        val restored = prefs.getLong("restored_made_at", 0)
        if (restored > 0) {
            val total = prefs.getInt("restored_total", 0)
            val left = waiting?.books?.size ?: 0
            val back = (total - left).coerceAtLeast(0)
            val line = if (left == 0) "All ${books(total)} are back." else
                "${books(back)} ${if (back == 1) "is" else "are"} back, $left ${if (left == 1) "waits for its file" else "wait for their file"}."
            return Triple("Restored the backup of ${date(restored)}", "$line Passwords are not in a backup: sign in again where you need it.", false)
        }
        val saved = prefs.getLong("saved_at", 0)
        if (saved > 0) {
            return Triple(
                "Last backup: ${date(saved)}",
                "${books(prefs.getInt("saved_books", 0))}. Saved as \"${prefs.getString("saved_name", "")}\".",
                false,
            )
        }
        return Triple("No backup yet", "Save one before you remove the app or change console.", false)
    }

    // ---- finishing a restore ---------------------------------------------------------------------

    private fun change(edit: (BackupData) -> BackupData) {
        app.scope.launch {
            waiting = withContext(Dispatchers.IO) { app.backup.changePending(edit) }
        }
    }

    /** Not this folder: its books join the others that wait. */
    fun skipFolder(source: String) = change { p ->
        p.copy(
            watchedFolders = p.watchedFolders - source,
            books = p.books.map { if (it.source == source) it.copy(source = null) else it },
        )
    }

    fun skipCatalog(id: String) = change { p -> p.copy(catalogs = p.catalogs.filterNot { it.id == id }) }

    fun forget() = change { p -> p.copy(books = p.books.filter { it.source != null && (it.source == BackupBook.DOWNLOADS || it.source in p.watchedFolders) }) }

    /** The catalog [id] was added again. */
    fun catalogDone(id: String) {
        setup = null
        skipCatalog(id)
    }

    /** Access given to [picked] for the row [source] (a watched folder, or the downloads). */
    fun folderGiven(source: String, picked: Uri) {
        app.scope.launch {
            val watched = source != BackupBook.DOWNLOADS
            when {
                !watched -> app.importer.importFolder(picked)
                picked.toString() == source -> {
                    app.settings.addWatchedFolder(source)
                    // Books removed by hand stay removed.
                    app.importer.refreshWatched("restore", manual = true)
                }
                else -> {
                    app.settings.addWatchedFolder(picked.toString())
                    app.importer.importFolder(picked)
                }
            }
            skipFolder(source)
        }
    }

    private fun date(ms: Long) = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(ms))
}

private fun books(n: Int) = if (n == 1) "1 book" else "$n books"

/** Where the system's folder picker should open for [source]. */
private fun startAt(source: String): Uri? = runCatching {
    if (source == BackupBook.DOWNLOADS) {
        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/Thor Reader")
    } else {
        val tree = Uri.parse(source)
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    }
}.getOrNull()

// ---- the tab -------------------------------------------------------------------------------------

@Composable
internal fun BackupTab() {
    val app = ThorApp.instance
    val model = app.backupModel
    val host = LocalHost.current
    val importing = app.importer.status
    LaunchedEffect(importing) { model.refresh() }
    // Another tab or Settings closed with the question open: that is a "Cancel".
    DisposableEffect(Unit) { onDispose { if (model.question != null) model.cancel() } }

    SectionLabel("Backup", first = true)
    val q = model.question
    val step = rememberStep(q != null)
    StepColumn(step) {
        if (q != null) RestoreAsk(q, step, model) else {
            val (title, detail, warning) = model.status()
            Box(Modifier.fillMaxWidth().height(84.dp).background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp)) {
                Column {
                    Text(title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(detail, color = if (warning) Ink.WarningOnRow else Ink.Secondary, style = HelpStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            // Books still arriving: a restart now would cut them short.
            val arriving = importing?.endsWith("…") == true || app.downloads.active.isNotEmpty()
            if (arriving) HelpText("Books are still being added. Restore when they are done.")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassButton("Restore", step.start, enabled = model.busy == null && !arriving) {
                    if (model.busy == null && !arriving) host?.pickBackupToRead()
                }
                PrimaryButton("Save a backup", enabled = model.busy == null) {
                    if (model.busy == null) host?.pickBackupToWrite(model.fileName())
                }
            }
        }
    }

    ToFinish(model)

    HelpText(
        "In the file: your place in each book, bookmarks, shelves, series, book info, your own covers and settings. " +
            "Not in it: your book files, passwords and sign-ins. The app doesn't send it anywhere.",
    )
}

@Composable
private fun RestoreAsk(q: RestoreQuestion, step: StepFocus, model: BackupModel) {
    BackLevel(model::cancel)
    val date = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(q.data.madeAt))
    val count = books(q.data.books.size)
    val title = "Restore the backup of $date?"
    if (q.empty) {
        Question(title, "$count. The settings here are replaced. The app closes and opens again.", "Restore", step.start, warning = false, onCancel = model::cancel) {
            model.confirm(true)
        }
        return
    }
    val detail = if (q.common == 0) {
        "$count. You have ${books(q.here)} here, and none is in both. Nothing leaves your library. " +
            "For the settings, which should win? The app closes and opens again."
    } else {
        "$count. You have ${books(q.here)} here, and ${q.common} are in both. Nothing leaves your library. " +
            "For those ${q.common} and for the settings, which should win? The app closes and opens again."
    }
    Column(
        Modifier.fillMaxWidth().background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, color = Ink.Primary, style = TypeScale.Body)
        Text(detail, color = Ink.Secondary, style = HelpStyle)
        GlassButton("Cancel", step.start.fillMaxWidth(), onClick = model::cancel)
        GlassButton("Keep what's here, add the rest", Modifier.fillMaxWidth()) { model.confirm(false) }
        GlassButton("Use the backup", Modifier.fillMaxWidth()) { model.confirm(true) }
    }
}

/** "To finish the restore": folders to give access to, books without a file, catalogs to sign in to. */
@Composable
private fun ToFinish(model: BackupModel) {
    val app = ThorApp.instance
    val host = LocalHost.current
    val p = model.waiting ?: return
    var show by remember { mutableStateOf(false) }
    val downloads = p.books.count { it.source == BackupBook.DOWNLOADS }
    val folders = p.watchedFolders.toList() + if (downloads > 0) listOf(BackupBook.DOWNLOADS) else emptyList()
    val others = p.books.filterNot { it.source != null && it.source in folders }

    // (Books alone: maybe their files left a watched folder, without any restore.)
    SectionLabel(if (folders.isEmpty() && p.catalogs.isEmpty()) "Books without their file" else "To finish the restore")
    val step = rememberStep(folders.size + p.catalogs.size + if (others.isEmpty()) 0 else 1)
    StepColumn(step) {
        folders.forEachIndexed { i, source ->
            val n = p.books.count { it.source == source }
            val path = if (source == BackupBook.DOWNLOADS) "Download/Thor Reader"
            else Uri.decode(source.substringAfterLast('/')).substringAfter(':')
            EntryRow(path.substringAfterLast('/').ifEmpty { "Folder" }, "${books(n)} · $path") {
                GlassButton("Skip") { model.skipFolder(source) }
                GlassButton("Give access", if (i == 0) step.start else Modifier) { host?.pickRestoreFolder(source, startAt(source)) }
            }
        }
        if (others.isNotEmpty()) {
            EntryRow("${others.size} ${if (others.size == 1) "book waits for its file" else "books wait for their file"}", "Add their folder, or the files.") {
                GlassButton(if (show) "Hide" else "Show", if (folders.isEmpty()) step.start else Modifier) { show = !show }
            }
            if (show) {
                others.take(50).forEach { WaitingBook(it) }
                if (others.size > 50) HelpText("and ${others.size - 50} more")
            }
            AskFirst(
                "Forget these ${books(others.size)}?", "Their saved places and info are removed from the app. The backup file is not touched.",
                "Forget", onYes = model::forget,
            ) { button, ask ->
                ButtonRow {
                    GlassButton("Add folder") { host?.pickFolder() }
                    GlassButton("Add files") { host?.pickFiles() }
                    GlassButton("Forget them", button, onClick = ask)
                }
            }
        }
        p.catalogs.forEach { c ->
            EntryRow(c.name, c.url) {
                GlassButton("Skip") { model.skipCatalog(c.id) }
                GlassButton("Set up", if (folders.isEmpty() && others.isEmpty() && c == p.catalogs.first()) step.start else Modifier) {
                    model.setup = c
                    app.settingsTab = SettingsTab.CATALOGS
                }
            }
        }
    }
}

@Composable
private fun WaitingBook(b: BackupBook) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.auroraFocus(focused, SettingShape).focusable()) {
        EntryRow(b.book.title, b.book.fileName)
    }
}
