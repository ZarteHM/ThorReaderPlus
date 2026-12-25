package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.journal.JournalData
import dev.thorreader.app.journal.JournalTotal
import dev.thorreader.app.journal.MonthGrid
import dev.thorreader.app.journal.Streak
import dev.thorreader.app.journal.YearReview
import dev.thorreader.app.journal.chosenDay
import dev.thorreader.app.journal.day
import dev.thorreader.app.journal.firstDay
import dev.thorreader.app.journal.heat
import dev.thorreader.app.journal.read
import dev.thorreader.app.journal.readingTime
import dev.thorreader.app.journal.until
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

// Settings → Journal: the days in a row, a month as a calendar, a year in short, and the totals. All of it is worked
// out from the journal's days (journal/JournalStats.kt); nothing more is saved.

private const val FINISHED_SHOWN = 30

private val DayCell = 44.dp
private val CellGap = 4.dp
/** The calendar's width, and the one of the line that changes the month or the year. */
private val CalendarWidth = DayCell * 7 + CellGap * 6
private val DayShape = RoundedCornerShape(Radius.Key)
private val BarHeight = 64.dp
private val BarShape = RoundedCornerShape(3.dp)
/** Under this width, the year's four figures are on two lines. */
private val FourTiles = 440.dp

private val FullDate = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
private val ShortDate = DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)
private val SpokenDate = DateTimeFormatter.ofPattern("d MMMM", Locale.US)
private val MonthTitle = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)

@Composable
internal fun JournalTab() {
    val journal = ThorApp.instance.journal
    val all = journal.data
    val today = journal.today()
    val data = remember(all, today) { all.until(today) }
    val streak = remember(data, today) { Streak.of(data, today) }

    OnOffRow("Keep a reading journal", journal.on) { journal.on = it }
    HelpText("Time, pages and finished books. It stays on this console, and in the backups you save.")

    if (streak.longest == 0) {
        HelpText("Nothing here yet. Your reading days show up as you read.")
    } else {
        if (!journal.on) HelpText("The journal is off. Nothing new is counted.")
        StreakBlock(streak)
        Calendar(data, today)
        Year(data, today)

        SectionTitle("Totals", Modifier.padding(top = 16.dp))
        TotalRow("Today", data.day(today))
        TotalRow("Last 7 days", data.total(today - 6, today))
        TotalRow("This month", data.total(LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay(), today))
        TotalRow("All time", data.total())
    }

    if (all.days.isNotEmpty()) AskFirst(
        "Clear the journal?", "Times, pages and the finished list are erased. Your books don't change.", "Clear",
        onYes = { journal.clear() },
    ) { button, ask -> ButtonRow { GlassButton("Clear journal", button, onClick = ask) } }
}

@Composable
private fun StreakBlock(streak: Streak) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.background(Surface.Row, SettingShape).padding(12.dp)) {
        val now = when (streak.current) {
            0 -> "No streak right now"
            1 -> "1 day in a row"
            else -> "${streak.current} days in a row"
        }
        Text(now, color = Ink.Primary, style = TypeScale.TitleL.merge(TypeScale.Number))
        val keep = if (streak.current > 0 && !streak.readToday) "Read today to keep it · " else ""
        Text("${keep}Longest: ${daysText(streak.longest)}", color = Ink.Secondary, style = TypeScale.Body)
    }
}

// ---- the calendar ---------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Calendar(data: JournalData, today: Long) {
    val thisMonth = YearMonth.from(LocalDate.ofEpochDay(today))
    val firstMonth = remember(data, today) { YearMonth.from(data.firstDay(today)) }
    val firstDay = WeekFields.of(Locale.getDefault()).firstDayOfWeek
    var month by remember { mutableStateOf(thisMonth) }
    var chosen by remember { mutableLongStateOf(today) }
    val grid = remember(month, firstDay) { MonthGrid(month, firstDay) }
    val go = { to: YearMonth ->
        month = to
        chosen = data.chosenDay(to)
    }
    val choose = remember { { day: Long -> chosen = day } }
    val view = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    // The gamepad on a day: its line of figures over the grid comes into view with it, also from below.
    val land = remember { { day: Long -> chosen = day; scope.launch { view.bringIntoView() }; Unit } }

    Box(Modifier.padding(top = 8.dp)) {
        Stepper(
            month.format(MonthTitle), "Previous month", "Next month",
            back = month > firstMonth, forward = month < thisMonth,
        ) { go(month.plusMonths(it.toLong())) }
    }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(view), verticalArrangement = Arrangement.spacedBy(CellGap)) {
        // Over the grid, so that it is still in view while the gamepad goes down the weeks.
        Text(daySummary(chosen, data.day(chosen), today), Modifier.padding(vertical = 2.dp), color = Ink.Primary, style = TypeScale.Label.merge(TypeScale.Number))
        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(CellGap)) {
            grid.weekDays.forEach {
                Text(it.getDisplayName(TextStyle.SHORT, Locale.US).take(1), Modifier.width(DayCell), color = Ink.Tertiary, style = TypeScale.Caption, textAlign = TextAlign.Center)
            }
        }
        grid.weeks.forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(CellGap)) {
                week.forEach { day ->
                    if (day == null) Box(Modifier.size(DayCell))
                    else Day(day, (day - grid.first + 1).toInt(), data.day(day), today, day == chosen, land, choose)
                }
            }
        }
    }
    // Every book read that day, not the ones only opened.
    data.days[chosen].orEmpty().values.filter { it.read }.sortedByDescending { it.millis }.forEach { e ->
        JournalRow(e.title, figures(e.millis, e.pages) + if (e.finished) " · finished" else "")
    }
}

