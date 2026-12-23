package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.journal.JournalTotal
import dev.thorreader.app.journal.readingTime
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

// Settings → Journal: how much was read, and what was finished.

private const val FINISHED_SHOWN = 30

@Composable
internal fun JournalTab() {
    val journal = ThorApp.instance.journal
    val data = journal.data
    val today = journal.today()

    OnOffRow("Keep a reading journal", journal.on) { journal.on = it }
    HelpText("Time, pages and finished books. It stays on this console, and in the backups you save.")

    SectionTitle("Totals", Modifier.padding(top = 16.dp))
    TotalRow("Today", data.total(today, today))
    TotalRow("Last 7 days", data.total(today - 6, today))
    TotalRow("This month", data.total(LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay(), today))
    TotalRow("All time", data.total())

    SectionTitle("Last 7 days", Modifier.padding(top = 16.dp))
    (today downTo today - 6).forEach { day ->
        val t = data.total(day, day)
        TotalRow(LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US), t)
    }

    SectionTitle("Finished", Modifier.padding(top = 16.dp))
    val finished = data.finished(FINISHED_SHOWN)
    if (finished.isEmpty()) HelpText("Books you finish show here.")
    val date = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
    finished.forEach { (day, title) -> JournalRow(title, LocalDate.ofEpochDay(day).format(date)) }

    if (data.days.isNotEmpty()) AskFirst(
        "Clear the journal?", "Times, pages and the finished list are erased. Your books don't change.", "Clear",
        onYes = { journal.clear() },
    ) { button, ask -> ButtonRow { GlassButton("Clear journal", button, onClick = ask) } }
}

@Composable
private fun TotalRow(label: String, t: JournalTotal) {
    val pages = if (t.pages == 1) "1 page" else "${t.pages} pages"
    val done = if (t.finished == 0) "" else " · ${t.finished} finished"
    JournalRow(label, "${readingTime(t.millis)} · $pages$done")
}

/** A line of the journal. It can be focused so the d-pad scrolls through them; pressing does nothing. */
@Composable
private fun JournalRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .focusClick(SettingShape) {}
            .semantics(mergeDescendants = true) {}
            .background(Surface.Row, SettingShape)
            .heightIn(min = 44.dp)
            .padding(horizontal = SettingPad, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Ink.Primary, style = TypeScale.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(value, color = Ink.Secondary, style = HelpStyle.merge(TypeScale.Number))
    }
}
