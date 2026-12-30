package dev.thorreader.app.backup

import dev.thorreader.app.Settings
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.MarkRules
import dev.thorreader.app.data.ShelfRules
import dev.thorreader.app.data.UserShelf
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.ui.ShelfLogic

/** A library book and the name of the folder its file is in. */
data class HereBook(val book: Book, val folder: String? = null)

/**
 * Which book of the backup is which book here: backup index -> book id. Each rule links two books
 * only when each is the other's single answer; the file name alone is never enough ("Chapter
 * 1.cbz" is in ten series, and a wrong position is worse than none).
 */
fun matchBackup(backup: List<BackupBook>, here: List<HereBook>): Map<Int, Long> {
    val out = LinkedHashMap<Int, Long>()
    val used = HashSet<Long>()
    fun stem(n: String) = n.substringBeforeLast('.').trim().lowercase()
    fun pass(key: (name: String, size: Long, folder: String?) -> Any?) {
        val wanted = backup.indices.filter { it !in out }
            .groupBy { i -> backup[i].let { key(it.book.fileName, it.book.sizeBytes, it.folder) } }
        val free = here.filter { it.book.id !in used }
            .groupBy { key(it.book.fileName, it.book.sizeBytes, it.folder) }
        wanted.forEach { (k, indices) ->
            if (k == null || indices.size != 1) return@forEach
            val found = free[k]?.singleOrNull() ?: return@forEach
            out[indices[0]] = found.book.id
            used += found.book.id
        }
    }
    pass { name, size, _ -> if (size > 0) listOf(name.lowercase(), size) else null }
    pass { name, size, _ -> if (size > 0) listOf(stem(name), size) else null }
    pass { name, _, folder -> folder?.let { listOf(it.lowercase(), name.lowercase()) } }
    pass { _, size, _ -> size.takeIf { it >= 64L * 1024 } }
    return out
}

/** Who wins where both sides have something. */
enum class Restore {
    /** A file that just arrived: nothing here is the user's yet, so the backup gives everything. */
    NEW_FILE,

    /** "Keep what's here, add the rest". */
    KEEP_HERE,

    /** "Use the backup". */
    USE_BACKUP,
}

/** Has this book been opened or finished, or has it a mark ([marked])? */
fun Book.wasRead(marked: Boolean): Boolean = lastOpenedAt > 0 || completedAt != null || marked

/** A book whose file is gone: is there anything to give back if it returns? */
fun worthKeeping(b: BackupBook): Boolean = b.book.wasRead(b.marks.isNotEmpty()) || !b.book.editedFields.isNullOrBlank() ||
    b.shelves.isNotEmpty() || b.images.keys.any { it != "cover" }

/**
 * Of the books [here] (id -> their series), found in [backup], those that are only in a series there under another name: the backup has that series
 * too, so it isn't called otherwise. It keeps its name, its shelves and what is read of it online.
 */
fun apartFromSeries(here: Map<Long, String?>, backup: BackupData): Map<Long, String> {
    val kept = backup.shelves.flatMapTo(HashSet()) { it.series }
    backup.online.mapTo(kept) { it.series.seriesKey }
    backup.books.mapNotNullTo(kept) { ShelfLogic.seriesOf(it.book, emptySet()) }
    return buildMap { here.forEach { (id, key) -> if (key != null && key in kept) put(id, key) } }
}

/** Does the backup's reading place replace the one [here]? [hereMarked]: that book has marks. */
fun takesReading(here: Book, hereMarked: Boolean, backup: BackupBook, how: Restore): Boolean =
    backup.book.wasRead(backup.marks.isNotEmpty()) && (how != Restore.KEEP_HERE || !here.wasRead(hereMarked))

/** Do the backup's book details replace the ones [here]? */
fun takesInfo(here: Book, backup: Book, how: Restore): Boolean = when (how) {
    Restore.KEEP_HERE -> here.editedFields.isNullOrBlank() &&
        (!backup.editedFields.isNullOrBlank() || !backup.serverFields.isNullOrBlank() && here.serverFields.isNullOrBlank())
    else -> true
}

/**
 * [here] with what the backup knows. The file (uri, name, size, format, cover) stays the one
 * found here, and something the backup doesn't have never erases something here. Its marks are put together
 * apart: [dev.thorreader.app.data.MarkRules.restore].
 */
