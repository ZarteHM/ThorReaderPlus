package dev.thorreader.app

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import dev.thorreader.app.ui.BatteryFill
import dev.thorreader.app.ui.PadButton
import dev.thorreader.app.ui.ThorIcons
import dev.thorreader.app.assertEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aurora L1: every icon's path is readable and stays on its grid; the battery's fill. */
class ThorIconsTest {
    private val icons: List<ImageVector> = ThorIcons::class.java.methods
        .filter { it.returnType == ImageVector::class.java }
        .map { it.invoke(ThorIcons) as ImageVector }

    @Test
    fun allIconsAreThere() {
        assertEquals(43, icons.size)
        assertEquals("one name each", 43, icons.map { it.name }.toSet().size)
    }

    @Test
    fun everyIconStaysInsideItsGrid() {
        for (icon in icons) {
            assertEquals(24f, icon.viewportWidth, 0f)
            assertEquals(24f, icon.viewportHeight, 0f)
            assertFalse("a right-to-left system must not flip ${icon.name}", icon.autoMirror)
            val paths = icon.root.map { it as VectorPath }
            assertTrue(icon.name, paths.isNotEmpty())
            for (p in paths) {
                // The stroke is drawn around the line: half its width must fit too.
                val edge = p.strokeLineWidth / 2f
                for ((x, y) in points(p.pathData)) {
                    assertTrue("${icon.name}: $x, $y", x - edge >= 0f && x + edge <= 24f && y - edge >= 0f && y + edge <= 24f)
                }
            }
        }
    }

    /** Where each step of the path ends (the ends of arcs and curves, not their bulge). */
    private fun points(nodes: List<PathNode>): List<Pair<Float, Float>> {
        var x = 0f
        var y = 0f
        var startX = 0f
        var startY = 0f
        return nodes.map { n ->
            when (n) {
                is PathNode.MoveTo -> { x = n.x; y = n.y; startX = x; startY = y }
                is PathNode.RelativeMoveTo -> { x += n.dx; y += n.dy; startX = x; startY = y }
                is PathNode.LineTo -> { x = n.x; y = n.y }
                is PathNode.RelativeLineTo -> { x += n.dx; y += n.dy }
                is PathNode.HorizontalTo -> x = n.x
                is PathNode.RelativeHorizontalTo -> x += n.dx
                is PathNode.VerticalTo -> y = n.y
                is PathNode.RelativeVerticalTo -> y += n.dy
                is PathNode.CurveTo -> { x = n.x3; y = n.y3 }
                is PathNode.RelativeCurveTo -> { x += n.dx3; y += n.dy3 }
                is PathNode.ArcTo -> { x = n.arcStartX; y = n.arcStartY }
                is PathNode.RelativeArcTo -> { x += n.arcStartDx; y += n.arcStartDy }
                is PathNode.Close -> { x = startX; y = startY }
                else -> error("step not used by the icons: $n")
            }
            x to y
        }
    }

    @Test
    fun batteryFillFollowsTheCharge() {
        assertEquals(0f, BatteryFill.width(0), 0f)
        assertEquals("1 % still shows", 1f, BatteryFill.width(1), 0f)
        assertEquals(BatteryFill.FULL_WIDTH / 2, BatteryFill.width(50), 0.001f)
        assertEquals(BatteryFill.FULL_WIDTH, BatteryFill.width(100), 0f)
        assertEquals(BatteryFill.FULL_WIDTH, BatteryFill.width(130), 0f)
        // Full: the same gap to the body's two sides (the outline runs from 2.5 to 19.5).
        assertEquals(BatteryFill.LEFT - 2.5f, 19.5f - (BatteryFill.LEFT + BatteryFill.FULL_WIDTH), 0.001f)
    }

    @Test
    fun onlyTheFaceButtonsAreRound() {
        assertEquals(listOf(PadButton.A, PadButton.B, PadButton.X, PadButton.Y), PadButton.entries.filter { it.round })
    }
}
