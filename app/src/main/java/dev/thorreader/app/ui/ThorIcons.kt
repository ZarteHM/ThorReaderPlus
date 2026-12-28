package dev.thorreader.app.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The app's own icons (Aurora): a 24 x 24 grid, 1.9 rounded strokes, and "duotone" parts filled at
 * 28 %. Drawn in black and tinted where they're shown ([ThorIcon]); the tint keeps the 28 %.
 * Each is built once, at first use. Never auto-mirrored: a right-to-left book turns its pages the
 * other way, not the app's arrows.
 */
object ThorIcons {
    /** Library shelf, "Close book". */
    val Library: ImageVector by lazy {
        icon("Library") {
            d("M4.5,4H7A1,1 0 0 1 8,5V19A1,1 0 0 1 7,20H4.5A1,1 0 0 1 3.5,19V5A1,1 0 0 1 4.5,4Z")
            s("M11,4H13.5A1,1 0 0 1 14.5,5V19A1,1 0 0 1 13.5,20H11A1,1 0 0 1 10,19V5A1,1 0 0 1 11,4Z")
            s("M16.2 5.6l3.3-.9 2.8 14.2-3.3.9z")
        }
    }

    /** Completed shelf, finished. */
    val Completed: ImageVector by lazy {
        icon("Completed") {
            d("M3,12a9,9 0 1,0 18,0a9,9 0 1,0 -18,0Z")
            s("M8 12.4l2.8 2.8 5.4-5.6")
        }
    }

    /** Online shelf, catalogs. */
    val Online: ImageVector by lazy {
        icon("Online") {
            s("M3,12a9,9 0 1,0 18,0a9,9 0 1,0 -18,0Z")
            d("M8.2,12a3.8,9 0 1,0 7.6,0a3.8,9 0 1,0 -7.6,0Z")
            s("M3.6 9h16.8M3.6 15h16.8")
        }
    }

    /** On a cover: read from its catalog, not on the console. */
    val Cloud: ImageVector by lazy {
        icon("Cloud") {
            d("M7 18h10a4 4 0 0 0 .5-8A6 6 0 0 0 6 9.5 4.3 4.3 0 0 0 7 18Z")
        }
    }

    /** Downloads screen and badge. */
    val Downloads: ImageVector by lazy {
        icon("Downloads") {
            s("M12 3.5v11M7.5 10l4.5 4.5 4.5-4.5")
            s("M4.5 16.5v2A1.5 1.5 0 0 0 6 20h12a1.5 1.5 0 0 0 1.5-1.5v-2")
        }
    }

    /** Settings. */
    val Settings: ImageVector by lazy {
        icon("Settings") {
            s("M6 3.5v5.5M6 13v7.5M12 3.5v9.5M12 17v3.5M18 3.5v3.5M18 11v9.5")
            d("M4,11a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z M10,15a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z M16,9a2,2 0 1,0 4,0a2,2 0 1,0 -4,0Z")
        }
    }

    /** Back, "Back to page"; the keyboard's cursor keys (turned with [mirrored] for "right"). */
    val Back: ImageVector by lazy {
        icon("Back") {
            s("M14.5 5.5L8 12l6.5 6.5")
        }
    }

    /** Close, Cancel. */
    val Close: ImageVector by lazy {
        icon("Close") {
            s("M6.5 6.5l11 11M17.5 6.5l-11 11")
        }
    }

    /** A menu of more options. */
    val More: ImageVector by lazy {
        icon("More") {
            f("M3.55,12a1.95,1.95 0 1,0 3.9,0a1.95,1.95 0 1,0 -3.9,0Z M10.05,12a1.95,1.95 0 1,0 3.9,0a1.95,1.95 0 1,0 -3.9,0Z M16.55,12a1.95,1.95 0 1,0 3.9,0a1.95,1.95 0 1,0 -3.9,0Z")
        }
    }

    /** Opens a menu or a fold; turned a quarter ([folded]) while closed. */
    val ChevronDown: ImageVector by lazy {
        icon("ChevronDown") {
            s("M7 10l5 5 5-5")
        }
    }

    /** Search. */
    val Search: ImageVector by lazy {
        icon("Search") {
            d("M4,10.5a6.5,6.5 0 1,0 13,0a6.5,6.5 0 1,0 -13,0Z")
            s("M15.3 15.3l5.2 5.2")
        }
    }

    /** Filters. */
    val Filter: ImageVector by lazy {
        icon("Filter") {
            s("M4 6h16M7 12h10M10 18h4")
        }
    }

    /** Sort. */
    val Sort: ImageVector by lazy {
        icon("Sort") {
            s("M7 4.5v15M4 16.5l3 3 3-3M13 7h7M13 12h5M13 17h2.5")
        }
    }

