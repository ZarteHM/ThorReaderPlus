package dev.thorreader.app.ui

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.Words
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.SendRules
import dev.thorreader.app.facts
import dev.thorreader.app.opds.ServerSend.End
import dev.thorreader.app.opds.ServerSend.Progress
import dev.thorreader.app.opds.ServerSend.Row
import dev.thorreader.app.opds.ServerSend.Step
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount

/** What the two entry points, the preview and the result say. */
internal object SendModel {
    fun menu(count: Int) = if (count > 0) uiCount(R.plurals.send_count, count) else null

    fun button(p: Progress) = when (p.step) {
        Step.SENDING -> ui(R.string.send_sending)
        Step.CHECKING -> ui(R.string.checking)
        else -> uiCount(R.plurals.send_fields, p.rows.count { it.checked })
    }

    /** Edit info can offer a preview before any field has been typed. Check again after saving. */
    fun afterSave(book: Book?) = when {
        book == null -> ui(R.string.send_save_failed)
        SendRules.possible(book).isEmpty() -> ui(R.string.server_one_same)
        else -> null
    }

    fun field(name: String) = when (name) {
        "title" -> R.string.title
        "authors" -> R.string.hidden_authors
        "series" -> R.string.series
        "number" -> R.string.edit_number
        "genres" -> R.string.hidden_genres
        "description" -> R.string.edit_description
        "year" -> R.string.edit_year
        else -> error("Unknown book field: $name")
    }

    private fun names(fields: Collection<String>, words: Words) =
        fields.joinToString(if (words.locale.language == "ja") "、" else ", ") {
            val name = words.text(field(it))
            if (words.locale.language == "de") name else name.lowercase(words.locale)
        }

    /** The device value is the list from SendRules.display, including only tags that will be sent. */
    fun removedTags(server: List<String>, device: String): List<String> {
        val sent = device.split(';', ',').mapTo(hashSetOf()) { it.trim().lowercase() }
        return server.filter { it.trim().lowercase() !in sent }.distinctBy { it.trim().lowercase() }
    }

    fun warnings(row: Row): List<UiText> = buildList {
        if (row.conflict) add(ui(R.string.send_changed))
        if (row.thor.isBlank()) add(ui(R.string.send_erase))
        row.warning?.let { add(it) }
        if (row.field == "genres") {
            val removed = removedTags(row.serverTags, row.thor)
            if (removed.isNotEmpty()) add(ui(R.string.send_removes, removed.joinToString()))
        }
        if (row.field == "number" && !row.enabled) add(ui(R.string.send_needs_series))
    }

    /** A conflict can disappear from the rows when both copies now agree. */
    fun changes(p: Progress, words: Words): UiText? {
        val gone = p.conflicts - p.rows.map { it.field }.toSet()
        return facts(
            if (p.localChanged) ui(R.string.send_local_changed) else null,
            if (p.conflicts.isNotEmpty()) ui(R.string.send_conflict) else null,
            if (gone.isNotEmpty()) ui(R.string.send_no_difference, names(gone, words)) else null,
            between = "\n",
        )
    }

    fun kept(p: Progress) = when (p.end) {
        null, End.ALL, End.SAME -> false
        End.MISSING -> p.why != ui(R.string.send_missing_here)
        else -> true
    }

    fun notice(p: Progress) = p.end == End.ALL || p.end == End.SAME && p.conflicts.isEmpty() && !p.localChanged

    fun result(p: Progress, words: Words): UiText? {
        val end = p.end ?: return null
        val sent = p.sent.takeIf { it.isNotEmpty() }?.let { ui(R.string.send_sent, names(it, words)) }
        val remaining = p.rows.filter { it.checked && it.field !in p.sent }.map { it.field }
        val unsent = remaining.takeIf { it.isNotEmpty() }?.let { ui(R.string.send_not_sent, names(it, words)) }
        return when (end) {
            End.SAME -> facts(changes(p, words), ui(R.string.server_one_same), between = "\n")
            End.ALL -> sent
            End.PART -> facts(sent, unsent, between = "\n")
            End.NONE -> ui(R.string.send_none)
            End.UNVERIFIED -> ui(R.string.send_unverified)
            End.OFFLINE -> ui(R.string.offline)
            End.UNREACHED -> ui(R.string.catalog_unreached, "Calibre")
            End.SIGN_IN -> p.why ?: ui(R.string.catalog_needs_sign_in)
            End.NO_WRITE -> ui(R.string.send_no_write)
            End.UNSUPPORTED -> ui(R.string.send_unsupported)
            End.MISSING -> p.why ?: ui(R.string.server_one_missing)
            End.ERROR -> if (sent == null) ui(R.string.send_failed)
                else facts(sent, unsent, ui(R.string.send_record_failed), between = "\n")
        }
    }
}
