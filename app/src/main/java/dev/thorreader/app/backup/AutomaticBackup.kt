package dev.thorreader.app.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.Background
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only foreground events start checks. Folder changes wait for a copy already under way. */
class AutomaticBackup(private val app: ThorApp) {
    enum class Failure { FOLDER, FULL, WRITE }

    private val prefs = app.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val resolver = app.contentResolver
    private val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    var folder by mutableStateOf(prefs.getString("auto_folder", null))
        private set
    var name by mutableStateOf(prefs.getString("auto_name", "").orEmpty())
        private set
    var saved by mutableStateOf(prefs.getLong("auto_saved", 0))
        private set
    var checked by mutableStateOf(prefs.getLong("auto_checked", 0))
        private set
    var failure by mutableStateOf(Failure.entries.find { it.name == prefs.getString("auto_error", null) })
        private set
    var saving by mutableStateOf(false)
        private set
    var denied by mutableStateOf(false)
        private set
    private var waiting: Job? = null
    private var changing = false

    /** Called only when the library can actually show the message. */
    fun takeNotice(): Boolean {
        if (failure == null || folder == null) return false
        val today = AutomaticRules.day(System.currentTimeMillis())
        if (prefs.getLong("auto_told", Long.MIN_VALUE) == today) return false
        prefs.edit().putLong("auto_told", today).apply()
        return true
    }

    fun stopWaiting() {
        waiting?.cancel()
        waiting = null
    }

    fun schedule() {
        if (folder == null || changing) return
        stopWaiting()
        waiting = app.scope.launch {
            delay(20_000)
            whenFree()
            startCheck(false)
        }
    }

    /** Books are often still being looked for: a while is given to that, rather than losing the turn. */
    private suspend fun whenFree() {
        withTimeoutOrNull(FREE_WAIT_MS) { while (!app.canBackUp()) delay(500) }
    }

    private suspend fun startCheck(force: Boolean) {
        if (!app.canBackUp()) return
        withContext(Background.dispatcher) {
            Background.awaitAllowed()
            BackupWriter.exclusive {
                if (app.backup.restoreStaged) return@exclusive
                val tree = withContext(Dispatchers.Main) {
                    if (changing || !app.canBackUp()) null else folder?.also { waiting = null }
                } ?: return@exclusive
                val now = System.currentTimeMillis()
                val day = prefs.getLong("auto_day", Long.MIN_VALUE)
                val failed = prefs.getLong("auto_failed", 0).takeIf { it != 0L }
                if (!AutomaticRules.due(now, day, failed, force)) return@exclusive
                saving = true
                try {
                    runCheck(Uri.parse(tree))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Automatic backup failed", e)
                    val why = when {
                        BackupWriter.full(e) -> Failure.FULL
                        e is FolderUnavailable || e is SecurityException -> Failure.FOLDER
                        else -> Failure.WRITE
                    }
                    prefs.edit().putString("auto_error", why.name).putLong("auto_failed", System.currentTimeMillis()).apply()
                    failure = why
                } finally {
                    saving = false
                }
            }
        }
    }

    fun choose(uri: Uri?) {
        if (changing) return
        changing = true
        stopWaiting()
        app.scope.launch {
            val ok = try {
                BackupWriter.exclusive { withContext(Background.dispatcher) { changeFolder(uri) } }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Cannot change backup folder", e)
                false
            } finally {
                changing = false
            }
            denied = !ok
            if (ok && uri != null) {
                waiting = launch {
                    whenFree()
                    startCheck(true)
                }
            }
        }
    }

    private fun granted(tree: Uri) = resolver.persistedUriPermissions.any {
        it.uri == tree && it.isReadPermission && it.isWritePermission
    }

    /** Only what was taken for the backups: books may be read through the same access, even once their folder isn't watched. */
    private suspend fun release(tree: Uri) {
        if (tree.toString() in app.settings.watchedFolders || tree.toString() == app.settings.notebookFolder) return
        if (app.db.books().all().any { it.uri.startsWith("$tree/document/") }) return
        runCatching { resolver.releasePersistableUriPermission(tree, access) }
    }

    private suspend fun changeFolder(tree: Uri?) {
        val old = folder?.let(Uri::parse)
        val had = tree != null && resolver.persistedUriPermissions.any { it.uri == tree }
        val taken = prefs.getBoolean("auto_taken", false)
        if (tree != null) {
            try {
                resolver.takePersistableUriPermission(tree, access)
                check(granted(tree))
            } catch (e: Exception) {
                // (The folder used until now goes on.)
                if (tree != old && !had) release(tree)
                throw e
            }
        }
        if (old == tree) return
        if (old != null) runCatching { cleanPartial(old) }
        val label = tree?.let { DocumentsContract.getTreeDocumentId(it).substringAfterLast('/').substringAfter(':') }.orEmpty()
        check(prefs.edit().putString("auto_folder", tree?.toString()).putString("auto_name", label)
            .putBoolean("auto_taken", tree != null && !had).remove("auto_hash").remove("auto_copies").remove("auto_partial").remove("auto_saved")
            .remove("auto_checked").remove("auto_day").remove("auto_failed").remove("auto_error").commit())
        folder = tree?.toString()
        name = label
        saved = 0
        checked = 0
        failure = null
        if (old != null && taken) release(old)
    }

    private class FolderUnavailable(cause: Throwable) : Exception(cause)