    /** Cover flow view. */
    val ViewFlow: ImageVector by lazy {
        icon("ViewFlow") {
            d("M9.7,4.5H14.3A1.2,1.2 0 0 1 15.5,5.7V18.3A1.2,1.2 0 0 1 14.3,19.5H9.7A1.2,1.2 0 0 1 8.5,18.3V5.7A1.2,1.2 0 0 1 9.7,4.5Z")
            s("M5.5 6.5L2.8 7.6v8.8l2.7 1.1zM18.5 6.5l2.7 1.1v8.8l-2.7 1.1z")
        }
    }

    /** Grid view. */
    val ViewGrid: ImageVector by lazy {
        icon("ViewGrid") {
            d("M5.5,4H9A1.5,1.5 0 0 1 10.5,5.5V9A1.5,1.5 0 0 1 9,10.5H5.5A1.5,1.5 0 0 1 4,9V5.5A1.5,1.5 0 0 1 5.5,4Z")
            s("M15,4H18.5A1.5,1.5 0 0 1 20,5.5V9A1.5,1.5 0 0 1 18.5,10.5H15A1.5,1.5 0 0 1 13.5,9V5.5A1.5,1.5 0 0 1 15,4Z")
            s("M5.5,13.5H9A1.5,1.5 0 0 1 10.5,15V18.5A1.5,1.5 0 0 1 9,20H5.5A1.5,1.5 0 0 1 4,18.5V15A1.5,1.5 0 0 1 5.5,13.5Z")
            s("M15,13.5H18.5A1.5,1.5 0 0 1 20,15V18.5A1.5,1.5 0 0 1 18.5,20H15A1.5,1.5 0 0 1 13.5,18.5V15A1.5,1.5 0 0 1 15,13.5Z")
        }
    }

    /** List view, "Scroll". */
    val ViewList: ImageVector by lazy {
        icon("ViewList") {
            d("M4.5,4.5H6.5A1,1 0 0 1 7.5,5.5V8.5A1,1 0 0 1 6.5,9.5H4.5A1,1 0 0 1 3.5,8.5V5.5A1,1 0 0 1 4.5,4.5Z")
            s("M4.5,14.5H6.5A1,1 0 0 1 7.5,15.5V18.5A1,1 0 0 1 6.5,19.5H4.5A1,1 0 0 1 3.5,18.5V15.5A1,1 0 0 1 4.5,14.5Z")
            s("M11 6h9.5M11 9h6M11 16h9.5M11 19h6")
        }
    }

    /** Add. */
    val Add: ImageVector by lazy {
        icon("Add") {
            s("M12 5v14M5 12h14")
        }
    }

    /** The language of the app. */
    val Globe: ImageVector by lazy {
        icon("Globe") {
            d("M3,12a9,9 0 1,0 18,0a9,9 0 1,0 -18,0Z")
            s("M3 12h18M12 3c2.6 2.5 3.9 5.5 3.9 9c0 3.5-1.3 6.5-3.9 9M12 3c-2.6 2.5-3.9 5.5-3.9 9c0 3.5 1.3 6.5 3.9 9")
        }
    }

    /** Inspect, series info. */
    val Info: ImageVector by lazy {
        icon("Info") {
            d("M3,12a9,9 0 1,0 18,0a9,9 0 1,0 -18,0Z")
            s("M12 11v5.5M12 7.6v.1")
        }
    }

    /** Edit info. */
    val Edit: ImageVector by lazy {
        icon("Edit") {
            d("M4.5 19.5l1-4.2L15.8 5a2 2 0 0 1 2.9 0l.3.3a2 2 0 0 1 0 2.9L8.7 18.5z")
            s("M13.8 7l3.2 3.2")
        }
    }

    /** Refresh, reset, try again. */
    val Refresh: ImageVector by lazy {
        icon("Refresh") {
            s("M19.5 12a7.5 7.5 0 1 1-2.2-5.3")
            s("M19.5 4v4h-4")
        }
    }

    /** Remove, clear. */
    val Trash: ImageVector by lazy {
        icon("Trash") {
            s("M4.5 7h15M9.5 7V4.5h5V7")
            d("M6.5 7l1 13h9l1-13")
            s("M10 11v5.5M14 11v5.5")
        }
    }

    /** Read, "Pages". */
    val Read: ImageVector by lazy {
        icon("Read") {
            d("M12 6.5C9.5 4.8 6.5 4.5 3 5.2v13.3c3.5-.7 6.5-.4 9 1.3 2.5-1.7 5.5-2 9-1.3V5.2c-3.5-.7-6.5-.4-9 1.3z")
            s("M12 6.5v13.3")
        }
    }

