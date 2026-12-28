package dev.thorreader.app.backup

import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal data class Copy(val uri: String, val date: Long, val books: Int, val size: Long)

internal object AutomaticRules {
    data class Picture(val length: Long, val lastModified: Long)

    fun day(now: Long, zone: ZoneId = ZoneId.systemDefault()) =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()

    fun due(now: Long, checkedDay: Long?, failed: Long?, force: Boolean = false) =
        force || (day(now) != checkedDay && (failed == null || now < failed || now - failed >= 3_600_000L))

    fun needed(data: BackupData, hash: String, previous: String?, exists: Boolean) =
        (data.books.isNotEmpty() || data.online.isNotEmpty()) && (!exists || hash != previous)

    /** Only the order of lists with a meaning (chapters, catalogs, etc.) matters. */
    fun fingerprint(data: BackupData, images: Map<String, Picture>): String {
        fun work(w: BackupWork) = w.copy(links = w.links.toSortedMap())
        val stable = data.copy(
            madeAt = 0,
            books = data.books.map { it.copy(images = it.images.toSortedMap(), work = it.work?.let(::work)) },
            settings = data.settings.mapValues { (_, v) -> if (v is Set<*>) v.filterIsInstance<String>().sorted() else v },
            seriesDirections = data.seriesDirections.toSortedMap(),
            shoulderOffSeries = data.shoulderOffSeries.toSortedSet(),
            firstAloneSeries = data.firstAloneSeries.toSortedSet(),
            trimSeries = data.trimSeries.toSortedSet(),
            contrastSeries = data.contrastSeries.toSortedMap(),
            seriesImages = data.seriesImages.toSortedMap(),
            tracked = data.tracked.sortedBy { it.key }.map(::work),
            onlineLinks = data.onlineLinks.toSortedMap(),
            watchedFolders = data.watchedFolders.toSortedSet(),
            removedUris = data.removedUris.toSortedSet(),
            journal = data.journal.copy(days = data.journal.days.toSortedMap().mapValues { it.value.toSortedMap() }),
            online = data.online.sortedBy { it.series.id },
        )
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(BackupJson.write(stable).toByteArray())
        images.toSortedMap().forEach { (entry, file) ->
            digest.update("\n$entry:${file.length}:${file.lastModified}".toByteArray())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun encode(copies: List<Copy>) = JSONArray().also { a ->
        copies.forEach { a.put(JSONObject().put("uri", it.uri).put("date", it.date).put("books", it.books).put("size", it.size)) }
    }.toString()

    /** All or nothing: a damaged record must never lead to a deletion. */
    fun decode(text: String): List<Copy> = runCatching {
        val input = JSONTokener(text)
        val a = input.nextValue() as JSONArray
        require(input.nextClean() == '\u0000')
        val seen = HashSet<String>()
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val uri = o.get("uri") as String
            val date = o.get("date")
            val books = o.get("books") as Int
            val size = (o.get("size") as Number).toLong().also { require(it > 0) }
            require(o.length() == 4 && uri.startsWith("content://") && seen.add(uri) && books >= 0 && uri.length > "content://".length)
            require(date is Long || date is Int)
            Copy(uri, (date as Number).toLong().also { require(it >= 0) }, books, size)
        }
    }.getOrDefault(emptyList())

    /** Newest first by write order, even after a clock change. Missing files take no slots. */
    fun rotate(copies: List<Copy>, missing: Set<String>): List<Copy> {
        val live = copies.filterNot { it.uri in missing }
        return live.drop(5).filter { it.books < 2L * live.first().books }
    }
}
