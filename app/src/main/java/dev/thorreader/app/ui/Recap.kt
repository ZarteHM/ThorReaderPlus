package dev.thorreader.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.data.BookMark
import dev.thorreader.app.engine.FixedUnit
import dev.thorreader.app.engine.ReaderSession
import dev.thorreader.app.engine.SliceUnit
import dev.thorreader.app.engine.SlotSize
import dev.thorreader.app.previousPage
import dev.thorreader.app.recapFit
import dev.thorreader.app.recapMarks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Touch is handled by the window so a swipe cannot reach the page behind the card. */
@Composable
internal fun Recap(session: ReaderSession, days: Int, mode: ReadingMode) {
    val p = session.pagination ?: return
    val index = session.shownIndex
    val previous = previousPage(p.views, index)
    val chapter = p.labelAt(index)?.takeIf { it.isNotBlank() }?.let { chapterTitle(session, it) }
    val slice = previous as? SliceUnit
    val lines by produceState<String?>(null, p.layoutId, slice) {
        // The layout can publish the previous chapter after the card is already on screen.
        if (slice != null) value = session.recapLines(slice, p.layoutId)
    }
    val image by produceState<Bitmap?>(null, previous) {
        if (previous is FixedUnit) value = session.thumb(p, previous, SlotSize(816, 400))
    }
    val marks = session.marks
    val notes by produceState<List<BookMark>>(emptyList(), marks) {
        if (session.reflowable) value = withContext(Dispatchers.Default) { recapMarks(marks) }
    }

    val shade = if (mode == ReadingMode.TOP) Color.Black else Color.Black.copy(alpha = 0.6f)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(shade).padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Reserve the footer and all block gaps before sharing the rest between the text and notes.
        val scale = LocalDensity.current.fontScale
        val labels = (if (lines != null || image != null) 1 else 0) + (if (notes.isNotEmpty()) 1 else 0)
        val gaps = 1 + labels + (if (chapter != null) 1 else 0)
        val footer = maxOf(17f, TypeScale.Caption.lineHeight.value * scale)
        val room = (maxHeight.value - 32 - 12 * gaps - footer) / scale
        val body = TypeScale.Body.lineHeight.value
        val caption = TypeScale.Caption.lineHeight.value
        val headings = TypeScale.Title.lineHeight.value + caption +
            (if (chapter != null) 2 * body else 0f) +
            labels * TypeScale.LabelS.lineHeight.value
        // Two lines for the quote, and two more only where there is a note.
        val heights = notes.map { 2 * TypeScale.Label.lineHeight.value + if (it.note.isNullOrBlank()) 0f else 2 * caption }
        val fit = recapFit(room - headings, heights, lines != null, body)
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth()
                .glassPanel(GlassKind.Opaque, RoundedCornerShape(Radius.Panel)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column {
                RecapText(stringResource(R.string.recap_title), TypeScale.Title)
                RecapText(pluralStringResource(R.plurals.recap_ago, days, days), TypeScale.Caption, Ink.Secondary)
            }
            if (chapter != null) RecapText(chapter, TypeScale.Body, max = 2)
            lines?.let {
                Column {
                    RecapText(stringResource(R.string.recap_last_lines), TypeScale.LabelS, Ink.Secondary)
                    LastLines(it, fit.lines)
                }
            }
            image?.let { bitmap ->
                Column(Modifier.fillMaxWidth()) {
                    RecapText(stringResource(R.string.recap_last_page), TypeScale.LabelS, Ink.Secondary)
                    val height = ((room - headings) * scale).coerceIn(1f, 200f).dp
                    Image(
                        bitmap.asImageBitmap(), null,
                        Modifier.align(Alignment.CenterHorizontally).heightIn(max = height)
                            .aspectRatio(bitmap.width.toFloat() / bitmap.height).clip(RoundedCornerShape(6.dp)),
                    )
                }
            }
            if (notes.isNotEmpty()) {
                Column {
                    RecapText(stringResource(R.string.recap_notes), TypeScale.LabelS, Ink.Secondary)
                    notes.take(fit.highlights).forEach { mark ->
                        mark.quote?.let { RecapText(it, TypeScale.Label, max = 2) }
                        mark.note?.takeIf { it.isNotBlank() }?.let { RecapText(it, TypeScale.Caption, Ink.Secondary, 2) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                PadGlyph(PadButton.B)
                RecapText(stringResource(R.string.close), TypeScale.Caption, Ink.Tertiary)
            }
        }
    }
}

@Composable
private fun RecapText(text: String, style: TextStyle, color: Color = Ink.Primary, max: Int = 1) {
    Text(text, style = style, color = color, maxLines = max, overflow = TextOverflow.Ellipsis)
}

/** Multiline ellipsis normally drops the end. Keep the final words even with a wide font. */
@Composable
private fun LastLines(text: String, rows: Int) {
    val measure = rememberTextMeasurer()
    BoxWithConstraints {
        val width = constraints.maxWidth
        val tail = remember(text, rows, width, measure) {
            var rest = text
            while (rest.isNotEmpty()) {
                val layout = measure.measure("… $rest", TypeScale.Body, constraints = Constraints(maxWidth = width))
                if (layout.lineCount <= rows) break
                val start = layout.getLineStart(layout.lineCount - rows)
                val word = layout.getWordBoundary(start)
                val cut = if (word.start < start) word.end else start
                rest = rest.drop((cut - 2).coerceAtLeast(1)).trimStart()
            }
            "… $rest"
        }
        RecapText(tail, TypeScale.Body, max = rows)
    }
}
