package dev.thorreader.app.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.artifex.mupdf.fitz.Document
import dev.thorreader.app.R
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.convert.BookSource
import dev.thorreader.app.convert.DrmProtectedException
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookDao
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.MuPdf
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.facts
import dev.thorreader.app.io.ComicArchives
import dev.thorreader.app.io.ImageArchive
import dev.thorreader.app.io.LockedArchiveException
import dev.thorreader.app.io.SafFile
import dev.thorreader.app.io.SafFolderImageArchive
import dev.thorreader.app.io.SingleImageArchive
import dev.thorreader.app.io.TarImageArchive
import dev.thorreader.app.metadata.ServerInfo
import dev.thorreader.app.io.ZipImageArchive
import dev.thorreader.app.io.queryFileInfo
import dev.thorreader.app.notebook.NotesMarkdown
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import dev.thorreader.app.why
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Imports books chosen with the system file picker (single files or a whole folder). */
class Importer(private val context: Context, private val dao: BookDao, private val scope: CoroutineScope) {

    /** Shown on the library screen while importing; null when idle. */
    var status by mutableStateOf<UiText?>(null)
        private set

    /** [status] says how it ended (to be read in full), not what is going on. */
    var statusFinal by mutableStateOf(false)
        private set

    /** Books are being added, or the watched folders looked at (even silently). */
    var importing by mutableStateOf(false)
        private set

    private val mutex = Mutex()
    private var clearJob: Job? = null

    /** [format] is set for a folder of pictures (it has no file extension). */
    /** [folder]: the folder it is in (a series folder of chapter files names the series). */
    private class Candidate(val uri: Uri, val name: String, val size: Long, val format: BookFormat? = null, val folder: String? = null)

    // ---- books the user removed from the library ---------------------------------------------------

    private val removedPrefs by lazy { context.getSharedPreferences("removed_books", Context.MODE_PRIVATE) }
    private val removedLock = Any()

    private fun removedUris(): Set<String> = synchronized(removedLock) { removedPrefs.getStringSet("uris", emptySet())!!.toHashSet() }

    private fun editRemoved(change: (MutableSet<String>) -> Boolean) = synchronized(removedLock) {
        val s = removedPrefs.getStringSet("uris", emptySet())!!.toHashSet()
        if (change(s)) removedPrefs.edit().putStringSet("uris", s).apply()
    }

    /**
     * The user removed the book at [uri] from the library: if it is a watched folder's file, the
     * folder's next scan doesn't bring it back (adding it by hand does).
     */
    fun rememberRemoved(uri: String) {
        val folders = ThorApp.instance.settings.watchedFolders
        if (folders.none { uri.startsWith("$it/document/") }) return
        scope.launch(Dispatchers.IO) { editRemoved { it.add(uri) } }
    }

    private fun forgetRemoved(uri: String) = editRemoved { it.remove(uri) }

    /** Added by hand: whatever of these the user removed before may come back. */
    private fun allowAgain(uris: Collection<String>, treePrefix: String? = null) = editRemoved { s ->
        s.removeAll(uris.toSet()) or (treePrefix != null && s.removeAll { it.startsWith(treePrefix) })
    }

    /** A book just added. [madeCover]: its file has no cover, the one shown is only its first page. [lookUp]: the online lookup is to be asked. */
    class Added(val id: Long, val madeCover: Boolean, var lookUp: Boolean = true)

    /** What the server of downloaded files says of them, before the online lookup is asked. */
    interface ServerStep {
        /** What is already known. Nothing slow. */
        suspend fun known(book: Added)

        /** What has to be asked for. */
        suspend fun ask(book: Added)
    }

    /** [after]: run once they are in the library (an online series' info applied to them). [server]: before and after that. */
    fun importFiles(uris: List<Uri>, after: (suspend () -> Unit)? = null, server: ServerStep? = null, comicEntry: Opds.Entry? = null) {
        if (uris.isEmpty()) return
        scope.launch(dev.thorreader.app.Background.dispatcher) {
            allowAgain(uris.map { it.toString() })
            val added = if (server != null) ArrayList<Added>() else null
            mutex.withLock {
                guarded {
                    val cands = uris.mapNotNull { u -> queryFileInfo(context, u)?.let { Candidate(u, it.name, it.size) } }
                    run(cands, hold = added, comicEntry = comicEntry)
                }
            }
            added?.forEach { b -> runCatching { server?.known(b) }.onFailure { e -> Log.w(TAG, "The catalog's info wasn't kept (${e.javaClass.simpleName})") } }
            after?.let { runCatching { it() }.onFailure { e -> Log.w(TAG, "After import failed", e) } }
            if (added.isNullOrEmpty()) return@launch
            // (Whatever happens there, the books are in the library and get their lookup.)
            added.forEach { b -> runCatching { server?.ask(b) }.onFailure { e -> Log.w(TAG, "The server's info didn't come (${e.javaClass.simpleName})") } }
            ThorApp.instance.lookup.enqueue(added.filter { it.lookUp }.map { it.id }, "download")
        }
    }

