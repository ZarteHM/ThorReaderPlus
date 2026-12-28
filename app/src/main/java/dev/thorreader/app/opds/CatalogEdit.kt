package dev.thorreader.app.opds

import dev.thorreader.app.data.HeldSeries
import dev.thorreader.app.engine.OnlineAddress
import dev.thorreader.app.engine.Opds
import org.json.JSONArray

/** The rules for changing a saved catalog (Settings → Catalogs → Edit). Pure, unit-tested. */
internal object CatalogEdit {
    /** The sign-in to save. [again]: the saved password can't be used, it has to be typed again. */
    data class SignIn(val user: String?, val password: String?, val again: Boolean = false)

    /**
     * The sign-in of [was] once its form says [user] and [password], with the address [url]. [urlUser], [urlPassword]: a sign-in
     * typed in the address. No username: no sign-in. No password: the saved one stays, but only for the very same server
     * (scheme, host and port): it is never sent to another.
     */
    fun signIn(was: Catalog, url: String, user: String, password: String, urlUser: String?, urlPassword: String?): SignIn {
        val field = user.trim().ifEmpty { null }
        // (The field still has the old name when a whole new address is pasted.)
        val fromUrl = urlUser != null && password.isEmpty() && (field == null || field == was.user)
        val name = (if (fromUrl) urlUser else field ?: urlUser) ?: return SignIn(null, null)
        val typed = if (fromUrl) urlPassword else password.ifEmpty { null } ?: urlPassword
        return when {
            typed != null -> SignIn(name, typed)
            was.password == null -> SignIn(name, null)
            sameServer(was.url, url) -> SignIn(name, was.password)
            else -> SignIn(name, null, again = true)
        }
    }

    /** The same scheme, host and port. */
    fun sameServer(a: String, b: String): Boolean = runCatching { sameOrigin(a, b) }.getOrDefault(false)
}

/**
 * A catalog's address was [from], and is [to]: what the addresses it gave before are now. Pure, unit-tested.
 * An address on another server is left as it is.
 */
internal class CatalogMove(private val from: String, private val to: String) {
    private val origin = to.substring(0, pathAt(to))

    /** What stands before the part both have in common: "/calibre/opds" and "/opds" -> "/calibre" and "". */
    private val roots: Pair<String, String> = run {
        val a = folders(from)
        val b = folders(to)
        var same = 0
        while (same < minOf(a.size, b.size) && a[a.size - 1 - same] == b[b.size - 1 - same]) same++
        root(a.dropLast(same)) to root(b.dropLast(same))
    }

    fun url(old: String): String {
        if (!CatalogEdit.sameServer(from, old)) return old
        val path = old.substring(pathAt(old))
        val (a, b) = roots
        val under = path.startsWith(a) && path.getOrNull(a.length).let { it == null || it in "/?#" }
        return origin + if (under) b + path.substring(a.length) else path
    }

    fun link(l: Opds.Link): Opds.Link = l.copy(href = url(l.href))

    /** (Its id stays: what was downloaded is known by it.) */
    fun entry(e: Opds.Entry): Opds.Entry = e.copy(links = e.links.map(::link))

    /** A followed series: its list, its picture, and its chapters' addresses. Its places and all the rest stay. */
    fun held(h: HeldSeries): HeldSeries = HeldSeries(
        h.series.copy(listRef = h.series.listRef?.let(::ref), coverUrl = h.series.coverUrl?.let(::url)),
        h.chapters.map { c -> c.copy(links = c.links?.let(::links)) },
    )

    private fun ref(old: String): String {
        val now = url(OnlineAddress.resolve(old, from) ?: return old)
        return OnlineAddress.relative(now, to) ?: now
    }

    /** See [dev.thorreader.app.data.OnlineChapters.linksOf]. */
    private fun links(old: String): String {
        val all = runCatching { JSONArray(old) }.getOrNull() ?: return old
        for (i in 0 until all.length()) all.optJSONObject(i)?.let { o -> o.put("h", url(o.optString("h"))) }
        return all.toString()
    }

    private companion object {
        /** Where the path begins. */
        fun pathAt(url: String): Int = url.indexOfAny(charArrayOf('/', '?', '#'), url.indexOf("://") + 3).let { if (it < 0) url.length else it }

        fun folders(url: String): List<String> = url.substring(pathAt(url)).substringBefore('#').substringBefore('?').split('/').filter { it.isNotEmpty() }

        fun root(folders: List<String>): String = folders.joinToString("") { "/$it" }
    }
}