    /** Query just the folder itself, never its children. Cards and providers can disappear. */
    private fun parent(tree: Uri): Uri = try {
        check(granted(tree))
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val label = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            check(it.moveToFirst())
            it.getString(0)
        } ?: error("No folder")
        if (label != name) {
            prefs.edit().putString("auto_name", label).apply()
            name = label
        }
        root
    } catch (e: Exception) {
        throw FolderUnavailable(e)
    }

    private fun belongs(tree: Uri, uri: Uri): Boolean = runCatching {
        val id = DocumentsContract.getDocumentId(uri)
        id != DocumentsContract.getTreeDocumentId(tree) &&
            DocumentsContract.buildDocumentUriUsingTree(tree, id) == uri
    }.getOrDefault(false)

    /** An unavailable provider is not evidence that the file is gone. */
    private fun exists(uri: Uri): Boolean = try {
        // Some providers return a null cursor for a missing document. Opening it tells us why.
        resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() }
            ?: resolver.openFileDescriptor(uri, "r")?.use { true }
            ?: error("No reply from provider")
    } catch (_: FileNotFoundException) {
        false
    } catch (_: IllegalArgumentException) {
        // What some versions of Android say of a missing file. The folder itself has just answered.
        false
    }

    /** Its length, or -1: a card pulled out too early can leave a copy cut short. */
    private fun length(uri: Uri): Long = runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1

    private fun remove(uri: Uri): Boolean =
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false) || runCatching { !exists(uri) }.getOrDefault(false)

    private fun cleanPartial(tree: Uri) {
        val uri = Uri.parse(prefs.getString("auto_partial", null) ?: return)
        check(belongs(tree, uri) && remove(uri))
        check(prefs.edit().remove("auto_partial").commit())
    }

    private suspend fun runCheck(tree: Uri) {
        val root = parent(tree)
        cleanPartial(tree)
        val old = AutomaticRules.decode(prefs.getString("auto_copies", "[]").orEmpty())
            .takeIf { list -> list.all { belongs(tree, Uri.parse(it.uri)) } }.orEmpty()
        val previous = prefs.getString("auto_hash", null)
        var hash = ""
        var partial: Uri? = null
        try {
            val result = BackupWriter.write(app, needed = { data, images ->
                val pictures = images.mapValues { (_, f) -> AutomaticRules.Picture(f.length(), f.lastModified()) }
                hash = AutomaticRules.fingerprint(data, pictures)
                val last = old.firstOrNull()
                // (In doubt, one copy more.)
                val present = hash == previous && last != null && length(Uri.parse(last.uri)) == last.size
                AutomaticRules.needed(data, hash, previous, present)
            }) { data ->
                val stamp = SimpleDateFormat("yyyy-MM-dd HHmmss", Locale.US).format(Date(data.madeAt))
                val file = "Thor Reader+ auto $stamp.${BackupZip.EXTENSION}"
                val uri = DocumentsContract.createDocument(resolver, root, "application/octet-stream", file)
                    ?: error("No document")
                check(belongs(tree, uri) && old.none { it.uri == uri.toString() })
                partial = uri
                check(prefs.edit().putString("auto_partial", uri.toString()).commit())
                uri
            }
            val now = System.currentTimeMillis()
            val checkedAt = result?.first?.madeAt ?: now
            val edit = prefs.edit().putLong("auto_checked", checkedAt).putLong("auto_day", AutomaticRules.day(now))
                .remove("auto_failed").remove("auto_error")
            val copies = if (result != null) {
                val data = result.first
                val copy = Copy(checkNotNull(partial).toString(), data.madeAt, data.books.size, result.second)
                val all = listOf(copy) + old
                edit.putLong("auto_saved", copy.date).putString("auto_hash", hash)
                    .putString("auto_copies", AutomaticRules.encode(all)).remove("auto_partial")
                all
            } else old
            if (!edit.commit()) {
                // A failed commit still changed the in-memory preferences. Undo the new record.
                prefs.edit().remove("auto_day").putLong("auto_checked", checked).putLong("auto_saved", saved)
                    .putString("auto_hash", previous).putString("auto_copies", AutomaticRules.encode(old))
                    .putString("auto_partial", partial?.toString()).commit()
                error("Could not record backup")
            }
            partial = null
            checked = checkedAt
            failure = null
            if (result != null) {
                saved = result.first.madeAt
                // (Without the books that wait, this copy isn't as good as those before it: they all stay.)
                if (!app.backup.waitingUnreadable) runCatching { rotate(copies) }.onFailure { Log.w(TAG, "Could not trim backups", it) }
            }
        } finally {
            partial?.let { if (remove(it)) prefs.edit().remove("auto_partial").commit() }
        }
    }

    private fun rotate(copies: List<Copy>) {
        val gone = copies.drop(1).filter { runCatching { !exists(Uri.parse(it.uri)) }.getOrDefault(false) }
            .mapTo(HashSet()) { it.uri }
        AutomaticRules.rotate(copies, gone).forEach {
            if (remove(Uri.parse(it.uri))) gone.add(it.uri)
        }
        if (gone.isNotEmpty()) {
            prefs.edit().putString("auto_copies", AutomaticRules.encode(copies.filterNot { it.uri in gone })).commit()
        }
    }

    private companion object {
        const val FREE_WAIT_MS = 120_000L
    }
}