    fun importFolder(tree: Uri) {
        scope.launch(dev.thorreader.app.Background.dispatcher) {
            allowAgain(emptyList(), "$tree/document/")
            mutex.withLock {
                guarded {
                    postStatus(ui(R.string.import_scanning))
                    val found = ArrayList<Candidate>()
                    val known = dao.importKeys().mapTo(HashSet()) { it.uri }
                    runCatching { scanTree(tree, found, known) }
                        .onFailure { Log.e(TAG, "Folder scan failed", it) }
                    Log.i(TAG, "Folder scan found ${found.size} supported files")
                    run(found)
                }
            }
        }
    }

    /** Every book below the root of [tree] into [out]. Throws if a folder can't be read. [known]: the addresses of the library's books. */
    private fun scanTree(tree: Uri, out: MutableList<Candidate>, known: Set<String>) {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val rootName = queryFileInfo(context, DocumentsContract.buildDocumentUriUsingTree(tree, rootId))?.name
            ?: rootId.substringAfterLast('/').substringAfterLast(':').ifEmpty { "Pictures" }
        scan(tree, rootId, rootName, out, 0, null, known)
    }

    /** Uptime of the last automatic refresh (they are at most one a minute). */
    @Volatile
    private var lastRefreshAt = 0L

    /**
     * Scan the watched folders again: new files are added, books whose file is gone leave the
     * library, and books whose file changed size are read again (reading position kept).
     * [manual] = the "Refresh now" button: always says what happened. Automatic refreshes stay
     * silent when nothing changed, and skip their turn while an import is running.
     */
    fun refreshWatched(reason: String, manual: Boolean = false) {
        val app = ThorApp.instance
        val folders = app.settings.watchedFolders
        if (folders.isEmpty()) {
            if (manual) finalStatus(ui(R.string.import_no_folders))
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (!manual && now - lastRefreshAt < MIN_REFRESH_GAP_MS) return
        lastRefreshAt = now
        scope.launch(dev.thorreader.app.Background.dispatcher) {
            if (!manual && mutex.isLocked) return@launch
            mutex.withLock {
                guarded {
                    Log.i(TAG, "Refreshing ${folders.size} watched folder(s): $reason")
                    if (manual) postStatus(ui(R.string.import_refreshing))
                    val granted = context.contentResolver.persistedUriPermissions
                        .filter { it.isReadPermission }.map { it.uri.toString() }.toSet()
                    val books = dao.all()
                    val known = books.map { it.uri }.toHashSet()
                    val fresh = ArrayList<Candidate>()
                    // Books whose file isn't where it was: renamed / moved (matched below) or deleted.
                    val gone = ArrayList<Book>()
                    var removed = 0
                    var updated = 0
                    var moved = 0
                    var unreachable = 0
                    val removedByUser = removedUris()
                    for (f in folders) {
                        dev.thorreader.app.Background.awaitAllowed()
                        if (f !in granted) {
                            Log.w(TAG, "Watched folder no longer readable (permission gone)")
                            unreachable++
                            continue
                        }
                        val here = ArrayList<Candidate>()
                        val ok = runCatching { scanTree(Uri.parse(f), here, known) }
                            .onFailure { Log.w(TAG, "Watched folder scan failed: ${it.message}") }
                            .isSuccess
                        fresh += here.filter { it.uri.toString() !in known }
                        // Half a scan (card removed, folder renamed...) must never empty the library.
                        if (!ok) {
                            unreachable++
                            continue
                        }
                        val prefix = "$f/document/"
                        val mine = books.filter { it.uri.startsWith(prefix) }
                        if (here.isEmpty() && mine.isNotEmpty()) {
                            Log.w(TAG, "Watched folder looks empty: keeping its ${mine.size} book(s) (storage not mounted?)")
                            continue
                        }
                        val onDisk = here.associateBy { it.uri.toString() }
                        // Removed-by-the-user marks of files no longer in this folder aren't needed any more.
                        removedByUser.filter { it.startsWith(prefix) && it !in onDisk }.forEach { forgetRemoved(it) }
                        for (b in mine) {
                            val c = onDisk[b.uri]
                            if (c == null) {
                                gone += b
                            } else if (c.size >= 0 && b.sizeBytes >= 0 && c.size != b.sizeBytes) {
                                dev.thorreader.app.Background.awaitAllowed()
                                if (refreshFile(b, c)) updated++
                            }
                        }
                    }
                    // A file renamed or moved inside the folders (Mihon renaming, Syncthing) is the
                    // same book at a new place: its row moves, keeping position, bookmark, edits, cover.
                    val freshByUri = fresh.associateBy { it.uri.toString() }
                    val matches = matchMoved(
                        gone.map { FileRef(it.uri, it.fileName, it.sizeBytes) },
                        fresh.filter { it.uri.toString() !in removedByUser }.map { FileRef(it.uri.toString(), it.name, it.size) },
                    )
                    val open = ThorApp.instance.session?.book?.id
                    // The file may come back: what was read and marked in it waits for it, like after a restore.
                    val lost = gone.filter { matches[it.uri]?.let { u -> freshByUri[u] } == null && it.id != open }
                    val put = lost.isEmpty() || runCatching { app.backup.keepGone(lost.map { it.id }) }
                        .onFailure { Log.e(TAG, "Places of ${lost.size} book(s) without a file couldn't be kept: not removed yet", it) }.isSuccess
                    for (b in gone) {
                        val to = matches[b.uri]?.let { freshByUri[it] }
                        if (to != null) {
                            dao.setFile(b.id, to.uri.toString(), to.name)
                            fresh.remove(to)
                            moved++
                            Log.i(TAG, "Watched folder: '${b.title}' renamed / moved; kept with its reading position")
                            if (to.size >= 0 && b.sizeBytes >= 0 && to.size != b.sizeBytes) {
                                if (refreshFile(b.copy(uri = to.uri.toString(), fileName = to.name), to)) updated++
                            }
                        } else if (b.id == open) {
                            Log.i(TAG, "File gone from watched folder, but '${b.title}' is open: kept for now")
                        } else if (put) {
                            withContext(Dispatchers.Main) {
                                if (app.inUse(b.id)) Log.i(TAG, "File gone from watched folder, but '${b.title}' was just opened: kept for now")
                                else {
                                    Log.i(TAG, "File gone from watched folder: removing '${b.title}'")
                                    app.removeBook(b, remember = false)
                                    removed++
                                }
                            }
                        }
                    }
                    // A book the user removed from the library stays removed (adding it by hand brings it back).
                    fresh.removeAll { it.uri.toString() in removedByUser }
                    val drm = intArrayOf(0)
                    val locked = intArrayOf(0)
                    val added = if (fresh.isEmpty()) 0 else run(fresh, report = false, drmOut = drm, lockedOut = locked)
                    val parts = buildList {
                        if (added > 0) add(uiCount(R.plurals.import_new, added))
                        if (updated > 0) add(uiCount(R.plurals.import_updated, updated))
                        if (moved > 0) add(uiCount(R.plurals.import_moved, moved))
                        if (removed > 0) add(uiCount(R.plurals.import_removed, removed))
                        if (drm[0] > 0) add(uiCount(R.plurals.import_drm, drm[0]))
                        if (locked[0] > 0) add(uiCount(R.plurals.import_locked, locked[0]))
                        if (unreachable > 0) add(uiCount(R.plurals.import_unreachable, unreachable))
                    }
                    Log.i(TAG, "Watched folders refreshed: added=$added updated=$updated moved=$moved removed=$removed unreachable=$unreachable")
                    when {
                        parts.isNotEmpty() -> finalStatus(ui(R.string.import_refreshed, facts(parts, ", ")!!))
                        manual -> finalStatus(ui(R.string.import_refreshed_nothing))
                        else -> postStatus(null)
                    }
                }
            }
        }
    }

    /** A watched book's file changed: read its page count and cover again (position kept). */
    private suspend fun refreshFile(b: Book, c: Candidate): Boolean {
        if (ThorApp.instance.session?.book?.id == b.id) return false // open right now: next refresh
        val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull() ?: return false
        val meta = try {
            extract(c.uri, c.name, c.size, format)
        } catch (t: Throwable) {
            Log.w(TAG, "Changed file '${c.name}' unreadable: ${t.message}")
            return false
        }
        // (The server's was better than the file's.)
        val cover = if (dev.thorreader.app.metadata.ServerRules.hasServerCover(b)) null else saveCover(meta)
        if (cover != null) b.coverPath?.let { File(it).delete() }
        dao.setFileInfo(b.id, c.size, meta.pageCount, cover ?: b.coverPath)
        if (cover != null) ThorApp.instance.palettes.of(b.copy(coverPath = cover))
        // The converted copy (MOBI, DOCX...) is keyed by size: the old one is stale now.
        runCatching { BookSource.convertedFile(context, b.uri, b.sizeBytes).delete() }
        Log.i(TAG, "Re-read changed file '${b.title}' (${b.sizeBytes} -> ${c.size} bytes, ${meta.pageCount} pages)")
        return true
    }

    /** The notebook's files found so far, and their size: a watched folder is looked at often, and each would be opened every time. */
    private val exports = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** A Markdown file of a folder that the notebook wrote. One that can't be read now isn't added either: the next look will tell. */
    private fun isExportHere(uri: Uri, size: Long, known: Set<String>): Boolean {
        val key = uri.toString()
        if (key in known) return false
        if (size >= 0 && exports[key] == size) return true
        val ours = isExport(uri) ?: return true
        if (ours) exports[key] = size else exports.remove(key)
        return ours
    }

    /** Null: can't be read. */
    private fun isExport(uri: Uri): Boolean? = runCatching {
        SafFile.open(context, uri).use { NotesMarkdown.isExport(it.readHead(NotesMarkdown.HEAD).toString(Charsets.UTF_8)) }
    }.getOrNull()

    /**
     * Book files anywhere below [docId]. A folder that holds pictures but no books becomes one
     * comic (pictures next to books, like covers, are ignored).
     */
    private fun scan(tree: Uri, docId: String, dirName: String, out: MutableList<Candidate>, depth: Int, parentName: String?, known: Set<String>) {
        if (depth > 12) return
        var images = 0
        var imageBytes = 0L
        var books = 0
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val cursor = context.contentResolver.query(children, cols, null, null, null)
            ?: throw java.io.IOException("Folder can't be read")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                val size = if (c.isNull(3)) -1 else c.getLong(3)
                val format = BookFormat.fromFileName(name)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!name.startsWith(".") && name != "__MACOSX") scan(tree, id, name, out, depth + 1, dirName, known)
                } else if (format == BookFormat.IMAGE) {
                    if (!name.startsWith(".")) {
                        images++
                        imageBytes += size.coerceAtLeast(0)
                    }
                } else if (format == BookFormat.MARKDOWN && isExportHere(DocumentsContract.buildDocumentUriUsingTree(tree, id), size, known)) {
                    // The notebook's own files are no books (nor a reason not to see the pictures beside them).
                } else if (format != null) {
                    books++
                    out += Candidate(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size, folder = dirName)
                    if (out.size % 25 == 0) postStatus(uiCount(R.plurals.import_scanning_found, out.size))
                }
            }
        }
        if (images > 0 && books == 0) {
            out += Candidate(DocumentsContract.buildDocumentUriUsingTree(tree, docId), dirName, imageBytes, BookFormat.IMAGES, folder = parentName)
        }
    }

    /** Imports [cands]; returns how many were added. [report] = false: no final status. [hold]: gets them, and the online lookup isn't asked yet. */
    private suspend fun run(
        cands: List<Candidate>, report: Boolean = true, drmOut: IntArray? = null, lockedOut: IntArray? = null, hold: MutableList<Added>? = null,
        comicEntry: Opds.Entry? = null,
    ): Int {
        val existing = ImportIndex()
        dao.importKeys().forEach { k -> existing.add(k.uri, docKey(Uri.parse(k.uri)), k.fileName, k.sizeBytes) }
        var added = 0
        var skipped = 0
        var drm = 0
        var locked = 0
        var failed = 0
        val newIds = ArrayList<Long>()
        var comicsAdded = 0
        cands.forEachIndexed { i, c ->
            dev.thorreader.app.Background.awaitAllowed() // pauses while reading pages / app hidden / screen off
            val named = c.format ?: BookFormat.fromFileName(c.name)
            // The same file picked once on its own and once in a folder has two different uris.
            val doc = docKey(c.uri)
            if (named == null || existing.contains(c.uri.toString(), doc, c.name, c.size)) {
                skipped++
                return@forEachIndexed
            }
            // (Picked by hand: those of a folder were looked at already.)
            if (named == BookFormat.MARKDOWN && c.folder == null && isExport(c.uri) == true) {
                Log.i(TAG, "Not imported: '${c.name}' was written by the notebook")
                skipped++
                return@forEachIndexed
            }
            postStatus(ui(R.string.import_importing, i + 1, cands.size, c.name))
            val format = realFormat(c.uri, named)
            // One unreadable file, cover or a full disk must not end the whole import.
            var coverPath: String? = null
            try {
                val meta = try {
                    extract(c.uri, c.name, c.size, format)
                } catch (e: DrmProtectedException) {
                    Log.w(TAG, "Not imported: '${c.name}' is DRM-protected")
                    drm++
                    return@forEachIndexed
                } catch (e: LockedArchiveException) {
                    Log.w(TAG, "Not imported: '${c.name}' is password-protected")
                    locked++
                    return@forEachIndexed
                } catch (t: Throwable) {
                    Log.w(TAG, "Metadata extraction failed for ${c.name}", t)
                    ExtractedMeta()
                }
                coverPath = try {
                    saveCover(meta)
                } catch (t: Throwable) {
                    Log.w(TAG, "Cover of ${c.name} couldn't be saved", t)
                    null
                }
                // A picture folder has no extension: don't let "Vol. 2" lose its number to the "." rule.
                val filled = withFileMeta(
                    Book(
                        uri = c.uri.toString(),
                        fileName = c.name,
                        format = format.name,
                        sizeBytes = c.size,
                        title = c.name,
                        pageCount = meta.pageCount,
                        coverPath = coverPath,
                        // New books start in the last mode used while reading.
                        mode = ThorApp.instance.settings.lastBookMode.name,
                        lookupState = "pending",
                    ),
                    meta, comicEntry,
                )
                // A direction chosen earlier for this series applies to new volumes too.
                val book = withFolder(filled, c.folder)
                val seriesRtl = seriesKey(book.series)?.let { dao.seriesRtl(it) }
                val newId = dao.insert(book.copy(rtlOverride = seriesRtl))
                if (newId > 0) {
                    added++
                    newIds += newId
                    hold?.add(Added(newId, madeCover = format.reflowable && meta.coverBytes == null))
                    existing.add(c.uri.toString(), doc, c.name, c.size)
                    if (format.comic && !book.isManga) comicsAdded++
                    Log.i(TAG, "Imported '${book.title}' (${format.label}, ${book.pageCount} pages, series=${book.series} #${book.seriesNumber}, manga flag=${book.mangaRtl}, series direction=${seriesRtl ?: "none"})")
                    ThorApp.instance.palettes.of(book.copy(id = newId)) // its cover's colours, ready for the library
                } else {
                    coverPath?.let { File(it).delete() } // not added: its cover would be left behind
                    skipped++
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // the book may already be saved: keep its cover
            } catch (t: Throwable) {
                Log.w(TAG, "Not imported: ${c.name}", t)
                coverPath?.let { File(it).delete() }
                failed++
            }
        }
        runCatching { ThorApp.instance.shelves.justCame(newIds) }.onFailure { Log.w(TAG, "The series of the new books weren't looked at", it) }
        // Online info for the new books (in the background, one at a time).
        // Books a restored backup was waiting for get their place and details back (no lookup then).
        val restored = runCatching { ThorApp.instance.backup.adopt(newIds) }
            .onFailure { Log.w(TAG, "Backup: couldn't restore the new books", it) }.getOrDefault(emptySet())
        if (hold != null) hold.forEach { it.lookUp = it.id !in restored }
        else ThorApp.instance.lookup.enqueue(newIds.filterNot { it in restored }, "import")
        if (comicsAdded > 0) ThorApp.instance.lookup.comicsImported()
        drmOut?.set(0, drm)
        lockedOut?.set(0, locked)
        if (!report) return added
        if (locked > 0 && added == 0 && skipped == 0 && failed == 0 && drm == 0) {
            finalStatus(uiCount(R.plurals.import_all_locked, locked))
            return added
        }
        if (drm > 0 && added == 0 && skipped == 0 && failed == 0 && locked == 0) {
            finalStatus(uiCount(R.plurals.import_all_drm, drm))
            return added
        }
        finalStatus(
            facts(
                uiCount(R.plurals.import_added, added),
                if (drm > 0) uiCount(R.plurals.import_added_drm, drm) else null,
                if (locked > 0) uiCount(R.plurals.import_added_locked, locked) else null,
                if (failed > 0) uiCount(R.plurals.import_added_failed, failed) else null,
                if (skipped > 0) uiCount(R.plurals.import_added_skipped, skipped) else null,
                between = ", ",
            )!!,
        )
        return added
    }

    /** One-time pass: books imported before numbers were read everywhere get theirs (no file is opened). */
    suspend fun fillMissingNumbers() {
        val prefs = context.getSharedPreferences("thor_reader", Context.MODE_PRIVATE)
        if (prefs.getBoolean("numbers_filled_v1", false)) return
        var filled = 0
        for (b in dao.all()) {
            if (b.seriesNumber != null || b.edited("number")) continue
            val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull() ?: continue
            if (!format.comic && !b.isManga) continue
            val n = numberFromNames(b.fileName, format, b.title) ?: continue
            dao.setSeriesNumber(b.id, n)
            filled++
        }
        prefs.edit().putBoolean("numbers_filled_v1", true).apply()
        if (filled > 0) Log.i(TAG, "Filled in the missing number of $filled book(s) from their file names")
    }

    /** Re-read one book's metadata from its file with the current rules (one-time re-scan). */
    fun rescan(b: Book): Book? = runCatching {
        withFileMeta(b, extract(Uri.parse(b.uri), b.fileName, b.sizeBytes, BookFormat.valueOf(b.format)))
    }.onFailure { Log.w(TAG, "Re-scan of '${b.title}' failed: ${it.message}") }.getOrNull()

    /** Any failure still ends with a final status that then clears itself. */
    private suspend fun guarded(block: suspend () -> Unit) {
        importing = true
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            postStatus(null)
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Import failed", t)
            finalStatus(ui(R.string.import_failed, t.why()))
        } finally {
            importing = false
        }
    }

    /** Show [s] for 5 seconds, then clear it - unless a newer import has started meanwhile. */
    private fun finalStatus(s: UiText) {
        scope.launch(Dispatchers.Main) {
            status = s
            statusFinal = true
            clearJob?.cancel()
            clearJob = launch {
                delay(5000)
                status = null
            }
        }
    }

    /** [named], or for a comic archive with the wrong ending what it really is. */
    private fun realFormat(uri: Uri, named: BookFormat): BookFormat {
        if (named != BookFormat.CBZ && named != BookFormat.CBR && named != BookFormat.CB7) return named
        val real = runCatching { SafFile.open(context, uri).use { BookFormat.comicArchive(it.readHead(BookFormat.ARCHIVE_HEAD)) } }.getOrNull() ?: return named
        if (real != named) Log.i(TAG, "A ${real.label} named ${named.label}: opened as what it is")
        return real
    }

    private fun extract(uri: Uri, name: String, size: Long, format: BookFormat): ExtractedMeta {
        val m = ExtractedMeta()
        if (format == BookFormat.IMAGES) {
            // A folder of pictures: no single file to open.
            SafFolderImageArchive(context, uri).use { a -> comicMeta(a, m) }
            return m
        }
        SafFile.open(context, uri).use { f ->
            when (format) {
                BookFormat.EPUB -> {
                    runCatching { EpubMeta.read(f, m) }.onFailure { Log.w(TAG, "OPF parse failed: $name", it) }
                    muReflow(MuPdf.open(f, name), m)
                }
                BookFormat.FB2 -> {
                    runCatching { Fb2Meta.read(f, m) }.onFailure { Log.w(TAG, "FB2 parse failed: $name", it) }
                    muReflow(MuPdf.open(f, name), m)
                }
                BookFormat.TXT -> muReflow(MuPdf.openText(f), m, cover = false)
                BookFormat.MOBI, BookFormat.AZW, BookFormat.AZW3, BookFormat.HTML, BookFormat.MARKDOWN,
                BookFormat.DOCX, BookFormat.ODT, BookFormat.RTF -> {
                    // Same route as reading (MuPDF itself, or our converter -> cached EPUB).
                    val o = BookSource.open(context, uri, name, size, format, f)
                    Log.i(TAG, "Import '$name' (${format.label}) via ${o.how}")
                    try {
                        o.epub?.let { e -> runCatching { EpubMeta.read(e, m) }.onFailure { Log.w(TAG, "Converted OPF unreadable: $name", it) } }
                        muReflow(o.doc, m)
                    } finally {
                        o.epub?.close()
                    }
                }
                BookFormat.CBT -> TarImageArchive(f).use { a -> comicMeta(a, m) }
                BookFormat.IMAGE -> SingleImageArchive(f, name).use { a -> comicMeta(a, m) }
                BookFormat.IMAGES -> Unit
                BookFormat.PDF, BookFormat.XPS -> {
                    val doc = MuPdf.open(f, name)
                    try {
                        muInfo(doc, m)
                        m.pageCount = doc.countPages()
                        if (m.coverBytes == null) m.coverBitmap = MuPdf.renderCover(doc)
                    } finally {
                        doc.destroy()
                    }
                }
                BookFormat.CBZ -> ZipImageArchive(f).use { a ->
                    a.comicInfo()?.let { runCatching { ComicInfo.read(it, m) } }
                    m.pageCount = a.pages.size
                    m.coverBytes = a.pages.firstOrNull()?.let { a.read(it) }
                }
                BookFormat.CBR, BookFormat.CB7 -> {
                    val scan = ComicArchives.scan(f, format)
                    scan.comicInfo?.let { runCatching { ComicInfo.read(it, m) } }
                    m.pageCount = scan.pageCount
                    m.coverBytes = scan.firstPage
                }
            }
        }
        return m
    }

    private fun comicMeta(a: ImageArchive, m: ExtractedMeta) {
        a.comicInfo()?.let { runCatching { ComicInfo.read(it, m) } }
        m.pageCount = a.pages.size
        m.coverBytes = a.pages.firstOrNull()?.let { a.read(it) }
    }

    /** Lay the book out at a reference page size to count pages; title/author/cover fallbacks. */
    private fun muReflow(doc: Document, m: ExtractedMeta, cover: Boolean = true) {
        try {
            muInfo(doc, m)
            doc.layout(MuPdf.REF_PAGE_W_PT, MuPdf.REF_PAGE_H_PT, MuPdf.REF_FONT_PT)
            m.pageCount = doc.countPages()
            if (cover && m.coverBytes == null) m.coverBitmap = MuPdf.renderCover(doc)
        } finally {
            doc.destroy()
        }
    }

    private fun muInfo(doc: Document, m: ExtractedMeta) {
        if (m.title == null) m.title = MuPdf.meta(doc, Document.META_INFO_TITLE)
        if (m.authors.isEmpty()) MuPdf.meta(doc, Document.META_INFO_AUTHOR)?.let { m.authors += it }
        // PDF / XPS: the document's creation date ("D:1997...") is the best year the file has.
        if (m.year == null) MuPdf.meta(doc, Document.META_INFO_CREATIONDATE)?.let { d ->
            Regex("(1[5-9]|20)\\d\\d").find(d)?.value?.toIntOrNull()?.let { m.year = it }
        }
        if (m.genres.isEmpty()) {
            MuPdf.meta(doc, Document.META_INFO_SUBJECT)?.let { m.genres += it }
            MuPdf.meta(doc, Document.META_INFO_KEYWORDS)?.let { k -> m.genres += k.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() } }
        }
    }

    /** Cover thumbnail (max 480 px tall) cached as JPEG in app storage. */
    private fun saveCover(m: ExtractedMeta): String? {
        val src: Bitmap = m.coverBitmap ?: m.coverBytes?.let { bytes ->
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            // A book's cover picture is untrusted: absurd dimensions = no cover (not a crash).
            if (dev.thorreader.app.io.SafeImages.sampleFor(bounds.outWidth, bounds.outHeight, 480) == null) return null
            var sample = 1
            while (bounds.outHeight / (sample * 2) >= 480) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        m.coverBitmap = null
        var thumb: Bitmap? = null
        try {
            val scale = (480f / src.height).coerceAtMost(1f)
            val t = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), 480, true) else src
            thumb = t
            val dir = File(context.filesDir, "covers").apply { mkdirs() }
            val out = File(dir, UUID.randomUUID().toString() + ".jpg")
            try {
                out.outputStream().use { if (!t.compress(Bitmap.CompressFormat.JPEG, 85, it)) throw java.io.IOException("Cover not saved") }
            } catch (t: Throwable) {
                out.delete() // e.g. storage full: no half-written cover left behind
                throw t
            }
            return out.absolutePath
        } finally {
            // Free the pixels now rather than whenever the garbage collector gets to them.
            if (thumb != null && thumb !== src) thumb.recycle()
            src.recycle()
        }
    }

    /** The same file reached by any route (picked alone, or inside a picked folder): provider + document id. */
    private fun docKey(uri: Uri): String? = runCatching {
        uri.authority?.let { a -> DocumentsContract.getDocumentId(uri)?.let { "$a\u0000$it" } }
    }.getOrNull()

    private companion object {
        const val MIN_REFRESH_GAP_MS = 60_000L
    }

    /** In-progress status. Cancels any pending auto-clear from an earlier import. */
    private fun postStatus(s: UiText?) {
        scope.launch(Dispatchers.Main) {
            clearJob?.cancel()
            status = s
            statusFinal = false
        }
    }
}

