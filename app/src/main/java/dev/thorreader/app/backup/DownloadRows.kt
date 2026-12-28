package dev.thorreader.app.backup

import dev.thorreader.app.data.Book
import dev.thorreader.app.data.OnlineChapter
import dev.thorreader.app.data.OnlineSeries
import dev.thorreader.app.opds.FollowRules

/** Only a one-to-one link can be used again. The old_ rows wait for Catalogs.cameBack. */
internal fun downloadsOf(prefs: Map<String, *>, catalogs: Map<String, String>): Map<String, BackupDownload> {
    val rows = HashMap<String, MutableSet<BackupDownload?>>()
    val owners = HashMap<Pair<String, String>, String>()
    for ((key, uri) in prefs) {
        if (uri !is String || !key.startsWith("file_") && !key.startsWith("old_")) continue
        val rest = key.substringAfter('_')
        val id = rest.substringBefore('_')
        val print = if (key.startsWith("file_")) catalogs[id] else prefs["gone_$id"] as? String
        val entry = rest.substringAfter('_', "").removeSuffix(":metadata")
        val link = BackupDownload.of(id, entry, print.orEmpty())
        rows.getOrPut(uri) { HashSet() } += link
        if (link != null) {
            val other = owners.put(link.print to entry, uri)
            if (other != null && other != uri) {
                rows.getValue(other).add(null)
                rows.getValue(uri).add(null)
            }
        }
    }
    return rows.mapNotNull { (uri, links) -> links.singleOrNull()?.let { uri to it } }.toMap()
}

/** Discard clashes before some books are put aside to wait for their files. */
internal fun uniqueDownloads(books: List<BackupBook>): List<BackupBook> {
    if (books.none { it.download != null }) return books
    val owners = books.mapNotNull { it.download }.groupingBy { it.print to it.entry }.eachCount()
    val files = books.groupingBy { it.book.fileName.lowercase() to it.book.sizeBytes }.eachCount()
    return books.map { b ->
        val link = b.download ?: return@map b
        if (owners[link.print to link.entry] == 1 && files[b.book.fileName.lowercase() to b.book.sizeBytes] == 1) b
        else b.copy(download = null)
    }
}

/** A size alone can recover a reading place but must never decide which book to open or edit online. */
internal fun downloadRows(
    books: List<BackupBook>, found: Map<Int, Long>, here: List<Book>, catalogs: Map<String, String>, prefs: Map<String, *>,
    series: List<OnlineSeries> = emptyList(), chapters: List<OnlineChapter> = emptyList(),
): Map<String, String> {
    val byId = here.associateBy { it.id }
    val files = here.groupingBy { it.fileName.lowercase() to it.sizeBytes }.eachCount()
    val byPrint = catalogs.keys.groupBy { catalogs[it] }
    val bySeries = series.associateBy { it.id }
    val online = chapters.groupBy { bySeries[it.seriesId]?.catalogId to it.baseId }
    val occupied = prefs.filterKeys { it.startsWith("file_") || it.startsWith("old_") }.values.toSet()
    val out = LinkedHashMap<String, String>()
    for ((i, id) in found) {
        val link = books[i].download ?: continue
        val before = books[i].book
        val b = byId[id] ?: continue
        if (b.uri in occupied || b.sizeBytes <= 0 || before.sizeBytes != b.sizeBytes || !before.fileName.equals(b.fileName, true) ||
            files[b.fileName.lowercase() to b.sizeBytes] != 1) continue
        val matches = byPrint[link.print].orEmpty()
        if (link.catalog in catalogs && link.catalog !in matches || link.catalog !in matches && matches.size > 1) continue
        val catalog = if (link.catalog in matches) link.catalog else matches.singleOrNull() ?: link.catalog
        val waiting = matches.isEmpty()
        val key = (if (waiting) "old_" else "file_") + catalog + "_" + link.entry
        if (key in prefs || "$key:metadata" in prefs || key in out) continue
        val linked = online[catalog to link.entry].orEmpty()
        if (linked.size > 1 || linked.any { !FollowRules.isFile(bySeries.getValue(it.seriesId), it, b, null) }) continue
        if (waiting) {
            val gone = "gone_$catalog"
            val old = prefs[gone] ?: out[gone]
            if (old != null && old != link.print) continue
            out[gone] = link.print
        }
        out[key] = b.uri
    }
    return out
}
