package dev.thorreader.app.ui

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.MainActivity
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.backup.AutomaticBackup.Failure
import dev.thorreader.app.backup.BackupBook
import dev.thorreader.app.backup.BackupCatalog
import dev.thorreader.app.backup.BackupData
import dev.thorreader.app.backup.BackupWriter
import dev.thorreader.app.backup.BackupZip
import dev.thorreader.app.backup.HereBook
import dev.thorreader.app.backup.folderOf
import dev.thorreader.app.backup.matchBackup
import dev.thorreader.app.facts
import dev.thorreader.app.megabytes
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Settings → Backup: save everything but the books to a file, and put it back.

/** A restore waiting for "yes": the backup read, and how much of it is already here. */
internal class RestoreQuestion(val data: BackupData, val here: Int, val common: Int, val empty: Boolean)

/** What Settings → Backup does; it lives as long as the app, so closing Settings stops nothing. */
class BackupModel(private val app: ThorApp) {
    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)

    /** Title and line while working, else null. */
    internal var busy by mutableStateOf<Pair<UiText, UiText>?>(null)
        private set

    /** Title, line and "is it a failure" of what just happened. */
    internal var said by mutableStateOf<Triple<UiText, UiText, Boolean>?>(null)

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

    internal val arriving get() = app.importer.status != null && !app.importer.statusFinal || app.downloads.active.isNotEmpty()

    fun save(uri: Uri) {
        if (busy != null) return
        busy = ui(R.string.backup_saving) to ui(R.string.backup_moment)
        said = null
        app.scope.launch {
            val result = withContext(Dispatchers.IO) {
                // Still there at the next start: the app stopped while writing (or waiting to).
                prefs.edit().putBoolean("writing", true).commit()
                BackupWriter.exclusive { write(uri) }
            }
            busy = null
            said = result
        }
    }

    private suspend fun write(uri: Uri): Triple<UiText, UiText, Boolean> {
        return try {
            val (data, length) = BackupWriter.write(app) { uri }!!
            val name = app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: fileName()
            prefs.edit().putLong("saved_at", data.madeAt).putInt("saved_books", data.books.size).putString("saved_name", name)
                .remove("restored_made_at").remove("restore_failed").commit()
            // (Rounded up.)
            val size = megabytes((length + (1L shl 20) - 1) shr 20 shl 20)
            Triple(ui(R.string.backup_saved), ui(R.string.backup_saved_detail, books(data.books.size), size), false)
        } catch (e: Exception) {
            Log.w(TAG, "Backup not saved", e)
            runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
            val detail = if (BackupWriter.full(e)) R.string.backup_no_space
            else R.string.backup_not_written
            Triple(ui(R.string.backup_not_saved), ui(detail), true)
        } finally {
            prefs.edit().remove("writing").commit()
        }
    }

    fun read(uri: Uri) {
        if (busy != null) return
        busy = ui(R.string.backup_reading) to ui(R.string.backup_unchanged_yet)
        said = null
        app.scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { BackupWriter.exclusive { stage(uri) } } }
            busy = null
            result.onSuccess { question = it }.onFailure { e ->
                Log.w(TAG, "Backup not read", e)
                val why = (e as? BackupZip.Refused)?.why
                val detail = when {
                    BackupWriter.full(e) -> R.string.restore_no_space
                    why == BackupZip.Refusal.NOT_A_BACKUP -> R.string.restore_not_a_backup
                    why == BackupZip.Refusal.DAMAGED -> R.string.restore_damaged
                    why == BackupZip.Refusal.NEWER -> R.string.restore_newer
                    else -> R.string.restore_not_read
                }
                said = Triple(ui(R.string.restore_nothing), ui(detail), true)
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
        busy = ui(R.string.restoring) to ui(R.string.restore_reopens)
        app.scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    app.backup.decide(useBackup)
                    prefs.edit().putBoolean("reopen", true).commit()
                }.isSuccess
            }
            if (!ok) {
                busy = null
                said = Triple(ui(R.string.restore_nothing), ui(R.string.restore_no_space), true)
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

    internal fun status(): Triple<UiText, UiText, Boolean> {
        busy?.let { return Triple(it.first, it.second, false) }
        said?.let { return it }
        if (prefs.getBoolean("restore_failed", false)) {
            return Triple(ui(R.string.restore_unfinished), ui(R.string.restore_unfinished_help), true)
        }
        if (prefs.getBoolean("writing", false)) return Triple(ui(R.string.backup_unfinished), ui(R.string.backup_unfinished_help), true)
        val restored = prefs.getLong("restored_made_at", 0)
        if (restored > 0) {
            val total = prefs.getInt("restored_total", 0)
            val left = waiting?.books?.size ?: 0
            val back = (total - left).coerceAtLeast(0)
            val line = if (left == 0) uiCount(R.plurals.restored_all, total) else ui(
                R.string.restored_some,
                uiCount(R.plurals.restored_back, back), uiCount(R.plurals.restored_waiting, left),
            )
            return Triple(
                ui(R.string.restored, date(restored)),
                facts(line, ui(R.string.restored_help), between = " ")!!, false,
            )
        }
        val saved = prefs.getLong("saved_at", 0)
        if (saved > 0) {
            return Triple(
                ui(R.string.backup_last, date(saved)),
                ui(R.string.backup_last_detail, books(prefs.getInt("saved_books", 0)), prefs.getString("saved_name", "").orEmpty()),
                false,
            )
        }
        return Triple(ui(R.string.backup_none), ui(R.string.backup_none_help), false)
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

}

private fun date(ms: Long): UiText = UiText.Moment(ms, "yMMMd", time = true)

private fun books(n: Int): UiText = uiCount(R.plurals.books, n)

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

    SectionLabel(stringResource(R.string.settings_backup), first = true)
    val q = model.question
    val step = rememberStep(q != null)
    StepColumn(step) {
        if (q != null) RestoreAsk(q, step, model) else {
            val (title, detail, warning) = model.status()
            Box(Modifier.fillMaxWidth().heightIn(min = 84.dp).background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp)) {
                Column {
                    Text(title.read(), color = Ink.Primary, style = TypeScale.Body)
                    Text(detail.read(), color = if (warning) Ink.WarningOnRow else Ink.Secondary, style = HelpStyle)
                }
            }
            // Books still arriving: a restart now would cut them short.
            val arriving = model.arriving
            if (arriving) HelpText(stringResource(R.string.backup_arriving))
            ButtonRow {
                GlassButton(stringResource(R.string.restore), step.start, enabled = model.busy == null && !arriving) {
                    if (model.busy == null && !arriving) host?.pickBackupToRead()
                }
                PrimaryButton(stringResource(R.string.backup_save), enabled = model.busy == null) {
                    if (model.busy == null) host?.pickBackupToWrite(model.fileName())
                }
            }
        }
    }

    AutomaticSection()
    ToFinish(model)

    HelpText(stringResource(R.string.backup_help))
}