fun mergeBook(here: Book, hereMarked: Boolean, from: BackupBook, how: Restore): Book {
    val backup = from.book
    var b = here
    if (takesReading(here, hereMarked, from, how)) {
        b = b.copy(
            posChapter = backup.posChapter,
            posFraction = backup.posFraction,
            progress = backup.progress,
            lastOpenedAt = backup.lastOpenedAt,
            completedAt = backup.completedAt ?: here.completedAt,
            // (Finished here, really: it stays so.)
            fromOnline = when {
                here.completed && !here.fromOnline -> false
                backup.completed -> backup.fromOnline
                else -> here.fromOnline
            },
            lastPage = backup.lastPage,
            layoutPages = backup.layoutPages,
        )
    }
    if (takesInfo(here, backup, how)) {
        val edited = (here.editedFields.fields() + backup.editedFields.fields()).distinct()
        // What the server says here stays, unless the backup's was typed by hand, or came from the server too (then as [how] says).
        val server = here.serverFields.fields().filter { it !in ServerRules.FIELDS }.toMutableList()
        fun <T : Any> take(field: String, mine: T?, theirs: T?): T? {
            if (mine == null && theirs == null) return null
            val keep = theirs == null || mine != null && here.fromServer(field) && !backup.edited(field) && (how == Restore.KEEP_HERE || !backup.fromServer(field))
            if (field in (if (keep) here else backup).serverFields.fields()) server += field
            return if (keep) mine else theirs
        }
        val series = take("series", here.series, backup.series)
        // (A number says nothing in another series than its own.)
        fun Book.numberIn(): Float? = seriesNumber.takeIf { this.series.isNullOrBlank() || seriesKey(this.series) == seriesKey(series) }
        b = b.copy(
            title = take("title", here.title, backup.title.ifBlank { null }) ?: here.title,
            author = take("authors", here.author, backup.author),
            series = series,
            seriesNumber = take("number", here.numberIn(), backup.numberIn()),
            genres = take("genres", here.genres, backup.genres),
            description = take("description", here.description, backup.description),
            rating = take("rating", here.rating, backup.rating),
            isManga = backup.isManga || here.isManga,
            mangaRtl = backup.mangaRtl || here.mangaRtl,
            country = backup.country ?: here.country,
            publisher = take("publisher", here.publisher, backup.publisher),
            year = take("year", here.year, backup.year),
            isbn = backup.isbn ?: here.isbn,
            storyArc = backup.storyArc ?: here.storyArc,
            typeOverride = backup.typeOverride ?: here.typeOverride,
            editedFields = edited.joinToString(",").ifEmpty { null },
            serverFields = ServerRules.join(server),
            // Already looked up in the backup: not looked up again.
            lookupState = backup.lookupState ?: here.lookupState,
            needsReview = if (backup.lookupState != null) backup.needsReview else here.needsReview,
            lookupAt = if (backup.lookupState != null) backup.lookupAt else here.lookupAt,
        )
    }
    b = if (how == Restore.KEEP_HERE) {
        b.copy(
            mode = here.mode ?: backup.mode,
            rtlOverride = here.rtlOverride ?: backup.rtlOverride,
            fontTop = here.fontTop ?: backup.fontTop,
            fontBottom = here.fontBottom ?: backup.fontBottom,
            sameFont = here.sameFont ?: backup.sameFont,
            marginLevel = here.marginLevel ?: backup.marginLevel,
        )
    } else {
        b.copy(
            mode = backup.mode ?: here.mode,
            rtlOverride = backup.rtlOverride ?: here.rtlOverride,
            fontTop = backup.fontTop ?: here.fontTop,
            fontBottom = backup.fontBottom ?: here.fontBottom,
            sameFont = backup.sameFont ?: here.sameFont,
            marginLevel = backup.marginLevel ?: here.marginLevel,
        )
    }
    // The date it joined the library is the first one, so "Recently added" keeps its order.
    return b.copy(addedAt = if (how != Restore.KEEP_HERE && backup.addedAt > 0) backup.addedAt else here.addedAt)
}

/**
 * Two entries of the same file waiting for it, as one: [here] and what [from] knows, by the rules of a restore. Pictures are
 * never lost: those only one side has are kept.
 */
