package dev.thorreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.engine.StreamLogic
import dev.thorreader.app.opds.Catalogs
import dev.thorreader.app.opds.StreamPages
import dev.thorreader.app.read
import kotlinx.coroutines.delay

/** A page that comes at once shows no badge. */
private const val LOADING_AFTER_MS = 400L
private val ErrorPanel = Color(0xE0141414)

/** In the place of a page still to come from its catalog: that it is loading, or why it didn't come. */
@Composable
internal fun StreamCell(pages: StreamPages, page: Int, modifier: Modifier = Modifier) {
    if (pages.has(page)) return // about to be drawn
    val error = pages.error(page)
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (error != null) return@Box PageFailed(page, error) { pages.retry() }
        var late by remember(page) { mutableStateOf(false) }
        LaunchedEffect(page) {
            delay(LOADING_AFTER_MS)
            late = true
        }
        if (late) HouseBadge(StreamLogic.loading(page).read(), maxLines = 4)
    }
}

/** A does the same as its button ([dev.thorreader.app.ThorApp.handleKey]): the gamepad stays on the pages. */
@Composable
private fun PageFailed(page: Int, why: UiText, onRetry: () -> Unit) = Column(
    Modifier.padding(16.dp).widthIn(max = 360.dp).background(ErrorPanel, HouseStyle.PanelShape).padding(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
) {
    Text(StreamLogic.failed(page).read(), color = Ink.Primary, style = TypeScale.TitleS, textAlign = TextAlign.Center)
    Text(Catalogs.besideRetry(why).read(), color = Ink.Warning, style = TypeScale.Body, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
    PrimaryButton(stringResource(R.string.try_again), Modifier.focusProperties { canFocus = false }, ThorIcons.Refresh, PadButton.A, onClick = onRetry)
}