@Composable
private fun AutomaticSection() {
    val auto = ThorApp.instance.automatic
    val host = LocalHost.current
    val enabled = auto.folder != null
    SectionLabel(stringResource(R.string.backup_auto))
    val step = rememberStep(enabled)
    StepColumn(step) {
        if (enabled) {
            val warning = auto.failure
            val line = when {
                auto.saving -> stringResource(R.string.backup_auto_saving)
                warning == Failure.FOLDER -> stringResource(R.string.backup_auto_unavailable)
                warning == Failure.FULL -> stringResource(R.string.backup_no_space)
                warning == Failure.WRITE -> stringResource(R.string.backup_not_written)
                auto.saved == 0L && auto.checked == 0L -> stringResource(R.string.update_not_checked)
                auto.saved == 0L -> ui(R.string.backup_auto_checked, date(auto.checked)).read()
                else -> ui(R.string.backup_last, date(auto.saved)).read()
            }
            EntryRow(auto.name.ifBlank { stringResource(R.string.folder) }, line,
                if (warning != null && !auto.saving) Ink.WarningOnRow else Ink.Secondary)
            if (!auto.saving && warning == null && auto.saved != 0L && auto.checked != auto.saved) {
                HelpText(ui(R.string.backup_auto_checked, date(auto.checked)).read())
            }
        }
        if (auto.denied) HelpText(stringResource(R.string.backup_auto_denied), Ink.WarningOnRow)
        ButtonRow {
            if (enabled) {
                GlassButton(stringResource(R.string.backup_auto_off), step.start) { auto.choose(null) }
                GlassButton(stringResource(R.string.backup_auto_change)) { host?.pickAutomaticFolder() }
            } else {
                GlassButton(stringResource(R.string.backup_auto_choose), step.start) { host?.pickAutomaticFolder() }
            }
        }
        HelpText(stringResource(R.string.backup_auto_help))
    }
}

