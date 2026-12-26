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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.AppLanguage
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.appLocale
import dev.thorreader.app.facts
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
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.launch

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

/** A day, with what [skeleton] says of it, as the language writes it. */
private fun date(day: LocalDate, skeleton: String): UiText =
    UiText.Moment(day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), skeleton)

@Composable
internal fun JournalTab() {
    val journal = ThorApp.instance.journal
    val all = journal.data
    val today = journal.today()
    val data = remember(all, today) { all.until(today) }
    val streak = remember(data, today) { Streak.of(data, today) }

    OnOffRow(stringResource(R.string.journal_on), journal.on) { journal.on = it }
    HelpText(stringResource(R.string.journal_help))

    if (streak.longest == 0) {
        HelpText(stringResource(R.string.journal_empty))
    } else {
        if (!journal.on) HelpText(stringResource(R.string.journal_off))
        StreakBlock(streak)
        Calendar(data, today)
        Year(data, today)

        SectionTitle(stringResource(R.string.journal_totals), Modifier.padding(top = 16.dp))
        TotalRow(stringResource(R.string.journal_today), data.day(today))
        TotalRow(stringResource(R.string.journal_last_7), data.total(today - 6, today))
        TotalRow(stringResource(R.string.journal_this_month), data.total(LocalDate.ofEpochDay(today).withDayOfMonth(1).toEpochDay(), today))
        TotalRow(stringResource(R.string.journal_all_time), data.total())
    }

    if (all.days.isNotEmpty()) AskFirst(
        stringResource(R.string.journal_clear_ask), stringResource(R.string.journal_clear_detail), stringResource(R.string.journal_clear_yes),
        onYes = { journal.clear() },
    ) { button, ask -> ButtonRow { GlassButton(stringResource(R.string.journal_clear), button, onClick = ask) } }
}

@Composable
private fun StreakBlock(streak: Streak) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.background(Surface.Row, SettingShape).padding(12.dp)) {
        val now = if (streak.current == 0) stringResource(R.string.journal_no_streak)
        else pluralStringResource(R.plurals.journal_streak, streak.current, streak.current)
        Text(now, color = Ink.Primary, style = TypeScale.TitleL.merge(TypeScale.Number))
        val line = facts(
            if (streak.current > 0 && !streak.readToday) ui(R.string.journal_keep) else null,
            ui(R.string.journal_longest, daysText(streak.longest)),
        )
        Text(line?.read().orEmpty(), color = Ink.Secondary, style = TypeScale.Body)
    }
}

// ---- the calendar ---------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Calendar(data: JournalData, today: Long) {
    val thisMonth = YearMonth.from(LocalDate.ofEpochDay(today))
    val firstMonth = remember(data, today) { YearMonth.from(data.firstDay(today)) }
    // (The one of the console's country, whatever the language of the app.)
    val context = LocalContext.current
    val firstDay = remember(context) { WeekFields.of(AppLanguage.ofConsole(context).first()).firstDayOfWeek }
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
            date(month.atDay(1), "yMMMM").read().capital(), stringResource(R.string.journal_month_before), stringResource(R.string.journal_month_after),
            back = month > firstMonth, forward = month < thisMonth,
        ) { go(month.plusMonths(it.toLong())) }
    }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(view), verticalArrangement = Arrangement.spacedBy(CellGap)) {
        // Over the grid, so that it is still in view while the gamepad goes down the weeks.
        Text(daySummary(chosen, data.day(chosen), today).read().capital(), Modifier.padding(vertical = 2.dp), color = Ink.Primary, style = TypeScale.Label.merge(TypeScale.Number))
        Row(Modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(CellGap)) {
            grid.weekDays.forEach {
                Text(it.getDisplayName(TextStyle.NARROW_STANDALONE, appLocale()), Modifier.width(DayCell), color = Ink.Tertiary, style = TypeScale.Caption, textAlign = TextAlign.Center)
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
        JournalRow(e.title, facts(figures(e.millis, e.pages), if (e.finished) ui(R.string.journal_finished) else null)!!.read())
    }
}

/** A day of the calendar. The gamepad only has to be on it to choose it. */
@Composable
private fun Day(day: Long, number: Int, total: JournalTotal, today: Long, chosen: Boolean, onFocus: (Long) -> Unit, onChoose: (Long) -> Unit) {
    if (day > today) {
        Box(Modifier.size(DayCell).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { DayNumber(number, Ink.Disabled) }
        return
    }
    val spoken = spokenDay(day, total).read()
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
                contentDescription = spoken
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
            if (year == thisYear) stringResource(R.string.journal_year_so_far, "$year") else "$year", stringResource(R.string.journal_year_before), stringResource(R.string.journal_year_after),
            back = year > firstYear, forward = year < thisYear,
        ) { year += it }
    }
    YearTiles(review)
    if (review.daysRead == 0) {
        HelpText(stringResource(R.string.journal_year_empty, "$year"))
        return
    }
    MonthBars(review.months)
    review.bestMonth?.let { JournalRow(stringResource(R.string.journal_best_month), facts(plain(monthName(it, TextStyle.FULL_STANDALONE).capital()), readingTime(review.months[it - 1]))!!.read()) }
    JournalRow(stringResource(R.string.journal_longest_streak), daysText(review.longestStreak).read())
    review.mostRead?.let { (title, millis) -> JournalRow(title, readingTime(millis).read(), over = stringResource(R.string.journal_most_read)) }

    SectionTitle(stringResource(R.string.finished), Modifier.padding(top = 8.dp))
    if (review.finished.isEmpty()) HelpText(stringResource(R.string.journal_none_finished))
    review.finished.take(FINISHED_SHOWN).forEach { (day, title) -> JournalRow(title, date(LocalDate.ofEpochDay(day), "yMMMd").read()) }
    val more = review.finished.size - FINISHED_SHOWN
    if (more > 0) HelpText(pluralStringResource(R.plurals.journal_more, more, more))
}