    /** Bookmark. */
    val Bookmark: ImageVector by lazy {
        icon("Bookmark") {
            d("M6.5 3.8h11v16.5L12 16.4l-5.5 3.9z")
        }
    }

    /** Chapters. */
    val Contents: ImageVector by lazy {
        icon("Contents") {
            s("M4 6h1.5M9 6h11M4 12h1.5M9 12h11M4 18h1.5M9 18h7")
        }
    }

    /** Go to page. */
    val GoToPage: ImageVector by lazy {
        icon("GoToPage") {
            d("M6 3.5h8l4.5 4.5v12.5H6z")
            s("M14 3.5V8h4.5M9 14.5h6.5M13.5 12l2.5 2.5-2.5 2.5")
        }
    }

    /** Text size. */
    val TextSize: ImageVector by lazy {
        icon("TextSize") {
            s("M3 18.5L7.5 6l4.5 12.5M4.6 14.2h5.8")
            s("M14.2 11.8c.7-.9 1.7-1.3 2.9-1.3 1.9 0 3 1 3 2.9v5.1M20.1 14.9c-1.2-.3-5.9-.6-5.9 1.9 0 2.2 4.2 1.9 5.9-.6")
        }
    }

    /** Margins. */
    val Margins: ImageVector by lazy {
        icon("Margins") {
            f("M8.5,3.5H15.5V20.5H8.5Z", alpha = DUOTONE)
            s("M6,3.5H18A2,2 0 0 1 20,5.5V18.5A2,2 0 0 1 18,20.5H6A2,2 0 0 1 4,18.5V5.5A2,2 0 0 1 6,3.5Z")
            s("M8.5 3.5v17M15.5 3.5v17")
        }
    }

    /** Page theme. */
    val PageTheme: ImageVector by lazy {
        icon("PageTheme") {
            s("M3.5,12a8.5,8.5 0 1,0 17,0a8.5,8.5 0 1,0 -17,0Z")
            d("M12 3.5a8.5 8.5 0 0 1 0 17z", fillAlpha = 0.8f)
        }
    }

    /** Reading mode. */
    val Mode: ImageVector by lazy {
        icon("Mode") {
            d("M6.1,3H17.9A1.6,1.6 0 0 1 19.5,4.6V9.9A1.6,1.6 0 0 1 17.9,11.5H6.1A1.6,1.6 0 0 1 4.5,9.9V4.6A1.6,1.6 0 0 1 6.1,3Z")
            s("M8.1,13H15.9A1.6,1.6 0 0 1 17.5,14.6V19.4A1.6,1.6 0 0 1 15.9,21H8.1A1.6,1.6 0 0 1 6.5,19.4V14.6A1.6,1.6 0 0 1 8.1,13Z")
        }
    }

    /** Swap screens. */
    val SwapScreens: ImageVector by lazy {
        icon("SwapScreens") {
            s("M7.5 4v14M4.5 15l3 3 3-3M16.5 20V6M13.5 9l3-3 3 3")
        }
    }

    /** Save page. */
    val SavePage: ImageVector by lazy {
        icon("SavePage") {
            d("M6.2,4H17.8A2.2,2.2 0 0 1 20,6.2V17.8A2.2,2.2 0 0 1 17.8,20H6.2A2.2,2.2 0 0 1 4,17.8V6.2A2.2,2.2 0 0 1 6.2,4Z")
            s("M4.5 16.5L9 12l3.5 3.5L15 13l4.5 4.5")
            s("M7.5,9a1.5,1.5 0 1,0 3,0a1.5,1.5 0 1,0 -3,0Z")
        }
    }

    /** Picture: its borders and colours. */
    val Picture: ImageVector by lazy {
        icon("Picture") {
            f("M7,7H17V17H7Z", alpha = DUOTONE)
            s("M7 3v14h14M3 7h14v14")
        }
    }

    /** Previous chapter. */
    val PrevChapter: ImageVector by lazy {
        icon("PrevChapter") {
            s("M6 5.5v13")
            d("M18.5 5.5L9.5 12l9 6.5z")
        }
    }

    /** Next chapter. */
    val NextChapter: ImageVector by lazy {
        icon("NextChapter") {
            s("M18 5.5v13")
            d("M5.5 5.5l9 6.5-9 6.5z")
        }
    }

