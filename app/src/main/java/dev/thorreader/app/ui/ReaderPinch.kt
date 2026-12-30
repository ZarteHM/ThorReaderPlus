package dev.thorreader.app.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import dev.thorreader.app.Settings
import dev.thorreader.app.ThorApp
import dev.thorreader.app.engine.ReaderSession
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun pinchedPoints(start: Float, scale: Float) =
    (start * scale).coerceIn(Settings.MIN_FONT_PT, Settings.MAX_FONT_PT).roundToInt()

internal fun ReaderSession.canPinch(): Boolean =
    ThorApp.instance.menuScreen == null && !marksPanel.open && words.editing == null && !scrubbing && scrubScreen == null

/** Take the whole gesture from the second finger until both lift, even across two page slots. */
internal fun Modifier.readerPinch(
    key: Any,
    start: (Offset) -> Unit,
    change: (Float, Offset) -> Unit,
    finish: () -> Unit,
    pan: ((Float) -> Boolean)? = null,
) = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown(false, PointerEventPass.Initial)
        var span = 0f
        var panning = false
        var vertical = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val fingers = event.changes.filter { it.pressed }
            if (fingers.size >= 2) {
                val a = fingers[0].position
                val b = fingers[1].position
                val centre = (a + b) / 2f
                val distance = (a - b).getDistance().coerceAtLeast(1f)
                if (span == 0f) {
                    span = distance
                    start(centre)
                } else change(distance / span, centre)
            } else if (pan != null && span == 0f && !vertical && fingers.size == 1) {
                val finger = fingers.first()
                val delta = finger.position - down.position
                if (!panning && delta.getDistance() > viewConfiguration.touchSlop) {
                    vertical = abs(delta.y) >= abs(delta.x)
                    if (!vertical) panning = pan(delta.x)
                } else if (panning) pan(finger.position.x - finger.previousPosition.x)
            }
            if (span > 0f || panning) event.changes.forEach { it.consume() }
            if (fingers.isEmpty()) {
                if (span > 0f) finish()
                break
            }
        }
    }
}