/**
 * The importer's "already in the library?" check. A file counts as known by its uri, by its
 * provider + document id (the same file picked alone and inside a picked folder has two uris),
 * or - when neither matches, e.g. a file reached through another provider - by the same name and
 * the same size in bytes.
 */
class ImportIndex {
    private val uris = HashSet<String>()
    private val docs = HashSet<String>()
    private val nameSizes = HashSet<String>()

    private fun nameSize(name: String, size: Long) = if (size > 0) "$size\u0000${name.lowercase()}" else null

    fun add(uri: String, docKey: String?, name: String, size: Long) {
        uris += uri
        docKey?.let { docs += it }
        nameSize(name, size)?.let { nameSizes += it }
    }

    fun contains(uri: String, docKey: String?, name: String, size: Long): Boolean =
        uri in uris || (docKey != null && docKey in docs) || nameSize(name, size)?.let { it in nameSizes } == true
}

/**
 * Book fields from what the file itself says ([meta]) plus the file name, using the v0.2.0
 * rules: genres are clean short tags, long text is the description, writers then artists are the
 * authors. Fields edited by hand or said by the book's server are kept. Used on import and by the one-time re-scan.
 */
fun withFileMeta(b: Book, meta: ExtractedMeta, comicEntry: Opds.Entry? = null): Book {
    val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
    val comic = format?.comic == true
    fun mangaUnit(name: String) = dev.thorreader.app.engine.MangaUnits.fromFileName(name)
    // A picture folder has no extension: don't let "Vol. 2" lose its number to the "." rule.
    val parsed = FilenameParser.parse(if (format == BookFormat.IMAGES) "${b.fileName}.dir" else b.fileName, comic)
    val entry = comicEntry?.takeIf { format == BookFormat.CBZ || format == BookFormat.CBR }
    val seriesFromName = comic && format != BookFormat.IMAGE
    val genres = dev.thorreader.app.metadata.Genres.normalize(meta.genres, trusted = meta.trustedGenres)
    val description = meta.description?.takeIf { it.isNotBlank() } ?: dev.thorreader.app.metadata.Genres.descriptionFrom(meta.genres)
    val people = (meta.authors + meta.artists).distinct().joinToString(", ").ifEmpty { null }
    fun <T> keep(field: String, old: T, new: T): T = if (b.held(field)) old else new
    return b.copy(
        title = keep("title", b.title, meta.title ?: entry?.let { Opds.cleanTitle(it.title) } ?: parsed.title),
        author = keep("authors", b.author, people ?: if (entry != null) ServerInfo.clean(authors = entry.authors).authors else parsed.author),
        // Manga chapter / volume names the general parser misses ("Blue Period - c047"): the
        // manga recogniser fills in the series (so the series' reading direction applies too).
        series = keep("series", b.series, meta.series ?: if (seriesFromName) (parsed.series ?: mangaUnit(b.fileName)?.series) else null),
        // The number, wherever there is one: ComicInfo's Number / Volume, else the file name
        // ("Ch. 47", "Chapitre 47", "Tome 11"), else ComicInfo's title. A ComicInfo that names
        // the series but has no number no longer leaves it empty.
        seriesNumber = keep(
            "number", b.seriesNumber,
            when {
                meta.series != null -> meta.seriesNumber ?: numberFromNames(b.fileName, format, meta.title)
                seriesFromName || meta.isManga -> numberFromNames(b.fileName, format, meta.title)
                else -> null
            },
        ),
        genres = keep("genres", b.genres, dev.thorreader.app.metadata.Genres.join(genres)),
        description = keep("description", b.description, description),
        mangaRtl = meta.mangaRtl || b.mangaRtl,
        isManga = meta.isManga || b.isManga,
        publisher = keep("publisher", b.publisher, meta.publisher ?: b.publisher),
        year = keep("year", b.year, meta.year ?: parsed.year ?: b.year),
        isbn = meta.isbn ?: b.isbn,
    )
}