/** A day of the calendar. The gamepad only has to be on it to choose it. */
@Composable
private fun Day(day: Long, number: Int, total: JournalTotal, today: Long, chosen: Boolean, onFocus: (Long) -> Unit, onChoose: (Long) -> Unit) {
    if (day > today) {
        Box(Modifier.size(DayCell).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { DayNumber(number, Ink.Disabled) }
        return
    }
    val heat = total.heat
    val edge = when {
        day == today -> Modifier.border(1.5.dp, AccentShown, DayShape)
        chosen -> Modifier.border(1.dp, Ink.Secondary, DayShape)
        else -> Modifier
    }
    Box(
        Modifier
            .size(DayCell)
            .onFocusChanged { if (it.isFocused) onFocus(day) }
            // The lighter days get only the ring: with the focused fill too, the number would be under 4.5:1.
            .focusClick(DayShape, FocusRing.Inside, fill = heat < 2) { onChoose(day) }
            .semantics(mergeDescendants = true) {
                contentDescription = spokenDay(day, total)
                selected = chosen
            }
            .background(heatColor(heat), DayShape)
            .then(edge),
        contentAlignment = Alignment.Center,
    ) {
        DayNumber(number, if (heat == 0) Ink.Tertiary else Ink.Primary, Modifier.clearAndSetSemantics {})
        if (total.finished > 0) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(4.dp).background(Ink.Primary, CircleShape))
    }
}

@Composable
private fun DayNumber(number: Int, color: Color, modifier: Modifier = Modifier) =
    Text("$number", modifier, color = color, style = TypeScale.Body.merge(TypeScale.Number), maxLines = 1)

private fun heatColor(heat: Int): Color = when (heat) {
    0 -> Surface.Row
    1 -> Heat.Low
    2 -> Heat.Mid
    else -> Heat.High
}

/** "< December 2026 >". At an end, the button is dimmed and does nothing, but the gamepad stays on it. */
@Composable
private fun Stepper(title: String, previous: String, next: String, back: Boolean, forward: Boolean, onStep: (Int) -> Unit) {
    Row(Modifier.width(CalendarWidth), verticalAlignment = Alignment.CenterVertically) {
        RoundIconButton(ThorIcons.Back, previous, size = DayCell, enabled = back) { onStep(-1) }
        Text(
            title, Modifier.weight(1f).semantics { heading() },
            color = Ink.Primary, style = TypeScale.TitleS.merge(TypeScale.Number), textAlign = TextAlign.Center, maxLines = 1,
        )
        RoundIconButton(ThorIcons.Back, next, Modifier.mirrored, size = DayCell, enabled = forward) { onStep(1) }
    }
}

// ---- the year -------------------------------------------------------------------------------------

@Composable
private fun Year(data: JournalData, today: Long) {
    val thisYear = LocalDate.ofEpochDay(today).year
    val firstYear = remember(data, today) { data.firstDay(today).year }
    var year by remember { mutableStateOf(thisYear) }
    val review = remember(data, year) { YearReview.of(data, year) }

    Box(Modifier.padding(top = 16.dp)) {
        Stepper(
            if (year == thisYear) "$year so far" else "$year", "Previous year", "Next year",
            back = year > firstYear, forward = year < thisYear,
        ) { year += it }
    }
    YearTiles(review)
    if (review.daysRead == 0) {
        HelpText("Nothing read in $year.")
        return
    }
    MonthBars(review.months)
    review.bestMonth?.let { JournalRow("Best month", "${monthName(it, TextStyle.FULL)} · ${readingTime(review.months[it - 1])}") }
    JournalRow("Longest streak", daysText(review.longestStreak))
    review.mostRead?.let { (title, millis) -> JournalRow(title, readingTime(millis), over = "Most read") }

    SectionTitle("Finished", Modifier.padding(top = 8.dp))
    if (review.finished.isEmpty()) HelpText("No book finished yet.")
    review.finished.take(FINISHED_SHOWN).forEach { (day, title) -> JournalRow(title, LocalDate.ofEpochDay(day).format(FullDate)) }
    val more = review.finished.size - FINISHED_SHOWN
    if (more > 0) HelpText("+ $more more")
}

