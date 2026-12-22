package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.opds.Downloads
import dev.thorreader.app.opds.Downloads.State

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
    val speed = running.sumOf { it.speed }
    OverlayPanel(
        // (Not on "Cancel all".)
        "Downloads", onClose = ::close, maxWidth = 720.dp, startOnClose = true,
        header = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    when {
                        running.isEmpty() && waiting == 0 -> "Nothing downloading."
                        else -> "${running.size} downloading" + (if (waiting > 0) " · $waiting waiting" else "") +
                            (if (speed > 0) " · ${Downloads.size(speed)}/s" else "")
                    },
                    color = HouseStyle.Subtle, fontSize = 14.sp, modifier = Modifier.weight(1f),
                )
                if (jobs.any { it.active }) Chip("Cancel all") { jobs.filter { it.active }.forEach(d::cancel) }
                if (jobs.any { !it.active }) Chip("Clear finished") { d.clearFinished() }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (jobs.isEmpty()) {
                Text(
                    "Downloads from your catalogs show here: from the catalog window, the Online shelf, a collection's " +
                        "missing volumes and automatic downloads.",
                    color = HouseStyle.Subtle, fontSize = 14.sp,
                )
            }
            jobs.forEach { j -> DownloadRow(j) }
        }
    }
}

@Composable
private fun DownloadRow(j: Downloads.Job) {
    val d = ThorApp.instance.downloads
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Surface.Row).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(j.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    j.source + " · " + Downloads.statusLine(j),
                    color = when (j.state) {
                        State.FAILED -> Ink.WarningOnRow
                        State.DONE -> Ink.Primary
                        else -> SubtleText
                    },
                    fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            when {
                j.active -> Chip("Cancel") { d.cancel(j) }
                j.canRetry -> Chip("Retry") { d.retry(j) }
            }
        }
        if (j.state == State.RUNNING) ProgressLine(j.fraction)
    }
}

/** A thin bar: [f] 0..1, or a short moving-less stripe when the size is unknown (f < 0). */
@Composable
private fun ProgressLine(f: Float) {
    Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(Surface.Track)) {
        Box(Modifier.fillMaxWidth(if (f < 0f) 0.15f else f.coerceAtLeast(0.01f)).height(4.dp).clip(RoundedCornerShape(50)).accentFill())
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
        pct?.let { "$it %" },
        speed.takeIf { it > 0 }?.let { "${Downloads.size(it)}/s" },
    ).joinToString(" · ")
    TapTarget({ d.screenOpen = true }, modifier) { focused, pressed ->
        HouseBadge(text, Modifier.auroraFocus(focused, Radius.Pill, FocusRing.Outside, pressed = pressed, pressOver = true)) {
            ThorIcon(ThorIcons.Downloads, "Downloads", 12.dp)
        }
    }
}