/**
 * A volume / chapter number from the file name (the file name parser, then the manga one), else
 * from [title] (ComicInfo's "Ch. 47 - A Dog"). Null when none has one.
 */
fun numberFromNames(fileName: String, format: BookFormat?, title: String?): Float? {
    val name = if (format == BookFormat.IMAGES) "$fileName.dir" else fileName
    fun unit(n: String) = dev.thorreader.app.engine.MangaUnits.fromFileName(n)?.let { it.chapter ?: it.volume }
    return (FilenameParser.parse(name, comic = true).number ?: unit(name)).takeUnless { yearInName(name, it) }
        ?: title?.let { t -> unit("$t.x")?.takeUnless { yearInName(t, it) } }
}

/** Words that make a number a chapter / volume ("Ch. 1989" is chapter 1989, not a year). */
private val UNIT_WORD = Regex("""(?<!\p{L})(?:chapitre|chapter|chap|ch|c|[ée]pisode|ep|#|v|vol|volume|tome|t|issue|no|n°)\.?\s*0*$""", RegexOption.IGNORE_CASE)

/**
 * Is [n] a year written in [name] ("Batman 1989.cbz", "Dune (1984)") rather than a number? A
 * whole number from 1900 to 2099 standing alone, not right after a chapter / volume word.
 */
