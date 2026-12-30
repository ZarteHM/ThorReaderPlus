package dev.thorreader.app.backup

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.room.withTransaction
import dev.thorreader.app.BuildConfig
import dev.thorreader.app.Settings
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.AppDatabase
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.data.ShelfRules
import dev.thorreader.app.data.SeriesDirection
import dev.thorreader.app.data.followingSeries
import dev.thorreader.app.data.join
import dev.thorreader.app.data.putBook
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.engine.BookTextStyle
import dev.thorreader.app.engine.LineSpacing
import dev.thorreader.app.engine.TextAlignment
import dev.thorreader.app.engine.TextFont
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.journal.JournalFile
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.FollowRules
import dev.thorreader.app.tracking.Service
import dev.thorreader.app.ui.MangaShelf
import dev.thorreader.app.ui.ShelfLogic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Where a backup's content lives in the app: gathered to be saved, staged in files/restore/ to be
 * put back at the next start, and kept there ([pending]) for what still waits for a file, a folder
 * or a sign-in. Nothing here runs on the main thread.
 */
class BackupStore(private val app: Context, private val db: AppDatabase) {
    private val dir = File(app.filesDir, "restore")
    private val staged = File(dir, "staged")
    private val decision = File(dir, "apply.json")
    private val pendingFile = File(dir, "pending.json")
    private val badPending = File(dir, "pending.json.bad")
    private val pendingImages = File(dir, "pending")

    private fun prefs(name: String): SharedPreferences = app.getSharedPreferences(name, Context.MODE_PRIVATE)

    /** Results of the last restore, for Settings → Backup. */
    private val own get() = prefs("backup")

    // ---- what waits ------------------------------------------------------------------------------

    private var cached: BackupData? = null

    /** Books without a file, folders without access and catalogs without a sign-in (or null). */
    @Synchronized
    fun pending(): BackupData? {
        cached?.let { return it }
        if (!pendingFile.isFile) return null
        return runCatching { BackupJson.read(pendingFile.readText()) }
            .onFailure { Log.w(TAG, "Backup: the waiting list couldn't be read", it) }.getOrNull()
            ?.also { cached = it }
    }

    @Synchronized
    private fun savePending(p: BackupData?) {
        cached = null
        if (p == null || p.books.isEmpty() && p.watchedFolders.isEmpty() && p.catalogs.isEmpty()) {
            pendingFile.delete()
            // (Those of a list that couldn't be read stay with it.)
            if (!badPending.exists()) pendingImages.deleteRecursively()
            return
        }
        dir.mkdirs()
        writeThenRename(pendingFile, BackupJson.write(p))
        cached = p
    }

    /** Read, change, write as one step: a book gone and one arriving at the same time never undo each other. */
    private val waitingLock = Mutex()

    /** What the reader answered in Settings. Returns what still waits. */
    suspend fun changePending(edit: (BackupData) -> BackupData): BackupData? = waitingLock.withLock {
        pending()?.let { savePending(edit(it)) }
        pending()
    }

    /**
     * [change] gives the shelf of [key] the name [to], or deletes it (null). If it did, the waiting books follow: one step
     * for [keepGone] and [adopt].
     */
    suspend fun changeShelf(key: String, to: String?, change: suspend () -> Boolean): Boolean = waitingLock.withLock {
        if (!change()) return@withLock false
        val p = pending() ?: return@withLock true
        val books = p.books.map { b -> b.copy(shelves = ShelfRules.renamed(b.shelves, key, to)) }
        // (The shelf itself is changed: that isn't undone by this.)
        if (books != p.books) runCatching { savePending(p.copy(books = books)) }.onFailure { Log.e(TAG, "Backup: the shelves of the waiting books couldn't follow", it) }
        true
    }