@Composable
private fun YearTiles(review: YearReview) {
    val tiles = listOf(
        // A long time goes on two lines after its hours.
        readingTime(review.total.millis).read().replace(AfterNumber, "\u00A0") to R.string.journal_time,
        "${review.total.pages}" to R.string.read_pages,
        "${review.total.finished}" to R.string.finished,
        "${review.daysRead}" to R.string.journal_days_read,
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
                            Text(stringResource(label), color = Ink.Secondary, style = TypeScale.Caption)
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
    val parts = months.withIndex().filter { it.value > 0 }.map { (i, ms) -> monthName(i + 1, TextStyle.FULL_STANDALONE) + " " + readingTime(ms).read() }
    val spoken = stringResource(R.string.journal_by_month, parts.joinToString())
    Row(
        Modifier
            .fillMaxWidth()
            .focusClick(SettingShape) {}
            .clearAndSetSemantics { contentDescription = spoken }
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
                Text(monthName(i + 1, TextStyle.NARROW_STANDALONE), color = Ink.Tertiary, style = TypeScale.Caption, maxLines = 1, softWrap = false)
            }
        }
    }
}

// ---- texts and rows -------------------------------------------------------------------------------

/** The space after a number, where a time must not be cut. */
private val AfterNumber = Regex("(?<=\\d) ")

/** Most languages write the names of months and days without a capital: one at the start of a line. */
@Composable
private fun String.capital(): String {
    val locale = appLocale()
    return replaceFirstChar { it.titlecase(locale) }
}

@Composable
private fun monthName(month: Int, style: TextStyle): String = java.time.Month.of(month).getDisplayName(style, appLocale())

private fun daysText(n: Int) = uiCount(R.plurals.journal_days, n)

private fun figures(millis: Long, pages: Int): UiText = facts(readingTime(millis), pagesText(pages))!!

private fun pagesText(n: Int) = uiCount(R.plurals.pages, n)

private fun finishedText(n: Int) = if (n == 0) null else uiCount(R.plurals.journal_n_finished, n)

/** "Tue 3 Nov · 45 min · 20 pages". */
private fun daySummary(day: Long, t: JournalTotal, today: Long): UiText {
    val date = if (day == today) ui(R.string.journal_today) else date(LocalDate.ofEpochDay(day), "EEEMMMd")
    return facts(date, if (t.read) figures(t.millis, t.pages) else ui(R.string.journal_nothing_day))!!
}

/** "3 November, 45 min, 20 pages, 1 finished", for the screen reader. */
private fun spokenDay(day: Long, t: JournalTotal): UiText {
    val date = date(LocalDate.ofEpochDay(day), "MMMMd")
    return (if (!t.read) facts(date, ui(R.string.journal_nothing_day), between = ", ")
    else facts(date, readingTime(t.millis), pagesText(t.pages), finishedText(t.finished), between = ", "))!!
}

@Composable
private fun TotalRow(label: String, t: JournalTotal) =
    JournalRow(label, facts(readingTime(t.millis), pagesText(t.pages), finishedText(t.finished))!!.read())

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