fun yearInName(name: String, n: Float?): Boolean {
    if (n == null || n != n.toInt().toFloat() || n.toInt() !in 1900..2099) return false
    val y = n.toInt().toString()
    return Regex("""(?<![\d.])$y(?![\d]|\.\d)""").findAll(name).any { m ->
        !UNIT_WORD.containsMatchIn(name.substring(0, m.range.first).trimEnd(' ', '_', '-'))
    }
}

/** A library file or a file just found, for [matchMoved]. */
data class FileRef(val key: String, val name: String, val size: Long)

/**
 * A watched-folder refresh: books whose file left ([gone]) and files that appeared ([found]).
 * Which are the same file renamed or moved (gone key -> found key)? In order: same name and
 * size (moved to another subfolder), same name but another extension and same size, same name
 * (moved and changed), then same size alone (renamed) - each only when it is the one match on
 * both sides, so two lookalikes are never mixed up.
 */
fun matchMoved(gone: List<FileRef>, found: List<FileRef>): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    val used = HashSet<String>()
    fun stem(n: String) = n.substringBeforeLast('.').trim().lowercase()
    fun pass(rule: (FileRef, FileRef) -> Boolean) {
        for (g in gone) {
            if (g.key in out) continue
            val f = found.filter { it.key !in used && rule(g, it) }.singleOrNull() ?: continue
            if (gone.count { it.key !in out && rule(it, f) } != 1) continue
            out[g.key] = f.key
            used += f.key
        }
    }
    pass { g, f -> g.size > 0 && g.size == f.size && g.name.equals(f.name, ignoreCase = true) }
    pass { g, f -> g.size > 0 && g.size == f.size && stem(g.name) == stem(f.name) }
    pass { g, f -> g.name.equals(f.name, ignoreCase = true) }
    pass { g, f -> g.size >= MIN_RENAME_MATCH_BYTES && g.size == f.size }
    return out
}

/** Below this, two different files of the same size are too likely: no match by size alone. */
private const val MIN_RENAME_MATCH_BYTES = 64L * 1024

/**
 * A book with no series of its own, inside a folder ("Witch Hat Atelier/Chapitre 47.cbz"):
 * the folder is the series. Only when the file name gives a number (a chapter / volume file),
 * so a folder like "Comics" never becomes a series.
 */
fun withFolder(b: Book, folder: String?): Book {
    if (folder.isNullOrBlank() || !b.series.isNullOrBlank() || b.edited("series")) return b
    val format = runCatching { BookFormat.valueOf(b.format) }.getOrNull()
    if (format?.comic != true && !b.isManga) return b
    val number = b.seriesNumber ?: numberFromNames(b.fileName, format, null) ?: return b
    val series = folder.replace(Regex("""\s*[\(\[\{][^)\]\}]*[\)\]\}]"""), "").replace('_', ' ').trim().ifEmpty { return b }
    return b.copy(series = series, seriesNumber = if (b.edited("number")) b.seriesNumber else number)
}
