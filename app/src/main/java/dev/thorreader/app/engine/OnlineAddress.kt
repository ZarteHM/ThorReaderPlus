package dev.thorreader.app.engine

import java.net.URI
import java.security.MessageDigest

/**
 * The address of a series' list, as a followed series keeps it: from its catalog's own address ("./series/12",
 * "../series/0ABC"), and only in the known forms below. Some servers (Kavita) put their access key in the path: it is never
 * in what is kept, and a new key changes nothing. Pure, unit-tested.
 * - Suwayomi: "/api/opds/v1.2/series/7/chapters" ("manga/7" in some versions);
 * - Komga: "/opds/v1.2/series/0D8Q4FK1ZP9RN", next to its catalog's "/opds/v1.2/catalog";
 * - Kavita: "/api/opds/{key}/series/12", under its catalog's "/api/opds/{key}".
 */
object OnlineAddress {
    /** What one series ends with. Its number has a digit: "series/latest" is a list of series. */
    private const val SERIES = """(series|manga)/(?=[A-Za-z-]*\d)([0-9A-Za-z-]{1,64})(?:/(?:chapters|books))?"""
    private val LIST = Regex("""^(.*/)($SERIES)/?$""")
    private val KEPT = Regex("""^(\./|(?:\.\./){1,3})($SERIES)$""")

    /** What may follow the "?": the rest might matter, or be a key. */
    private val ORDER = Regex("""(?:sort|lang|filter|pageNumber|page|size)=[^&]*""")

    /** Suwayomi's addresses of pages name the series. */
    private val SUWAYOMI_PAGE = Regex("""^(https?://[^?#]*?)/api/v1/manga/(\d{1,18})/chapter/""")

    /** The series that [list] is the list of, as its server numbers it ("series/7"); null: not a list of one series. */
    fun seriesKey(list: String): String? = LIST.matchEntire(path(list))?.let { "series/" + it.groupValues[4] }

    /** Can [key] be the [dev.thorreader.app.data.OnlineSeries.listKey] of something? (A backup may hold anything.) */
    fun isKey(key: String): Boolean = when {
        key.startsWith("t:") -> key.length > 2 && "://" !in key
        key.startsWith("b:") -> SAFE_ID.matches(key.substring(2))
        else -> LIST.matchEntire("/$key") != null
    }

    /** What stands for [seriesKey] when the address says nothing: the title. */
    fun titleKey(title: String): String = "t:" + OnlineLogic.compact(Opds.cleanTitle(title)).ifEmpty { title.trim() }

    /** The list [list] from its [catalog]'s address, or null: not a known form, or on another server. */
    fun relative(list: String, catalog: String): String? {
        val l = uri(list) ?: return null
        val c = uri(catalog) ?: return null
        if (!l.scheme.equals(c.scheme, true) || !host(l).equals(host(c), true)) return null
        if (!l.rawQuery.isNullOrEmpty() && l.rawQuery.split('&').any { !ORDER.matches(it) }) return null
        val m = LIST.matchEntire(l.rawPath ?: return null) ?: return null
        val head = m.groupValues[1].trimEnd('/')
        var base = c.rawPath.orEmpty().trimEnd('/')
        for (up in 0..3) {
            if (base == head) return (if (up == 0) "./" else "../".repeat(up)) + m.groupValues[2]
            if ('/' !in base) return null
            base = base.substringBeforeLast('/')
        }
        return null
    }

    /** [ref] is something [relative] gives (a backup may hold anything). */
    fun isRelative(ref: String): Boolean = KEPT.matches(ref)

    /** The address of [ref] ([relative], or a whole one) for the catalog at [catalog]; null: it leads nowhere. */
    fun resolve(ref: String, catalog: String): String? {
        val m = KEPT.matchEntire(ref) ?: return ref.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val c = uri(catalog) ?: return null
        var base = c.rawPath.orEmpty().trimEnd('/')
        repeat(if (m.groupValues[1] == "./") 0 else m.groupValues[1].length / 3) {
            if ('/' !in base) return null
            base = base.substringBeforeLast('/')
        }
        return "${c.scheme}://${host(c)}$base/${m.groupValues[2]}"
    }

    /** The list of the Suwayomi series that the pages at [page] are of, from its catalog at [catalog]; null: not Suwayomi's. */
    fun suwayomiList(page: String, catalog: String): String? {
        val m = SUWAYOMI_PAGE.find(page) ?: return null
        return "${m.groupValues[1]}/api/opds/v1.2/series/${m.groupValues[2]}/chapters".takeIf { relative(it, catalog) != null }
    }

    /**
     * The id [baseId] of a chapter, as a backup may have it. A catalog that gives none has the chapter's address instead
     * ([Opds.withIds]), which may hold a key: only a print of it is kept, enough to know the chapter again.
     */
    fun safeId(baseId: String): String =
        if (SAFE_ID.matches(baseId)) baseId
        else PRINT + MessageDigest.getInstance("SHA-256").digest(baseId.toByteArray()).take(16).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    fun isPrint(id: String): Boolean = id.startsWith(PRINT)

    private const val PRINT = "print:"
    private val SAFE_ID = Regex("""[0-9A-Za-z:._-]{1,200}""")

    private fun uri(url: String): URI? = runCatching { URI(url.trim()) }.getOrNull()
        ?.takeIf { (it.scheme.equals("http", true) || it.scheme.equals("https", true)) && it.rawAuthority != null }

    /** Never the sign-in. (Hosts with "_" have no URI.host.) */
    private fun host(u: URI): String = u.rawAuthority.substringAfterLast('@')

    private fun path(url: String) = url.substringBefore('#').substringBefore('?')
}