    /** Read-aloud books: listen, play, pause, back to the sentence being read. */
    val Listen: ImageVector by lazy {
        icon("Listen") {
            s("M4 15v-3a8 8 0 0 1 16 0v3")
            d("M5,14H6.5A1.5,1.5 0 0 1 8,15.5V18.5A1.5,1.5 0 0 1 6.5,20H6A2,2 0 0 1 4,18V15A1,1 0 0 1 5,14Z")
            d("M17.5,14H19A1,1 0 0 1 20,15V18A2,2 0 0 1 18,20H17.5A1.5,1.5 0 0 1 16,18.5V15.5A1.5,1.5 0 0 1 17.5,14Z")
        }
    }
    val Play: ImageVector by lazy { icon("Play") { d("M7.5 5.5l11 6.5-11 6.5z") } }
    val Pause: ImageVector by lazy { icon("Pause") { s("M8.5 5.5v13M15.5 5.5v13") } }
    val BackToAudio: ImageVector by lazy {
        icon("BackToAudio") {
            s("M9 5.5L4.5 10 9 14.5")
            s("M4.5 10H14a5.5 5.5 0 0 1 5.5 5.5v2.5")
        }
    }

    /** Screen settings. */
    val Brightness: ImageVector by lazy {
        icon("Brightness") {
            d("M8.4,12a3.6,3.6 0 1,0 7.2,0a3.6,3.6 0 1,0 -7.2,0Z")
            s("M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6L7 7M17 17l1.4 1.4M5.6 18.4L7 17M17 7l1.4-1.4")
        }
    }

    /** Done, chosen, in the library. */
    val Check: ImageVector by lazy {
        icon("Check") {
            s("M5 12.5l4.5 4.5L19 7.5")
        }
    }

    /** Download one item. */
    val Download: ImageVector by lazy {
        icon("Download") {
            d("M3,12a9,9 0 1,0 18,0a9,9 0 1,0 -18,0Z")
            s("M12 7.5v8M8.5 12l3.5 3.5 3.5-3.5")
        }
    }

    /** Sync. */
    val Sync: ImageVector by lazy {
        icon("Sync") {
            s("M4.5 10a7.5 7.5 0 0 1 13.3-3.5M19.5 14a7.5 7.5 0 0 1-13.3 3.5")
            s("M18.5 3.5v3.6h-3.6M5.5 20.5v-3.6h3.6")
        }
    }

    /** The notebook: a spiral-bound one, with its lines. */
    val Notebook: ImageVector by lazy {
        icon("Notebook") {
            d("M8,3.5H17.3A2.2,2.2 0 0 1 19.5,5.7V18.3A2.2,2.2 0 0 1 17.3,20.5H8A2.2,2.2 0 0 1 5.8,18.3V5.7A2.2,2.2 0 0 1 8,3.5Z")
            s("M4 8h3.4M4 12h3.4M4 16h3.4")
            s("M11 9h5M11 13h3.5")
        }
    }

    /** The battery's outline; [BatteryIcon] adds the charge. */
    val Battery: ImageVector by lazy {
        icon("Battery") {
            s("M4.5,7.5H17.5A2,2 0 0 1 19.5,9.5V14.5A2,2 0 0 1 17.5,16.5H4.5A2,2 0 0 1 2.5,14.5V9.5A2,2 0 0 1 4.5,7.5Z")
            s("M21.5 10.5v3")
        }
    }
}

/** The fill of the duotone parts. */
private const val DUOTONE = 0.28f
private const val STROKE = 1.9f
private val Black = SolidColor(Color.Black)

/** The three kinds of layer an icon is made of. */
private class IconLayers(private val b: ImageVector.Builder) {
    /** Stroke only. */
    fun s(path: String) = add(path, stroke = true, fillAlpha = 0f)

    /** Stroke, and a light fill. */
    fun d(path: String, fillAlpha: Float = DUOTONE) = add(path, stroke = true, fillAlpha)

    /** Fill only. */
    fun f(path: String, alpha: Float = 1f) = add(path, stroke = false, alpha)

    private fun add(path: String, stroke: Boolean, fillAlpha: Float) {
        b.addPath(
            addPathNodes(path),
            fill = if (fillAlpha > 0f) Black else null,
            fillAlpha = fillAlpha,
            stroke = if (stroke) Black else null,
            strokeLineWidth = if (stroke) STROKE else 0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
}

private fun icon(name: String, layers: IconLayers.() -> Unit): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).also { IconLayers(it).layers() }.build()

/**
 * One of [ThorIcons] at [size] (16 hints and text chips, 18 chips, 20 rows, 22 bars, 24 tiles).
 * [description]: what it does, in English, when it stands alone; null next to a text that says it.
 */
@Composable
fun ThorIcon(icon: ImageVector, description: String?, size: Dp, tint: Color = Ink.Primary, modifier: Modifier = Modifier) =
    Icon(icon, description, modifier.size(size), tint)

/** Turned over left to right: [ThorIcons.Back] pointing right. */
val Modifier.mirrored: Modifier get() = scale(scaleX = -1f, scaleY = 1f)

/** [ThorIcons.ChevronDown] on a fold: down while [open], to the right while closed. */
fun Modifier.folded(open: Boolean): Modifier = if (open) this else rotate(-90f)
