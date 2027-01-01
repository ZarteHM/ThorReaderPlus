package dev.thorreader.app.notebook

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.backup.BackupWriter
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Writes the notes of every book in the folder chosen, one Markdown file each ([NotesMarkdown]). A file is written beside,
 * read back, and only then takes the place of the one before, which is put aside meanwhile: cut short at any moment, one of
 * the two is whole. No file of the reader's is ever deleted or written over.
 */
class NotesExport(private val app: ThorApp) {
    internal val needsFolder get() = needsExportFolder(app.settings.notebookFolder, denied)

    private val resolver = app.contentResolver
    private val prefs = app.getSharedPreferences("notebook", Context.MODE_PRIVATE)

    var running by mutableStateOf(false)
        private set

    /** The folder can't be written to: another one must be chosen. */
    var denied by mutableStateOf(false)
        private set

    /** The folder is being chosen for an export, which starts then. */
    private var exportNext = false

    val folderName: String?
        get() = app.settings.notebookFolder?.let { f ->
            runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(f)).substringAfterLast('/').substringAfter(':') }.getOrDefault("")
        }

    /** "Export": [pick] shows Android's folder picker when there is no folder to write to. */
    fun press(pick: () -> Unit) {
        if (running) return
        if (needsFolder) {
            exportNext = true
            pick()
        } else export()
    }

    fun change(pick: () -> Unit) {
        if (running) return
        exportNext = false
        pick()
    }

    /** The picker's answer; null: none. (The access to the folder before is kept: books or backups may need it.) */
    fun chosen(tree: Uri?) {
        val export = exportNext
        exportNext = false
        if (tree == null) return
        val ok = runCatching { resolver.takePersistableUriPermission(tree, ACCESS) }.onFailure { Log.w(TAG, "Notes: no access to the folder chosen", it) }.isSuccess
        app.settings.updateNotebookFolder(tree.toString())
        denied = !ok
        if (ok && export) export()
    }

    private fun export() {
        val tree = Uri.parse(app.settings.notebookFolder ?: return)
        if (running) return
        running = true
        app.scope.launch {
            try {
                val books = app.notebook.gather().books
                val said = withContext(Dispatchers.IO) {
                    val words = NotesWords(app.getString(R.string.marks_highlights), app.getString(R.string.marks_bookmarks)) { ui(R.string.page_short, it).read(app.words) }
                    // (Always the same order: two books with the same names find each its own file again.)
                    val all = books.sortedWith(compareBy({ it.book.fileName }, { it.book.sizeBytes }, { b -> b.marks.minOf { it.createdAt } }))
                        .map { ExportedBook(it.book.title, it.book.author, it.book.fileName, it.fixed, it.marks) }
                    writeAll(tree, all, words)
                }
                denied = false
                app.notebook.say(said)
            } catch (e: Exception) {
                Log.w(TAG, "Notes: export failed", e)
                denied = true
                app.notebook.say(ui(R.string.notebook_no_write))
            } finally {
                running = false
            }
        }
    }

    private class Doc(val uri: Uri, val folder: Boolean)

    /** Throws if the folder itself can't be used. */
    private fun writeAll(tree: Uri, books: List<ExportedBook>, words: NotesWords): UiText {
        if (resolver.persistedUriPermissions.none { it.uri == tree && it.isReadPermission && it.isWritePermission }) throw IOException("No access")
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val files = list(tree, rootId)
        cleanPartial()
        putBack(files)
        val taken = HashSet<String>()
        val today = LocalDate.now()
        val zone = ZoneId.systemDefault()
        var done = 0
        for (b in books) {
            try {
                write(root, files, taken, b, words, today, zone)
                done++
            } catch (e: Exception) {
                Log.w(TAG, "Notes: '${b.title}' not exported", e)
                runCatching { cleanPartial() }
                if (BackupWriter.full(e)) break
            }
        }
        // (Pulled out, or read-only: nothing went through, and it isn't about one book.)
        if (done == 0 && books.isNotEmpty() && !writable(root)) throw IOException("The folder can't be written to")
        Log.i(TAG, "Notes: $done of ${books.size} books exported")
        return if (done == books.size) uiCount(R.plurals.notebook_exported, done) else ui(R.string.notebook_partial, books.size - done, books.size)
    }

    private fun list(tree: Uri, rootId: String): HashMap<String, Doc> {
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val out = HashMap<String, Doc>()
        val cursor = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId), columns, null, null, null) ?: throw IOException("Folder can't be read")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                out[NotesMarkdown.key(name)] = Doc(DocumentsContract.buildDocumentUriUsingTree(tree, id), c.getString(2) == Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    private fun writable(root: Uri): Boolean = runCatching {
        resolver.query(root, arrayOf(Document.COLUMN_FLAGS), null, null, null)?.use { it.moveToFirst() && it.getInt(0) and Document.FLAG_DIR_SUPPORTS_CREATE != 0 }
    }.getOrNull() == true

    private fun write(
        root: Uri, files: HashMap<String, Doc>, taken: HashSet<String>, b: ExportedBook, words: NotesWords, today: LocalDate, zone: ZoneId,
    ) {
        var old: String? = null
        val spot = NotesMarkdown.spot(NotesMarkdown.baseName(b.title, b.author), b.fileName, files.keys, taken) { k ->
            files.getValue(k).let { if (it.folder) null else text(it.uri) }.also { old = it }
        }
        val key = NotesMarkdown.key(spot.name)
        taken += key
        val text = NotesMarkdown.write(b, words, today, zone, spot.kept ?: "\n")
        val before = files[key]?.uri?.takeIf { spot.kept != null }
        if (before != null && old == text) return

        // Written beside, and read back.
        val partial = DocumentsContract.createDocument(resolver, root, ANY, spot.name + NEW) ?: throw IOException("No document")
        prefs.edit().putString("partial", partial.toString()).commit()
        val bytes = text.toByteArray()
        (resolver.openOutputStream(partial, "wt") ?: throw IOException("No stream")).use { o ->
            o.write(bytes)
            // Onto the card itself, as far as it can.
            (o as? FileOutputStream)?.let { f -> runCatching { f.fd.sync() } }
        }
        if (!bytes(partial).contentEquals(bytes)) throw IOException("The file differs")

        // Then in its place.
        val aside = before?.let { rename(it, spot.name + OLD) }
        var placed: Uri? = null
        try {
            // (Written in Obsidian since it was read: it stays, the next export has it.)
            if (aside != null && text(aside) != old) throw IOException("Changed meanwhile")
            placed = rename(partial, spot.name)
        } catch (e: Exception) {
            if (aside != null) runCatching { rename(aside, spot.name) }.onFailure { Log.e(TAG, "Notes: the file before stays as '${spot.name}$OLD' until the next export", it) }
            throw e
        }
        prefs.edit().remove("partial").commit()
        files[key] = Doc(placed, folder = false)
        if (aside != null) runCatching { DocumentsContract.deleteDocument(resolver, aside) }
    }

    /** Named exactly [to], or it throws and nothing has changed: Android gives another name when that one is there. */
    private fun rename(uri: Uri, to: String): Uri {
        val from = name(uri) ?: throw IOException("No file")
        val now = DocumentsContract.renameDocument(resolver, uri, to) ?: throw IOException("Not renamed")
        if (name(now) == to) return now
        runCatching { DocumentsContract.renameDocument(resolver, now, from) }
        throw IOException("The name '$to' isn't free")
    }

    private fun name(uri: Uri): String? =
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

    /** A file half written by an export that was stopped. Only the very one, while it still has its passing name. */
    private fun cleanPartial() {
        val uri = Uri.parse(prefs.getString("partial", null) ?: return)
        if (runCatching { name(uri) }.getOrNull()?.endsWith(NEW) == true) runCatching { DocumentsContract.deleteDocument(resolver, uri) }
        prefs.edit().remove("partial").commit()
    }

    /** An export stopped between its two renames: the file put aside gets its name back, unless the new one is there. */
    private fun putBack(files: HashMap<String, Doc>) {
        for (k in files.keys.filter { it.endsWith(OLD) }) {
            val aside = files.getValue(k)
            runCatching {
                if (aside.folder || text(aside.uri)?.let(NotesMarkdown::isExport) != true) return@runCatching
                val key = k.removeSuffix(OLD)
                if (key in files) {
                    if (text(files.getValue(key).uri)?.let(NotesMarkdown::isExport) == true) DocumentsContract.deleteDocument(resolver, aside.uri)
                } else {
                    val name = name(aside.uri)?.removeSuffix(OLD) ?: return@runCatching
                    files[key] = Doc(rename(aside.uri, name), folder = false)
                }
                files.remove(k)
            }.onFailure { Log.w(TAG, "Notes: a file put aside stays there", it) }
        }
    }

    private fun bytes(uri: Uri): ByteArray {
        val b = (resolver.openInputStream(uri) ?: throw IOException("No stream")).use { it.readNBytes(MAX_BYTES + 1) }
        if (b.size > MAX_BYTES) throw IOException("Too large")
        return b
    }

    /** Null: not UTF-8, so not ours. Throws if it can't be read. */
    private fun text(uri: Uri): String? {
        val b = bytes(uri)
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private companion object {
        const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        /** Android adds an ending of its own to any other type. */
        const val ANY = "application/octet-stream"
        /** Neither is the name of a book for the importer. */
        const val NEW = ".thor-new"
        const val OLD = ".thor-old"
        const val MAX_BYTES = 32 * 1024 * 1024
    }
}

internal fun needsExportFolder(folder: String?, denied: Boolean) = folder == null || denied