@Composable
private fun RestoreAsk(q: RestoreQuestion, step: StepFocus, model: BackupModel) {
    BackLevel(model::cancel)
    val count = books(q.data.books.size).read()
    val title = ui(R.string.restore_ask, date(q.data.madeAt)).read()
    if (q.empty) {
        Question(title, stringResource(R.string.restore_ask_empty, count), stringResource(R.string.restore), step.start, warning = false, onCancel = model::cancel) {
            model.confirm(true)
        }
        return
    }
    val detail = if (q.common == 0) {
        stringResource(R.string.restore_ask_none, count, books(q.here).read())
    } else {
        pluralStringResource(
            R.plurals.restore_ask_common, q.common,
            count, books(q.here).read(), q.common,
        )
    }
    Column(
        Modifier.fillMaxWidth().background(Surface.Row, SettingShape).padding(horizontal = SettingPad, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, color = Ink.Primary, style = TypeScale.Body)
        Text(detail, color = Ink.Secondary, style = HelpStyle)
        GlassButton(stringResource(R.string.cancel), step.start.fillMaxWidth(), onClick = model::cancel)
        GlassButton(stringResource(R.string.restore_keep), Modifier.fillMaxWidth()) { model.confirm(false) }
        GlassButton(stringResource(R.string.restore_use), Modifier.fillMaxWidth()) { model.confirm(true) }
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
    SectionLabel(stringResource(if (folders.isEmpty() && p.catalogs.isEmpty()) R.string.waiting_books else R.string.restore_to_finish))
    val step = rememberStep(folders.size + p.catalogs.size + if (others.isEmpty()) 0 else 1)
    StepColumn(step) {
        folders.forEachIndexed { i, source ->
            val n = p.books.count { it.source == source }
            val path = if (source == BackupBook.DOWNLOADS) "Download/Thor Reader"
            else Uri.decode(source.substringAfterLast('/')).substringAfter(':')
            EntryRow(path.substringAfterLast('/').ifEmpty { stringResource(R.string.folder) }, facts(books(n), plain(path))!!.read()) {
                GlassButton(stringResource(R.string.match_skip)) { model.skipFolder(source) }
                GlassButton(stringResource(R.string.restore_give_access), if (i == 0) step.start else Modifier) { host?.pickRestoreFolder(source, startAt(source)) }
            }
        }
        if (others.isNotEmpty()) {
            EntryRow(pluralStringResource(R.plurals.waiting_for_file, others.size, others.size), stringResource(R.string.waiting_help)) {
                GlassButton(stringResource(if (show) R.string.hide else R.string.show), if (folders.isEmpty()) step.start else Modifier) { show = !show }
            }
            if (show) {
                others.take(50).forEach { WaitingBook(it) }
                if (others.size > 50) HelpText(pluralStringResource(R.plurals.waiting_more, others.size - 50, others.size - 50))
            }
            AskFirst(
                pluralStringResource(R.plurals.forget_ask, others.size, others.size), stringResource(R.string.forget_detail),
                stringResource(R.string.forget), onYes = model::forget,
            ) { button, ask ->
                ButtonRow {
                    GlassButton(stringResource(R.string.add_folder)) { host?.pickFolder() }
                    GlassButton(stringResource(R.string.add_files)) { host?.pickFiles() }
                    GlassButton(stringResource(R.string.forget_them), button, onClick = ask)
                }
            }
        }
        p.catalogs.forEach { c ->
            EntryRow(c.name, c.url) {
                GlassButton(stringResource(R.string.match_skip)) { model.skipCatalog(c.id) }
                GlassButton(stringResource(R.string.restore_set_up), if (folders.isEmpty() && others.isEmpty() && c == p.catalogs.first()) step.start else Modifier) {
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
