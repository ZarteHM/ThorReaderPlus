package dev.thorreader.app.ui

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.seriesKey
import dev.thorreader.app.facts
import dev.thorreader.app.metadata.ServerRules
import dev.thorreader.app.opds.ServerLookup
import dev.thorreader.app.opds.ServerUpdate.End
import dev.thorreader.app.opds.ServerUpdate.Progress
import dev.thorreader.app.opds.ServerUpdate.Target
import dev.thorreader.app.plain
import dev.thorreader.app.ui

/** "Update from server": where it is offered, and what is said of it. Pure, unit-tested. */
internal object ServerModel {
    /** Those of [books] an update of [target] is about (whole catalogs: see [catalogsWith]). The same series as the update itself takes. */
    fun booksOf(target: Target, books: List<Book>): List<Book> = books.filter { b ->
        when (target) {
            is Target.One -> b.id == target.bookId
            is Target.Series -> ShelfLogic.seriesOf(b, emptySet()) == target.key
            is Target.OfCatalog -> false
        }
    }

    /** The ids of the catalogs that at least one of the library's files ([uris]) comes from. [rows]: the catalog and entry of each known download. */
    fun catalogsWith(uris: Collection<String>, rows: Map<String, List<Pair<String, String>>>): Set<String> =
        uris.flatMapTo(HashSet()) { uri -> ServerLookup.sure(rows[uri].orEmpty()).map { it.first } }

    /** The row with "Cancel" while [target] is updated: its catalog, or the first of [order] its books come from ([from]). */
    fun busyCatalog(target: Target, order: List<String>, from: Set<String>): String? =
        if (target is Target.OfCatalog) target.id else order.firstOrNull { it in from }

    /** Is an update of [target] about the collection of the series [key], which shows [books]? */
    fun isAbout(target: Target, key: String?, books: Collection<Long>): Boolean = when (target) {
        is Target.One -> target.bookId in books
        is Target.Series -> target.key == key
        is Target.OfCatalog -> false
    }

    /** While it is under way: "Updating 34/210". (How many there are isn't known at once.) */
    fun status(p: Progress): UiText =
        if (p.target is Target.One || p.total == 0) ui(R.string.server_updating) else ui(R.string.server_updating_count, p.done + p.held, p.total)

    /** How it ended: "Updated: 12 · Up to date: 30". Null: there is nothing to say (its books have gone meanwhile). */
    fun result(p: Progress): UiText? {
        val counts = facts(
            count(R.string.server_updated, p.updated), count(R.string.server_same, p.same),
            count(R.string.server_missing, p.missing), count(R.string.server_unchecked, p.unchecked),
            ui(R.string.server_no_search).takeIf { p.noSearch && p.unchecked > 0 },
        )
        val one = p.target is Target.One
        return when (p.end) {
            null -> null
            End.DONE -> if (!one) counts else when {
                p.updated > 0 -> ui(R.string.server_one_updated)
                p.same > 0 -> ui(R.string.server_one_same)
                p.missing > 0 -> ui(R.string.server_one_missing)
                else -> counts
            }
            End.CANCELLED -> facts(ui(R.string.server_stopped), counts.takeIf { !one })
            End.OFFLINE -> ui(R.string.offline)
            End.UNREACHED -> facts(p.catalog?.let { ui(R.string.catalog_unreached, it) } ?: p.why ?: ui(R.string.cant_be_reached), counts.takeIf { !one })
            // (It answered: its own words, "nas had a problem (HTTP 500)".)
            End.TROUBLE -> facts(p.why ?: ui(R.string.cant_be_reached), counts.takeIf { !one })
            End.SIGN_IN -> facts(p.why ?: ui(R.string.catalog_needs_sign_in), counts.takeIf { !one && p.done > 0 })
        }
    }

    private fun count(text: Int, n: Int): UiText? = if (n > 0) ui(text, n) else null

    /** Something is wrong with the catalog: its row says it in the warning colour. */
    fun warns(p: Progress): Boolean = p.end == End.UNREACHED || p.end == End.TROUBLE || p.end == End.SIGN_IN

    /** Edit info names the server: it gave some of what is there. ("Needs review" goes first.) */
    fun namesServer(b: Book): Boolean = !b.needsReview && ServerRules.FIELDS.any(b::fromServer)

    /** "★ 3.5/5". */
    fun rating(value: Float?): UiText? = value?.let { UiText.Joined(listOf(plain("★ "), UiText.Decimal(it.toDouble()), plain("/5")), "") }

    /** What the menu of [e] updates: its files. Null: it has none. */
    fun targetOf(e: FollowedEntry): Target? = when {
        e.files.isEmpty() -> null
        e.single -> Target.One(e.files.first().id)
        else -> Target.Series(e.key)
    }

    fun targetOf(series: String): Target? = seriesKey(series)?.let(Target::Series)
}