    /**
     * The books [ids] leave the library because their file is gone: what was read, marked or edited in them waits with the
     * books of a restore, and comes back with the file ([adopt]). To call before they are removed.
     */
    suspend fun keepGone(ids: Collection<Long>) = withContext(Dispatchers.IO) {
        waitingLock.withLock {
            val before = pending()
            // (Written over, all that waits in it would be lost: the books stay in the library for now.)
            if (before == null && pendingFile.isFile) throw IOException("The waiting list can't be read")
            val old = before?.books.orEmpty()
            val (data, images) = gather()
            // (What waits already comes last in it.)
            val gone = data.books.dropLast(old.size).filter { it.book.id in ids && worthKeeping(it) }
            if (gone.isEmpty()) return@withLock
            val stamp = System.currentTimeMillis()
            val kept = gone.mapIndexed { i, b ->
                b.copy(images = b.images.mapNotNull { (part, entry) ->
                    val from = images[entry]?.takeIf { it.isFile } ?: return@mapNotNull null
                    val to = "covers/g$stamp-$i-$part.jpg"
                    from.copyTo(File(pendingImages, to), overwrite = true)
                    part to to
                }.toMap())
            }
            savePending((before ?: BackupData(appVersion = data.appVersion, madeAt = data.madeAt, books = emptyList())).copy(
                // (What was just in the library is the most recent: it wins.)
                books = addWaiting(kept, old, Restore.KEEP_HERE),
            ))
            Log.i(TAG, "Backup: ${kept.size} books without a file wait for it")
        }
    }

    private fun writeThenRename(to: File, text: String) {
        val part = File(to.path + ".part")
        part.writeText(text)
        if (!part.renameTo(to)) throw IOException("Couldn't write ${to.name}")
    }

    // ---- gathering -------------------------------------------------------------------------------

    /** Something waits, but what can't be read: a backup made now goes without it. */
    val waitingUnreadable: Boolean get() = pendingFile.isFile && pending() == null

    /** Everything to save, and the pictures (entry name -> file). No book finds its file meanwhile: it would be in neither list. */
    suspend fun collect(): Pair<BackupData, Map<String, File>> = waitingLock.withLock { gather() }

