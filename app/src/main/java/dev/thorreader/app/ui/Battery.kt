package dev.thorreader.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.percent
import dev.thorreader.app.read

/** Battery level 0..100 and whether it's charging. */
data class BatteryState(val percent: Int, val charging: Boolean) {
    /** Below 20% and not charging: shown in the warning colour. */
    val low: Boolean get() = percent < LOW_PERCENT && !charging

    companion object {
        const val LOW_PERCENT = 20

        fun from(i: Intent?): BatteryState? {
            i ?: return null
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level < 0 || scale <= 0) return null
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL ||
                i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            return BatteryState((100 * level / scale).coerceIn(0, 100), charging)
        }
    }
}

/**
 * The battery level, read only while this is on screen (it lives in the reader menu): the
 * sticky ACTION_BATTERY_CHANGED intent gives the current value at once, and the receiver
 * hears changes until the menu closes. No polling, nothing registered while reading.
 */
@Composable
fun rememberBattery(): BatteryState? {
    val context = LocalContext.current.applicationContext
    var state by remember { mutableStateOf<BatteryState?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                BatteryState.from(i)?.let { state = it }
            }
        }
        // System broadcast; registering returns the sticky (current) value straight away.
        val sticky = context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        BatteryState.from(sticky)?.let { state = it }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return state
}

/** Where the charge is drawn inside [ThorIcons.Battery], on its 24 x 24 grid. Pure, unit-tested. */
object BatteryFill {
    const val LEFT = 4.5f
    const val TOP = 9.5f
    const val HEIGHT = 5f
    /** A full battery: as far from the outline on the right as on the left. */
    const val FULL_WIDTH = 13f

    /** The bar's width for [percent]; a battery that isn't empty always shows a little. */
    fun width(percent: Int): Float = if (percent <= 0) 0f else (FULL_WIDTH * percent.coerceAtMost(100) / 100f).coerceAtLeast(1f)
}

/**
 * [ThorIcons.Battery] filled to [level] (0..100), with a lightning bolt while [charging]. The
 * shapes are made again only when the size or the level changes.
 */
@Composable
fun BatteryIcon(level: Int, tint: Color, modifier: Modifier = Modifier, size: Dp = 24.dp, charging: Boolean = false) {
    ThorIcon(
        ThorIcons.Battery, if (charging) stringResource(R.string.charging) else null, size, tint,
        modifier.drawWithCache {
            val u = this.size.minDimension / 24f
            val fill = Size(BatteryFill.width(level) * u, BatteryFill.HEIGHT * u)
            // A small bolt in the middle of the body, dark-edged so it shows over the fill.
            val bolt = if (!charging) null else Path().apply {
                val cx = 11f * u
                val cy = 12f * u
                val b = 5f * u
                moveTo(cx + b * 0.15f, cy - b)
                lineTo(cx - b * 0.55f, cy + b * 0.15f)
                lineTo(cx - b * 0.05f, cy + b * 0.15f)
                lineTo(cx - b * 0.2f, cy + b)
                lineTo(cx + b * 0.55f, cy - b * 0.15f)
                lineTo(cx + b * 0.05f, cy - b * 0.15f)
                close()
            }
            val edge = Stroke(2.2f * u)
            onDrawWithContent {
                drawContent()
                drawRoundRect(tint, Offset(BatteryFill.LEFT * u, BatteryFill.TOP * u), fill, CornerRadius(u))
                if (bolt != null) {
                    drawPath(bolt, Ink.Base, style = edge)
                    drawPath(bolt, Accent)
                }
            }
        },
    )
}

/** The battery icon, then the percentage: quiet, like the clock next to it; the warning colour below 20% when not charging. */
@Composable
fun BatteryIndicator(b: BatteryState, modifier: Modifier = Modifier) {
    val color = if (b.low) HouseStyle.Warning else Ink.Tertiary
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BatteryIcon(b.percent, color, size = 16.dp, charging = b.charging)
        Text(percent(b.percent).read(), color = color, style = TypeScale.Caption.merge(TypeScale.Number))
    }
}
