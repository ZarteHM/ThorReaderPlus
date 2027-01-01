package dev.thorreader.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.facts
import dev.thorreader.app.opds.Downloads
import dev.thorreader.app.opds.Downloads.State
import dev.thorreader.app.percent
import dev.thorreader.app.plain
import dev.thorreader.app.read

/** The Downloads screen: every download from the catalogs, with its progress, size and speed. */
@Composable
fun DownloadsPanel() {
    val app = ThorApp.instance
    val d = app.downloads
    fun close() { d.screenOpen = false }
    DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
    }
    val jobs = d.jobs.toList()
    val running = jobs.filter { it.state == State.RUNNING }
    val waiting = jobs.count { it.state == State.QUEUED }
    // A second press isn't meant for what has just come under it: the panel itself, or a row that moved.
    val guard = remember { SettleGuard() }
    remember(jobs.map { it.key }) { guard.moved() }
    // Where the gamepad starts, chosen once: what is coming in, else "Clear finished" (nothing to clear: Close).
    val start = remember { jobs.firstOrNull { it.active }?.key }
    val startOnClear = remember { start == null && jobs.isNotEmpty() }
    PopupPanel(::close, maxWidth = 640.dp, Modifier.settling(guard)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            PanelHeader(stringResource(R.string.downloads), ::close, startOnClose = jobs.isEmpty())
            Text(
                Downloads.summary(running.size, waiting, running.sumOf { it.speed }).read(),
                color = Ink.Secondary, style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 1,
            )
        }
        if (jobs.isEmpty()) Text(
            stringResource(R.string.downloads_none),
            color = Ink.Tertiary, style = TypeScale.Caption, modifier = Modifier.padding(16.dp),
        ) else {
            val list = rememberLazyListState(jobs.indexOfFirst { it.key == start }.let { if (it > 2) it - 1 else 0 })
            KeepRingInView(before = 14.dp, after = 14.dp) {
                LazyColumn(
                    Modifier.weight(1f, fill = false), list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(jobs, key = { it.key }) { DownloadRow(it, if (it.key == start) Modifier.panelStart() else Modifier) }
                }
            }
        }
        val active = jobs.any { it.active }
        val finished = jobs.any { !it.active }
        // (Dimmed rather than gone: the gamepad stays on the one it pressed. And not at once when they light up.)
        val cancelSoon = rememberTooSoon(active)
        val clearSoon = rememberTooSoon(finished)
        PanelFooter {
            GlassButton(stringResource(R.string.cancel_all), icon = ThorIcons.Close, enabled = active) { if (!cancelSoon()) jobs.filter { it.active }.forEach(d::cancel) }
            Spacer(Modifier.weight(1f))
            GlassButton(stringResource(R.string.clear_finished), if (startOnClear) Modifier.panelStart() else Modifier, ThorIcons.Trash, enabled = finished) { if (!clearSoon()) d.clearFinished() }
        }
    }
}

/** What a row's round button does. */
private enum class RowAct(@StringRes val label: Int) { CANCEL(R.string.cancel), RETRY(R.string.retry), DONE(R.string.download_done), NONE(R.string.cant_retry) }

@Composable
private fun DownloadRow(j: Downloads.Job, here: Modifier) {
    val d = ThorApp.instance.downloads
    val act = when {
        j.active -> RowAct.CANCEL
        j.canRetry -> RowAct.RETRY
        j.state == State.DONE -> RowAct.DONE
        else -> RowAct.NONE
    }
    // The button changes under the finger: the second press of a double one was meant for what it was.
    val tooSoon = rememberTooSoon(act)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).background(Surface.Row, RoundedCornerShape(Radius.Row)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Picture(j.picture)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(j.title, color = Ink.Primary, style = TypeScale.Body, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                facts(plain(j.source), Downloads.rowLine(j))!!.read(), color = if (j.state == State.FAILED) Ink.WarningOnRow else Ink.Secondary,
                style = TypeScale.Caption.merge(TypeScale.Number), maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            // (No bar when the size isn't known.)
            if (j.state == State.RUNNING && j.total > 0) ProgressLine(j.fraction, Modifier.padding(top = 1.dp).fillMaxWidth().height(3.dp))
        }
        RoundIconButton(
            when (act) {
                RowAct.CANCEL -> ThorIcons.Close
                RowAct.DONE -> ThorIcons.Check
                else -> ThorIcons.Refresh
            },
            stringResource(act.label), here, enabled = act == RowAct.CANCEL || act == RowAct.RETRY,
        ) {
            if (!tooSoon()) when (act) {
                RowAct.CANCEL -> d.cancel(j)
                RowAct.RETRY -> d.retry(j)
                else -> Unit
            }
        }
    }
}

/** The catalog's cover of the file, if it has one. */
@Composable
private fun Picture(p: Downloads.Picture?) {
    val widthPx = with(LocalDensity.current) { 32.dp.roundToPx() }
    val thumb by produceState<ImageBitmap?>(null, p) {
        value = p?.let { ThorApp.instance.catalogs.thumbnail(it.catalog, it.url, widthPx)?.asImageBitmap() }
    }
    Box(Modifier.size(32.dp, 48.dp).clip(RoundedCornerShape(Radius.CoverSmall)).background(Surface.Track), contentAlignment = Alignment.Center) {
        val img = thumb
        if (img != null) Image(img, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else ThorIcon(ThorIcons.Library, null, 16.dp, Ink.Tertiary)
    }
}

/** The library's top-bar badge while something downloads: the icon, "2 · 45 % · 3.1 MB/s" (tap: Downloads). */
@Composable
fun DownloadsBadge(modifier: Modifier = Modifier) {
    val d = ThorApp.instance.downloads
    val running = d.jobs.filter { it.state == State.RUNNING }
    val waiting = d.jobs.count { it.state == State.QUEUED }
    if (running.isEmpty() && waiting == 0) return
    val withSize = running.filter { it.total > 0 }
    val pct = if (withSize.isNotEmpty()) (withSize.sumOf { it.bytes } * 100 / withSize.sumOf { it.total }).toInt() else null
    val speed = running.sumOf { it.speed }
    val text = listOfNotNull(
        "${running.size + waiting}",
        pct?.let { percent(it).read() },
        speed.takeIf { it > 0 }?.let { Downloads.speed(it).read() },
    ).joinToString(" · ")
    TapTarget({ d.screenOpen = true }, modifier) { focused, pressed ->
        HouseBadge(text, Modifier.auroraFocus(focused, Radius.Pill, FocusRing.Outside, pressed = pressed, pressOver = true), libraryBar = true) {
            ThorIcon(ThorIcons.Downloads, stringResource(R.string.downloads), 12.dp)
        }
    }
}