    /** [collect], for who holds [waitingLock]. */
    private suspend fun gather(): Pair<BackupData, Map<String, File>> {
        val images = LinkedHashMap<String, File>()
        val main = prefs("thor_reader")
        val all = main.all
        val sync = prefs("progress_sync")
        val tracking = prefs("tracking")
        val watched = main.getStringSet("watched_folders", emptySet())!!
        val opds = prefs("opds")
        val rows = opds.all
        val downloaded = rows.filterKeys { it.startsWith("file_") }.values.toSet()
        val downloads = downloadsOf(rows, catalogPrints(rows))

        fun set(key: String) = main.getStringSet(key, emptySet())!!
        fun byId(key: String) = set(key).associate { it.substringBefore(':') to it.substringAfter(':') }
        val scrollBooks = set("scroll_books")
        val pageBooks = set("page_books")
        val chosen = set("mode_chosen")
        val split = byId("split_wide")
        val turn = byId("turn_style_book")
        val text = byId("text_style_book").mapValues { BookTextStyle.read(it.value) }
        val shoulder = set("shoulder_swap_off")
        val firstAlone = set("first_page_alone")
        val trim = set("trim_borders")
        val contrast = Settings.readContrast(set("contrast")).mapValues { it.value.name }

        fun work(key: String): BackupWork? {
            val name = tracking.getString("name_$key", null)
            val links = Service.entries.mapNotNull { s -> tracking.getString("link_${s.name}_$key", null)?.let { s.name to it } }.toMap()
            return if (name == null && links.isEmpty()) null else BackupWork(key, name, links, tracking.getInt("hc_pages_$key", 0))
        }

        val listen = prefs("listen")
        val custom = File(app.filesDir, "covers/custom").listFiles().orEmpty()
            .sortedBy { it.lastModified() }.groupBy { it.name.substringBefore('-') }

        val marks = db.marks().all().sortedWith(BookMark.ORDER).groupBy { it.bookId }
        val shelves = db.shelves().all().sortedBy { it.shelf.nameKey }
        val onShelves = HashMap<Long, MutableList<String>>()
        shelves.forEach { s -> s.books.forEach { onShelves.getOrPut(it) { ArrayList() } += s.shelf.name } }
        val books = db.books().all().mapIndexed { i, b ->
            val id = b.id.toString()
            val pictures = LinkedHashMap<String, String>()
            custom[id].orEmpty().forEach { f ->
                val part = f.name.split('-').getOrNull(1) ?: return@forEach
                pictures[part] = "covers/b$i-$part.jpg"
                images["covers/b$i-$part.jpg"] = f
            }
            // Other covers are read again from the book file; a text file has none of its own.
            if (b.format == BookFormat.TXT.name) b.coverPath?.let { path ->
                pictures["cover"] = "covers/b$i-cover.jpg"
                images["covers/b$i-cover.jpg"] = File(path)
            }
            val source = watched.firstOrNull { b.uri.startsWith("$it/document/") }
                ?: BackupBook.DOWNLOADS.takeIf { b.uri in downloaded }
            BackupBook(
                book = b,
                marks = marks[b.id].orEmpty(),
                folder = folderOf(b.uri),
                shelves = onShelves[b.id].orEmpty(),
                source = source,
                download = downloads[b.uri],
                movedAt = sync.getLong("moved_$id", 0),
                modeChosen = id in chosen,
                scroll = if (id in scrollBooks) true else if (id in pageBooks) false else null,
                splitWide = split[id],
                scrollZoom = main.getString("scroll_zoom_$id", null)?.toFloatOrNull(),
                turnStyle = turn[id],
                textFont = text[id]?.font?.takeIf { it != TextFont.OWN }?.name,
                lineSpacing = text[id]?.spacing?.takeIf { it != LineSpacing.OWN }?.name,
                textAlign = text[id]?.align?.takeIf { it != TextAlignment.OWN }?.name,
                shoulderOff = "book:$id" in shoulder,
                firstAlone = "book:$id" in firstAlone,
                trimBorders = "book:$id" in trim,
                contrast = contrast["book:$id"],
                work = work("b:$id"),
                listenPlace = listen.getString("place_$id", null),
                images = pictures,
            )
        }.toMutableList()

        val seriesImages = LinkedHashMap<String, String>()
        File(app.filesDir, "covers/series").listFiles().orEmpty().sortedBy { it.lastModified() }.forEach { f ->
            val bits = f.name.split('-')
            if (bits.size < 3) return@forEach
            val key = "${bits[0]}-${bits[1]}"
            seriesImages[key] = "covers/s-$key.jpg"
            images["covers/s-$key.jpg"] = f
        }

        val directions = db.books().seriesDirections().associate { it.seriesKey to it.rtl }
        val tracked = tracking.all.keys.filter { it.startsWith("name_m:") || it.startsWith("link_") }
            .mapNotNull { k -> k.indexOf("m:").takeIf { it >= 0 }?.let { k.substring(it) } }.distinct().mapNotNull(::work)
        val online = prefs("online_links").all.mapNotNull { (k, v) ->
            val o = runCatching { JSONObject(v as String) }.getOrNull() ?: return@mapNotNull null
            k to (o.optString("series") to o.optString("author"))
        }.toMap()

        val free = Catalogs.FREE.map { it.second }
        val catalogs = runCatching { JSONArray(opds.getString("catalogs", "[]")) }.getOrNull()?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val url = backupAddress(o.optString("url"), free) ?: return@mapNotNull null
                BackupCatalog(o.optString("id"), o.optString("name"), url)
            }
        }.orEmpty().toMutableList()

        // What an earlier restore still waits for is saved too: saving again loses nothing.
        val waiting = pending()
        var waitingFolders = emptySet<String>()
        waiting?.let { p ->
            p.books.forEachIndexed { i, b ->
                val renamed = b.images.mapValues { (part, entry) ->
                    "covers/p$i-$part.jpg".also { images[it] = File(pendingImages, entry) }
                }
                books += b.copy(images = renamed)
            }
            waitingFolders = p.watchedFolders
            catalogs += p.catalogs.filter { c -> catalogs.none { it.id == c.id } }
        }

        val data = BackupData(
            appVersion = BuildConfig.VERSION_NAME,
            madeAt = System.currentTimeMillis(),
            books = books,
            settings = BackupSettings.clean(mapOf("recap" to true) + all),
            seriesDirections = directions,
            shoulderOffSeries = shoulder.filterNot { it.startsWith("book:") }.toSet(),
            firstAloneSeries = firstAlone.filterNot { it.startsWith("book:") }.toSet(),
            trimSeries = trim.filterNot { it.startsWith("book:") }.toSet(),
            contrastSeries = contrast.filterKeys { !it.startsWith("book:") },
            seriesImages = seriesImages,
            tracked = tracked,
            onlineLinks = online,
            watchedFolders = watched + waitingFolders,
            removedUris = prefs("removed_books").getStringSet("uris", emptySet())!!.toSet(),
            catalogs = catalogs,
            syncByName = sync.getBoolean("by_name", false),
            syncSendInfo = sync.getBoolean("send_info", true),
            journal = JournalFile(app).read(),
            shelves = shelves.map { BackupShelf(it.shelf.name, it.shelf.createdAt, it.series.sorted()) },
            online = db.online().allChapters().groupBy { it.seriesId }.let { all -> db.online().all().map { FollowRules.forBackup(HeldSeries(it, all[it.id].orEmpty())) } },
        )
        return data to images
    }

    // ---- staging a restore -----------------------------------------------------------------------

    /** Read and check [file]; its content waits in files/restore/staged until [decide] or [discard]. */
    fun stage(file: File): BackupData {
        discard()
        staged.mkdirs()
        try {
            val data = BackupZip.read(file, staged)
            File(staged, "backup.json").writeText(BackupJson.write(data))
            return data
        } catch (e: Throwable) {
            discard()
            throw e
        }
    }

    fun discard() {
        decision.delete()
        staged.deleteRecursively()
    }

    /** The staged backup is to be applied at the next start. Written last, in one step. */
    fun decide(useBackup: Boolean) {
        writeThenRename(decision, JSONObject().put("useBackup", useBackup).put("tries", 0).toString())
    }

    /** Is there nothing here a restore could disagree with? */
    suspend fun isEmptyHere(): Boolean = db.books().all().isEmpty() &&
        prefs("thor_reader").getStringSet("watched_folders", emptySet())!!.isEmpty() &&
        runCatching { JSONArray(prefs("opds").getString("catalogs", "[]")).length() }.getOrDefault(0) == 0 &&
        db.online().count() == 0 && pending() == null

    // ---- applying at start -----------------------------------------------------------------------

    val restoreStaged: Boolean get() = staged.exists() || hasDecision

    val hasDecision: Boolean get() = decision.isFile

    /**
     * Put the staged backup back. Called at start, before anything reads the preferences. Every
     * step can be done again, so a restore cut short finishes at the next start.
     */
    suspend fun applyDecision() {
        if (!decision.isFile) {
            staged.deleteRecursively() // left by a restore never confirmed
            return
        }
        val o = runCatching { JSONObject(decision.readText()) }.getOrNull()
        val tries = o?.optInt("tries") ?: 2
        if (o == null || tries >= 2) {
            Log.w(TAG, "Backup: the restore didn't finish")
            own.edit().putBoolean("restore_failed", true).commit()
            discard()
            return
        }
        writeThenRename(decision, o.put("tries", tries + 1).toString())
        val data = BackupJson.read(File(staged, "backup.json").readText())
        val how = if (o.optBoolean("useBackup")) Restore.USE_BACKUP else Restore.KEEP_HERE
        waitingLock.withLock { apply(data, how) }
        own.edit().remove("restore_failed").putLong("restored_made_at", data.madeAt)
            .putInt("restored_total", data.books.size).commit()
        discard()
        Log.i(TAG, "Backup: restored ${data.books.size} books' data (${how.name}), ${pending()?.books?.size ?: 0} wait for their file")
    }

    private suspend fun apply(data: BackupData, how: Restore) {
        val use = how == Restore.USE_BACKUP
        applySettings(data, use)
        applyLinks(data, use)
        // Both journals together, whoever wins.
        JournalFile(app).let { it.write(it.read().merge(data.journal)) }

        // Pictures of what will wait move out of the staging folder first.
        pendingImages.mkdirs()
        val here = db.books().all().map { HereBook(it, folderOf(it.uri)) }
        val before = pending()
        if (before == null && pendingFile.isFile) {
            Log.w(TAG, "Backup: the waiting list can't be read; set aside as ${badPending.name}")
            badPending.delete()
            if (!pendingFile.renameTo(badPending)) throw IOException("Couldn't set the waiting list aside")
        }
        val waitingBefore = before?.books.orEmpty()
        val found = matchBackup(data.books, here)
        val byId = here.associate { it.book.id to it.book }

        val marks = db.marks().all().groupBy { it.bookId }

        db.withTransaction {
            data.seriesDirections.forEach { (key, rtl) ->
                if (use || db.books().seriesRtl(key) == null) db.books().setSeriesDirection(SeriesDirection(key, rtl))
            }
            // Before the backup's shelves are added: only those from here follow a series that takes the backup's name. (Not one the
            // backup has as well: then its book goes, and stays on its shelves by itself.)
            val known = MangaShelf.mangaSeriesIn(here.map { it.book })
            val apart = apartFromSeries(found.values.associateWith { ShelfLogic.seriesOf(byId.getValue(it), known) }, data)
            val change = db.followingSeries(apart) {
                found.forEach { (i, id) -> db.books().update(mergeBook(byId.getValue(id), marks[id] != null, data.books[i], how)) }
            }
            apart.forEach { (id, from) ->
                if (change != null && change.after[id] != from) db.shelves().shelvesWith(from).forEach { db.shelves().addBook(it, id) }
            }
            // Shelves are put together, whoever wins: nothing leaves them.
            val now = System.currentTimeMillis()
            val shelves = db.shelves()
            restoreShelves(shelves.shelves(), data.shelves, use, now).forEach { if (it.id == 0L) shelves.insert(it) else shelves.update(it) }
            data.shelves.forEach { s -> seriesKey(s.name)?.let { shelves.idOf(it) }?.let { id -> s.series.forEach { shelves.addSeries(id, it) } } }
            found.forEach { (i, id) ->
                shelves.putBook(id, data.books[i].shelves, now)
                MarkRules.restore(marks[id].orEmpty(), data.books[i].marks, id, use).let { r ->
                    r.gone.forEach { db.marks().delete(it) }
                    r.put.forEach { db.marks().put(it) }
                }
            }
        }
        restoreOnline(data.online, use)
        found.forEach { (i, id) -> applyExtras(byId.getValue(id), marks[id] != null, data.books[i], how, staged) }

        val stamp = System.currentTimeMillis()
        val unmatched = data.books.indices.filter { it !in found }.map { i ->
            val b = data.books[i]
            b.copy(images = b.images.mapNotNull { (part, entry) ->
                val from = File(staged, entry)
                val to = "covers/w$stamp-$i-$part.jpg"
                if (!from.isFile) return@mapNotNull null
                from.copyTo(File(pendingImages, to), overwrite = true)
                part to to
            }.toMap())
        }

        val held = app.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
        val main = prefs("thor_reader")
        val watched = main.getStringSet("watched_folders", emptySet())!!.toSet()
        val regained = data.watchedFolders.filter { it in held }.toSet()
        main.edit().putStringSet("watched_folders", watched + regained).commit()

        savePending(
            BackupData(
                appVersion = data.appVersion,
                madeAt = data.madeAt,
                books = addWaiting(waitingBefore, unmatched, how),
                watchedFolders = before?.watchedFolders.orEmpty() + (data.watchedFolders - regained - watched),
                catalogs = applyCatalogs(data.catalogs) +
                    before?.catalogs.orEmpty().filter { old -> data.catalogs.none { it.id == old.id } },
            ),
        )

        restoreDownloads(data.books, found)
        val removed = prefs("removed_books")
        val restoredUris = found.values.map { byId.getValue(it).uri }.toSet()
        val set = removed.getStringSet("uris", emptySet())!!.toSet() + data.removedUris
        removed.edit().putStringSet("uris", set - restoredUris - here.map { it.book.uri }.toSet()).commit()
    }

    /**
     * The series read from their catalog, put together with those here. One whose catalog isn't set up is there all the same, and
     * waits for it ([dev.thorreader.app.opds.FollowStore.catalogAdded]). Each by itself: one that can't be written is left out, not the others.
     */
    private suspend fun restoreOnline(series: List<HeldSeries>, use: Boolean) {
        if (series.isEmpty()) return
        val free = Catalogs.FREE.map { it.second }
        val saved = runCatching { JSONArray(prefs("opds").getString("catalogs", "[]")) }.getOrDefault(JSONArray())
        val catalogs = (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.associate { it.optString("id") to backupAddress(it.optString("url"), free) }
        for (s in series) {
            runCatching { db.withTransaction { db.online().join(FollowRules.restored(s, catalogs), use) } }
                .onFailure { Log.w(TAG, "Backup: a series read online couldn't be put back", it) }
        }
    }

    private fun applySettings(data: BackupData, use: Boolean) {
        val main = prefs("thor_reader")
        val edit = main.edit()
        data.settings.forEach { (key, v) ->
            // Hidden names are put together, whoever wins.
            if (v is Set<*>) {
                edit.putStringSet(key, main.getStringSet(key, emptySet())!! + v.filterIsInstance<String>())
            } else if (use) {
                when {
                    BackupSettings.isFloat(key) -> edit.putFloat(key, (v as Number).toFloat())
                    v is Boolean -> edit.putBoolean(key, v)
                    v is Number -> edit.putInt(key, v.toInt())
                    v is String -> edit.putString(key, v)
                }
            }
        }
        edit.putStringSet("shoulder_swap_off", main.getStringSet("shoulder_swap_off", emptySet())!! + data.shoulderOffSeries)
        edit.putStringSet("first_page_alone", main.getStringSet("first_page_alone", emptySet())!! + data.firstAloneSeries)
        edit.putStringSet("trim_borders", main.getStringSet("trim_borders", emptySet())!! + data.trimSeries)
        edit.putStringSet("contrast", addContrast(main.getStringSet("contrast", emptySet())!!, data.contrastSeries, use))
        edit.commit()
        val sync = prefs("progress_sync")
        if (use) {
            val s = sync.edit()
            data.syncByName?.let { s.putBoolean("by_name", it) }
            data.syncSendInfo?.let { s.putBoolean("send_info", it) }
            s.commit()
        }
    }

    private fun applyLinks(data: BackupData, use: Boolean) {
        val online = prefs("online_links")
        val o = online.edit()
        data.onlineLinks.forEach { (k, v) ->
            if (use || !online.contains(k)) o.putString(k, JSONObject().put("series", v.first).put("author", v.second).toString())
        }
        o.commit()
        data.tracked.forEach { applyWork(it, it.key, use) }
        val custom = File(app.filesDir, "covers/series").apply { mkdirs() }
        data.seriesImages.forEach { (key, entry) ->
            val from = File(staged, entry)
            if (!from.isFile || !Regex("[0-9a-f]{16}-(front|spine|back)").matches(key)) return@forEach
            val old = custom.listFiles().orEmpty().filter { it.name.startsWith("$key-") }
            if (old.isNotEmpty() && !use) return@forEach
            from.copyTo(File(custom, "$key-${System.currentTimeMillis()}.jpg"), overwrite = true)
            old.forEach { it.delete() }
        }
    }

    private fun applyWork(w: BackupWork, key: String, use: Boolean) {
        val tracking = prefs("tracking")
        val e = tracking.edit()
        w.name?.let { if (use || !tracking.contains("name_$key")) e.putString("name_$key", it) }
        w.links.forEach { (service, link) ->
            if (Service.entries.any { it.name == service } && (use || !tracking.contains("link_${service}_$key"))) {
                e.putString("link_${service}_$key", link)
            }
        }
        if (w.hardcoverPages > 0 && (use || !tracking.contains("hc_pages_$key"))) e.putInt("hc_pages_$key", w.hardcoverPages)
        e.commit()
    }

    private fun catalogPrints(rows: Map<String, *>): Map<String, String> {
        val saved = runCatching { JSONArray(rows["catalogs"] as? String ?: "[]") }.getOrDefault(JSONArray())
        return (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }.associate {
            it.optString("id") to Catalogs.catalogPrint(it.optString("url"), it.optString("user"))
        }
    }

    private suspend fun restoreDownloads(books: List<BackupBook>, found: Map<Int, Long>) {
        if (found.keys.none { books[it].download != null }) return
        val here = db.books().all()
        val series = db.online().all()
        val chapters = db.online().allChapters()
        val opds = prefs("opds")
        val rows = opds.all
        val unique = uniqueDownloads(books)
        fun changes(all: Map<String, *>) = downloadRows(unique, found, here, catalogPrints(all), all, series, chapters)
        val ready = changes(rows)
        synchronized(opds) {
            // Catalogs.remember and cameBack can run while waiting files are being adopted.
            val current = if (opds.getString("catalogs", null) == rows["catalogs"]) ready else changes(opds.all)
            val edit = opds.edit()
            current.forEach { (key, value) ->
                if (!opds.contains(key) && !opds.contains("$key:metadata")) edit.putString(key, value)
            }
            edit.commit()
        }
    }

    /** Free catalogs are added back; the others wait for the end of their address and sign-in. */
    private fun applyCatalogs(catalogs: List<BackupCatalog>): List<BackupCatalog> {
        val opds = prefs("opds")
        val saved = runCatching { JSONArray(opds.getString("catalogs", "[]")) }.getOrDefault(JSONArray())
        val entries = (0 until saved.length()).mapNotNull { saved.optJSONObject(it) }
        val free = Catalogs.FREE.map { it.second }
        val waiting = ArrayList<BackupCatalog>()
        catalogs.forEach { c ->
            val here = entries.any {
                it.optString("id") == c.id || backupAddress(it.optString("url"), free) == c.url
            }
            when {
                here -> Unit
                c.url in free -> saved.put(JSONObject().put("id", c.id).put("name", c.name).put("url", c.url).put("user", "").put("pw", ""))
                backupAddress(c.url, free) == c.url -> waiting += c
            }
        }
        opds.edit().putString("catalogs", saved.toString()).commit()
        return waiting
    }

    /** What isn't in the books table: per-book choices, links and pictures of [book]. [marked]: it had marks here. */
    private fun applyExtras(book: Book, marked: Boolean, b: BackupBook, how: Restore, imagesDir: File) {
        val id = book.id.toString()
        val main = prefs("thor_reader")
        fun set(key: String) = main.getStringSet(key, emptySet())!!.toSet()
        val e = main.edit()
        // Over what is chosen here only when the backup wins.
        val use = how != Restore.KEEP_HERE
        if (b.modeChosen) e.putStringSet("mode_chosen", set("mode_chosen") + id)
        val scroll = set("scroll_books")
        val pages = set("page_books")
        if (b.scroll != null && (use || id !in scroll && id !in pages)) {
            e.putStringSet("scroll_books", if (b.scroll) scroll + id else scroll - id)
            e.putStringSet("page_books", if (b.scroll) pages - id else pages + id)
        }
        fun choice(key: String, value: String?) {
            val old = set(key)
            if (value == null || !use && old.any { it.startsWith("$id:") }) return
            e.putStringSet(key, old.filterNot { it.startsWith("$id:") }.toSet() + "$id:$value")
        }
        choice("split_wide", b.splitWide)
        if (b.scrollZoom != null && (use || !main.contains("scroll_zoom_$id"))) {
            e.putString("scroll_zoom_$id", b.scrollZoom.toString())
        }
        choice("turn_style_book", b.turnStyle)
        choice("text_style_book", BookTextStyle.of(b.textFont, b.lineSpacing, b.textAlign).takeIf { !it.isOwn }?.save())
        if (b.shoulderOff && seriesKey(book.series ?: b.book.series) == null) {
            e.putStringSet("shoulder_swap_off", set("shoulder_swap_off") + "book:$id")
        }
        if (b.firstAlone && seriesKey(book.series ?: b.book.series) == null) {
            e.putStringSet("first_page_alone", set("first_page_alone") + "book:$id")
        }
        if (seriesKey(book.series ?: b.book.series) == null) {
            if (b.trimBorders) e.putStringSet("trim_borders", set("trim_borders") + "book:$id")
            b.contrast?.let { e.putStringSet("contrast", addContrast(set("contrast"), mapOf("book:$id" to it), use)) }
        }
        e.commit()

        val sync = prefs("progress_sync")
        if (b.movedAt > 0 && takesReading(book, marked, b, how)) sync.edit().putLong("moved_$id", b.movedAt).commit()
        b.work?.let { applyWork(it, "b:$id", use) }
        // (With the place in the text: one without the other would start in the wrong place.)
        if (b.listenPlace != null && takesReading(book, marked, b, how)) prefs("listen").edit().putString("place_$id", b.listenPlace).commit()

        val custom = File(app.filesDir, "covers/custom").apply { mkdirs() }
        b.images.forEach { (part, entry) ->
            val from = File(imagesDir, entry)
            if (part !in listOf("front", "spine", "back") || !from.isFile) return@forEach
            val old = custom.listFiles().orEmpty().filter { it.name.startsWith("$id-$part-") }
            if (old.isNotEmpty() && !use) return@forEach
            val to = File(custom, "$id-$part-${System.currentTimeMillis()}.jpg")
            from.copyTo(to, overwrite = true)
            old.filter { it != to }.forEach { it.delete() }
        }
    }

    // ---- books arriving later --------------------------------------------------------------------

    /**
     * Give the books [ids] (all, by default) what a waiting backup book knows about them. Returns
     * the ids that got their details back and need no online lookup.
     */
    suspend fun adopt(ids: Collection<Long>? = null): Set<Long> = waitingLock.withLock { giveBack(ids) }

    private suspend fun giveBack(ids: Collection<Long>?): Set<Long> {
        val waiting = pending() ?: return emptySet()
        if (waiting.books.isEmpty()) return emptySet()
        val wanted = ids?.toHashSet()
        val all = db.books().all()
        val books = all.filter { wanted == null || it.id in wanted }
        // A book already here (not just added) keeps what was done with it since the restore.
        val how = if (wanted != null) Restore.NEW_FILE else Restore.KEEP_HERE
        val found = matchBackup(waiting.books, books.map { HereBook(it, folderOf(it.uri)) })
        if (found.isEmpty()) return emptySet()
        val byId = books.associateBy { it.id }
        val done = HashSet<Long>()
        val joined = HashSet<Long>()
        val marks = db.withTransaction {
            // (Read here: one set meanwhile isn't missed.)
            val marks = found.values.associateWith { db.marks().of(it) }
            val merges = found.map { (i, id) ->
                var merged = mergeBook(byId.getValue(id), marks.getValue(id).isNotEmpty(), waiting.books[i], how)
                val cover = waiting.books[i].images["cover"]?.let { File(pendingImages, it) }
                if (cover?.isFile == true && merged.coverPath == null) {
                    val to = File(File(app.filesDir, "covers").apply { mkdirs() }, "restored-$id.jpg")
                    cover.copyTo(to, overwrite = true)
                    merged = merged.copy(coverPath = to.path)
                }
                merged
            }
            // (They have just come, under the name their file gives: a series read online, or on a shelf, that has this name keeps it.)
            val known = MangaShelf.mangaSeriesIn(all)
            val came = merges.mapNotNull { b -> ShelfLogic.seriesOf(byId.getValue(b.id), known)?.let { b.id to it } }.toMap()
            db.followingSeries(came) { merges.forEach { db.books().update(it) } }
            found.forEach { (i, id) ->
                val from = came[id] ?: return@forEach
                val to = merges.first { it.id == id }.let { ShelfLogic.seriesOf(it, known) }
                if (wanted == null || to == from || waiting.books[i].book.rtlOverride != null) return@forEach
                val own = byId.getValue(id).rtlOverride
                val rtl = ShelfLogic.directionOf(own, db.books().seriesRtl(from), to?.let { db.books().seriesRtl(it) })
                if (rtl != own) db.books().setRtlOverride(id, rtl)
            }
            found.forEach { (i, id) ->
                db.shelves().putBook(id, waiting.books[i].shelves, System.currentTimeMillis())
                MarkRules.restore(marks.getValue(id), waiting.books[i].marks, id, use = false).let { r ->
                    joined += r.gone
                    r.gone.forEach { db.marks().delete(it) }
                    r.put.forEach { db.marks().put(it) }
                }
            }
            merges.forEach { if (it.lookupState !in listOf(null, "pending", "retry")) done += it.id }
            marks
        }
        found.forEach { (i, id) -> applyExtras(byId.getValue(id), marks.getValue(id).isNotEmpty(), waiting.books[i], how, pendingImages) }
        restoreDownloads(waiting.books, found)
        savePending(waiting.copy(books = waiting.books.filterIndexed { i, _ -> i !in found }))
        withContext(Dispatchers.Main) { ThorApp.instance.session?.takeIf { it.book.id in found.values }?.loadMarks(joined) }
        Log.i(TAG, "Backup: ${found.size} waiting books got their place back")
        return done
    }
}

/** The name of the folder a picked document is in ("primary:Books/Manga/x.cbz" -> "Manga"), if it shows. */
internal fun folderOf(uri: String): String? = runCatching {
    val u = Uri.parse(uri)
    val doc = DocumentsContract.getDocumentId(u)
    doc.substringAfter(':').split('/').dropLast(1).lastOrNull()
}.getOrNull()