@Composable
private fun YearTiles(review: YearReview) {
    val tiles = listOf(
        // A long time goes on two lines after its hours.
        readingTime(review.total.millis).replace(" h", "\u00A0h").replace(" min", "\u00A0min") to "Time",
        "${review.total.pages}" to "Pages",
        "${review.total.finished}" to "Finished",
        "${review.daysRead}" to "Days read",
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inRow = if (maxWidth < FourTiles) 2 else 4
        Column(verticalArrangement = Arrangement.spacedBy(SettingGap)) {
            tiles.chunked(inRow).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(SettingGap)) {
                    row.forEach { (value, label) ->
                        Column(
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .focusClick(SettingShape) {}
                                .semantics(mergeDescendants = true) {}
                                .background(Surface.Row, SettingShape)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text(value, color = Ink.Primary, style = TypeScale.TitleS.merge(TypeScale.Number))
                            Text(label, color = Ink.Secondary, style = TypeScale.Caption)
                        }
                    }
                }
            }
        }
    }
}

/** The time read in each month of a year. One block for the gamepad. */
@Composable
private fun MonthBars(months: List<Long>) {
    val most = months.max().coerceAtLeast(1)
    val spoken = months.withIndex().filter { it.value > 0 }.joinToString { (i, ms) -> "${monthName(i + 1, TextStyle.FULL)} ${readingTime(ms)}" }
    Row(
        Modifier
            .fillMaxWidth()
            .focusClick(SettingShape) {}
            .clearAndSetSemantics { contentDescription = "Time by month: $spoken" }
            .background(Surface.Row, SettingShape)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(CellGap),
    ) {
        months.forEachIndexed { i, millis ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().height(BarHeight), contentAlignment = Alignment.BottomCenter) {
                    if (millis == 0L) Box(Modifier.fillMaxWidth().height(2.dp).background(Surface.Track))
                    else Box(Modifier.fillMaxWidth().height((BarHeight * (millis.toFloat() / most)).coerceAtLeast(2.dp)).background(Heat.High, BarShape))
                }
                Text(monthName(i + 1, TextStyle.SHORT).take(1), color = Ink.Tertiary, style = TypeScale.Caption)
            }
        }
    }
}

// ---- texts and rows -------------------------------------------------------------------------------

private fun monthName(month: Int, style: TextStyle): String = java.time.Month.of(month).getDisplayName(style, Locale.US)

private fun daysText(n: Int) = if (n == 1) "1 day" else "$n days"

private fun figures(millis: Long, pages: Int) = "${readingTime(millis)} · ${if (pages == 1) "1 page" else "$pages pages"}"

/** "Tue 3 Nov · 45 min · 20 pages". */
private fun daySummary(day: Long, t: JournalTotal, today: Long): String {
    val date = if (day == today) "Today" else LocalDate.ofEpochDay(day).format(ShortDate)
    return "$date · " + if (t.read) figures(t.millis, t.pages) else "Nothing read this day"
}

/** "3 November, 45 min, 20 pages, 1 finished", for the screen reader. */
private fun spokenDay(day: Long, t: JournalTotal): String =
    LocalDate.ofEpochDay(day).format(SpokenDate) + ", " +
        if (!t.read) "Nothing read this day"
        else figures(t.millis, t.pages).replace(" · ", ", ") + if (t.finished > 0) ", ${t.finished} finished" else ""

@Composable
private fun TotalRow(label: String, t: JournalTotal) =
    JournalRow(label, figures(t.millis, t.pages) + if (t.finished == 0) "" else " · ${t.finished} finished")

/** A line of the journal, with [over] in small above it. It can be focused so the d-pad scrolls through them; pressing does nothing. */
@Composable
private fun JournalRow(label: String, value: String, over: String? = null) {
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
            over?.let { Text(it, color = Ink.Secondary, style = TypeScale.Caption) }
            Text(label, color = Ink.Primary, style = TypeScale.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(value, color = Ink.Secondary, style = HelpStyle.merge(TypeScale.Number))
    }
}