fun mergeWaiting(here: BackupBook, from: BackupBook, how: Restore): BackupBook {
    val use = how != Restore.KEEP_HERE
    fun <T> pick(mine: T?, theirs: T?): T? = if (use) theirs ?: mine else mine ?: theirs
    val reading = if (takesReading(here.book, here.marks.isNotEmpty(), from, how)) from else here
    val text = pick(here.takeIf { it.hasTextStyle }, from.takeIf { it.hasTextStyle })
    val work = if (here.work == null || from.work == null) here.work ?: from.work else {
        val (over, under) = if (use) from.work to here.work else here.work to from.work
        BackupWork(over.key, over.name ?: under.name, under.links + over.links, if (over.hardcoverPages > 0) over.hardcoverPages else under.hardcoverPages)
    }
    return here.copy(
        book = mergeBook(here.book, here.marks.isNotEmpty(), from, how),
        marks = MarkRules.restore(here.marks.map { it.copy(id = 0) }, from.marks, here.book.id, use).all,
        shelves = ShelfRules.union(here.shelves, from.shelves, use),
        source = here.source ?: from.source,
        download = listOfNotNull(here.download, from.download).distinct().singleOrNull(),
        movedAt = reading.movedAt,
        listenPlace = reading.listenPlace,
        modeChosen = here.modeChosen || from.modeChosen,
        scroll = pick(here.scroll, from.scroll),
        scrollZoom = pick(here.scrollZoom, from.scrollZoom),
        splitWide = pick(here.splitWide, from.splitWide),
        turnStyle = pick(here.turnStyle, from.turnStyle),
        textFont = text?.textFont,
        lineSpacing = text?.lineSpacing,
        textAlign = text?.textAlign,
        shoulderOff = here.shoulderOff || from.shoulderOff,
        firstAlone = here.firstAlone || from.firstAlone,
        trimBorders = here.trimBorders || from.trimBorders,
        contrast = pick(here.contrast, from.contrast),
        work = work,
        images = if (use) here.images + from.images else from.images + here.images,
    )
}

private val BackupBook.hasTextStyle get() = textFont != null || lineSpacing != null || textAlign != null

/** The same file, in two lists of what waits? */
fun sameFile(a: BackupBook, b: BackupBook): Boolean =
    a.book.fileName == b.book.fileName && a.book.sizeBytes == b.book.sizeBytes && a.folder == b.folder

/** What waits already ([here]) and what comes to wait ([more]), each file once; [how]: [more] against [here]. */
fun addWaiting(here: List<BackupBook>, more: List<BackupBook>, how: Restore): List<BackupBook> {
    val out = here.toMutableList()
    for (b in more) {
        val i = out.indexOfFirst { sameFile(it, b) }
        if (i < 0) out += b else out[i] = mergeWaiting(out[i], b, how)
    }
    return out
}

/**
 * The rows a restore writes so that every shelf of the [backup] is there: new ones (id 0) and changed ones. None is ever
 * removed. A shelf on both sides is one: the older date, and the backup's spelling if it wins ([use]).
 */
fun restoreShelves(here: List<UserShelf>, backup: List<BackupShelf>, use: Boolean, now: Long): List<UserShelf> {
    val all = here.associateByTo(LinkedHashMap()) { it.nameKey }
    for (b in backup) {
        val key = seriesKey(b.name) ?: continue
        val since = b.createdAt.takeIf { it > 0 }
        val mine = all[key]
        all[key] = if (mine == null) UserShelf(name = b.name, nameKey = key, createdAt = since ?: now)
        else mine.copy(name = if (use) b.name else mine.name, createdAt = minOf(mine.createdAt, since ?: mine.createdAt))
    }
    return all.values.filter { it !in here }
}

private fun String?.fields() = this?.split(',')?.filter { it.isNotBlank() }.orEmpty()

/** The "Contrast" of a backup ([from]: key -> level) put with those [here] ("level|key"): over them only when it wins ([use]). */
fun addContrast(here: Set<String>, from: Map<String, String>, use: Boolean): Set<String> {
    val mine = Settings.readContrast(here)
    val theirs = Settings.readContrast(from.map { (key, level) -> "$level|$key" }.toSet())
    return Settings.writeContrast(if (use) mine + theirs else theirs + mine)
}
