package dev.thorreader.app.data

import dev.thorreader.app.ThorApp
import dev.thorreader.app.io.CustomCovers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** A series whose books all have another series' name now, one that had no book of its own. Keys, and the name to show. */
data class SeriesRename(val from: String, val to: String, val name: String)

/**
 * What is kept by the name of a series outside the database: its link to the reading lists ("Not tracked" too), how its pages are
 * shown, the pictures chosen for it. Copied to its new name, never over what is there already.
 */
class SeriesThings(private val app: ThorApp) {
    fun any(): Boolean = app.tracking.anySeries() || app.settings.anySeries() || CustomCovers.anySeries()

    /** Is something kept for the series [key]? */
    fun has(key: String): Boolean = app.tracking.hasSeries(key) || app.settings.hasSeries(key) || CustomCovers.hasSeries(key)

    /** [named]: the ids of books that had no series, and are now the only one of this series (key). */
    fun carry(renamed: List<SeriesRename>, named: Map<Long, String>) {
        // (At once: a book closed right after must find the link, or the refusal.)
        app.tracking.carry(renamed)
        val keys = renamed.associate { it.from to it.to }
        app.scope.launch(Dispatchers.Main) { app.settings.carrySeries(keys + named.mapKeys { "book:${it.key}" }) }
        app.scope.launch { CustomCovers.carrySeries(app, keys) }
    }
}
