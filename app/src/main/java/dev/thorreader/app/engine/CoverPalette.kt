package dev.thorreader.app.engine

import dev.thorreader.app.AccentMath
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The colours a cover gives the app: three dark ones for the background ([bg1] top left, [bg2] top
 * right, the lightest, [bg3] bottom), the [accent] of the main button and [accent2] (the start of
 * progress gradients; it can be translucent). [mono]: a black and white cover. [fallback]: no
 * usable accent in the cover, the fixed one stands in.
 *
 * Pure maths on ARGB ints (no Android, unit-tested) and deterministic: same picture, same palette.
 */
data class CoverPalette(
    val bg1: Int,
    val bg2: Int,
    val bg3: Int,
    val accent: Int,
    val accent2: Int,
    val mono: Boolean = false,
    val fallback: Boolean = false,
) {
    /** For the log. */
    val kind: String get() = if (mono) "mono" else if (fallback) "fallback" else "colour"

    /** The [BYTES] bytes kept on disk: version, flags, the 5 colours and a checksum of all that. */
    fun toBytes(): ByteArray {
        val out = ByteBuffer.allocate(BYTES)
        out.put(PALETTE_VERSION.toByte())
        out.put(((if (mono) 1 else 0) or (if (fallback) 2 else 0)).toByte())
        out.putInt(bg1).putInt(bg2).putInt(bg3).putInt(accent).putInt(accent2)
        out.putInt(checksum(out.array()))
        return out.array()
    }

    companion object {
        /** Raise it when the maths change: palettes saved by another version are worked out again. */
        const val PALETTE_VERSION = 1
        const val BYTES = 26

        /** The size covers are scaled down to before [from]. */
        const val GRID_W = 24
        const val GRID_H = 36

        /** No cover: indigo, amber and teal, with the default theme colour. */
        val NEUTRAL = CoverPalette(
            0xFF2A2D55.toInt(), 0xFF6F5126.toInt(), 0xFF1D3B45.toInt(),
            AccentMath.DEFAULT, faded(AccentMath.DEFAULT), fallback = true,
        )

        /** What [toBytes] wrote, or null (another version, cut short, damaged). */
        fun fromBytes(b: ByteArray): CoverPalette? {
            if (b.size != BYTES || b[0].toInt() != PALETTE_VERSION) return null
            val buf = ByteBuffer.wrap(b)
            if (buf.getInt(BYTES - 4) != checksum(b)) return null
            val flags = b[1].toInt()
            return CoverPalette(
                buf.getInt(2), buf.getInt(6), buf.getInt(10), buf.getInt(14), buf.getInt(18),
                mono = flags and 1 != 0, fallback = flags and 2 != 0,
            )
        }

        private fun checksum(b: ByteArray): Int = CRC32().apply { update(b, 0, BYTES - 4) }.value.toInt()

        /** The palette of a cover: [px], [w] x [h], row by row. Its 1 px border (frames) is left out. */
        fun from(px: IntArray, w: Int, h: Int): CoverPalette {
            require(px.size >= w * h) { "${px.size} pixels for $w x $h" }
            val edge = if (w > 2 && h > 2) 1 else 0
            val lab = ArrayList<Lab>(w * h)
            for (y in edge until h - edge) for (x in edge until w - edge) {
                val c = px[y * w + x]
                if (c ushr 24 >= 128) lab += Lab.of(c) // see-through parts have no colour of their own
            }
            if (lab.isEmpty()) return NEUTRAL
            val groups = groups(lab)
            val coloured = groups.filter { it.chromatic }
            return if (coloured.sumOf { it.share } < MIN_COLOUR_SHARE) monochrome(groups) else colour(coloured)
        }

        // ---- grouping the pixels ------------------------------------------------------------------

        /** A group of like pixels: its share of the cover (0..1) and its mean colour. */
        private class Group(val share: Double, val lab: Lab) {
            /** Clearly coloured: near-white paper and near-black never are. */
            val chromatic: Boolean
                get() = !(lab.l > 0.90 && lab.c < 0.04) && lab.l >= 0.15 && lab.c >= MIN_CHROMA
        }

        /** Median cut into [BOXES] boxes, then a few k-means rounds; near-equal groups are joined, specks dropped. */
        private fun groups(px: List<Lab>): List<Group> {
            val boxes = ArrayList<List<Lab>>()
            boxes += px
            while (boxes.size < BOXES) {
                var widest = -1
                var axis = 0
                var range = 1e-6
                boxes.forEachIndexed { i, box ->
                    for (k in 0..2) {
                        val r = box.maxOf { it[k] } - box.minOf { it[k] }
                        if (r > range) { range = r; widest = i; axis = k }
                    }
                }
                if (widest < 0) break // every box holds a single colour
                val sorted = boxes.removeAt(widest).sortedBy { it[axis] }
                boxes += sorted.subList(0, sorted.size / 2)
                boxes += sorted.subList(sorted.size / 2, sorted.size)
            }
            var centres = boxes.map { Lab.mean(it) }
            var members = emptyList<List<Lab>>()
            repeat(ROUNDS) {
                val parts = List(centres.size) { ArrayList<Lab>() }
                for (p in px) parts[centres.indices.minBy { centres[it].distance(p) }] += p
                members = parts.filter { it.isNotEmpty() }
                centres = members.map { Lab.mean(it) }
            }
            val out = members.mapIndexed { i, m -> Group(m.size.toDouble() / px.size, centres[i]) }.toMutableList()
            while (true) {
                var a = -1
                var b = -1
                var near = MERGE_DISTANCE
                for (i in out.indices) for (j in i + 1 until out.size) {
                    val d = out[i].lab.distance(out[j].lab)
                    if (d < near) { near = d; a = i; b = j }
                }
                if (a < 0) break
                val y = out.removeAt(b)
                val x = out[a]
                val s = x.share + y.share
                fun mix(p: Double, q: Double) = (p * x.share + q * y.share) / s
                out[a] = Group(s, Lab(mix(x.lab.l, y.lab.l), mix(x.lab.a, y.lab.a), mix(x.lab.b, y.lab.b)))
            }
            return out.filter { it.share >= MIN_SHARE }
        }

        // ---- the colours ----------------------------------------------------------------------------

        private fun colour(groups: List<Group>): CoverPalette {
            val first = groups.maxBy { it.share * (0.3 + min(it.lab.c / 0.15, 1.0)) }
            val c1 = first.lab.c
            val h1 = first.lab.h
            val light = groups.filter { it !== first }.maxByOrNull { it.lab.l }
            val far = groups.maxBy { hueGap(it.lab.h, h1) }.takeIf { hueGap(it.lab.h, h1) >= 40 }
            fun back(l: Double, c: Double, h: Double) = fit(l, c.coerceIn(0.05, 0.12), h).argb
            val bg1 = back(0.30, c1, h1)
            val bg2 = back(0.38, light?.lab?.c ?: c1, light?.lab?.h ?: (h1 - 25))
            val bg3 = back(0.28, far?.lab?.c ?: (c1 * 0.8), far?.lab?.h ?: (h1 + 35))

            val ranked = groups.sortedByDescending { 0.7 * min(it.lab.c / 0.15, 1.0) + 0.3 * it.share }
            val accent = accentFrom(ranked[0].lab) { AccentMath.contrast(it, BLACK) >= 4.5 && AccentMath.contrast(it, bg2) >= 3.0 }
                ?: return CoverPalette(bg1, bg2, bg3, AccentMath.DEFAULT, faded(AccentMath.DEFAULT), fallback = true)
            val second = ranked.getOrNull(1)?.let { g -> accentFrom(g.lab) { AccentMath.contrast(it, BLACK) >= 3.0 } }
            return CoverPalette(bg1, bg2, bg3, accent, second ?: faded(accent))
        }

        /** Charcoal, or - when the cover has a faint tint (sepia paper) - charcoal of that tint. White accent. */
        private fun monochrome(groups: List<Group>): CoverPalette {
            val tint = groups.maxByOrNull { it.lab.c }?.lab?.takeIf { it.c >= 0.015 && it.c < MIN_CHROMA }
            fun back(argb: Int) = if (tint == null) argb else fit(Lab.of(argb).l, 0.02, tint.h).argb
            return CoverPalette(
                back(0xFF1C1C1E.toInt()), back(0xFF2E2E31.toInt()), back(0xFF151517.toInt()),
                0xFFF2F2F2.toInt(), 0xFF8E8E93.toInt(), mono = true,
            )
        }

        /** [from] made vivid enough, then lighter until it [reads]; null if it can't without losing its colour. */
        private fun accentFrom(from: Lab, reads: (Int) -> Boolean): Int? {
            val c = from.c.coerceIn(0.10, 0.20)
            var l = maxOf(from.l, 0.60)
            while (true) {
                val f = fit(l, c, from.h)
                if (reads(f.argb)) return f.argb.takeIf { f.c >= 0.06 }
                l += 0.02
                if (l > 0.92) return null
            }
        }

        private class Fit(val argb: Int, val c: Double)

        /** The sRGB colour of this lightness and hue, less vivid if the screen can't show it. */
        private fun fit(l: Double, chroma: Double, hue: Double): Fit {
            var c = chroma
            while (true) {
                val lab = Lab.lch(l, c, hue)
                if (c <= 0.0 || lab.inGamut()) return Fit(lab.argb(), c)
                c = maxOf(0.0, c - 0.005)
            }
        }

        private fun hueGap(a: Double, b: Double): Double = abs(a - b).mod(360.0).let { min(it, 360 - it) }

        /** [argb] at 60 %. */
        private fun faded(argb: Int): Int = (argb and 0xFFFFFF) or (0x99 shl 24)

        private const val BLACK = 0xFF000000.toInt()
        private const val BOXES = 8
        private const val ROUNDS = 3
        private const val MERGE_DISTANCE = 0.06
        private const val MIN_SHARE = 0.015
        private const val MIN_COLOUR_SHARE = 0.03
        private const val MIN_CHROMA = 0.035
    }
}

/** A colour in OKLab: [l] lightness 0..1, [a] green to red, [b] blue to yellow. */
class Lab(val l: Double, val a: Double, val b: Double) {
    /** Chroma: 0 = grey, about 0.3 = as vivid as a screen gets. */
    val c: Double get() = hypot(a, b)

    /** Hue in degrees, 0..360. */
    val h: Double get() = (atan2(b, a) * 180 / PI).mod(360.0)

    operator fun get(axis: Int): Double = when (axis) { 0 -> l; 1 -> a; else -> b }

    fun distance(o: Lab): Double {
        val dl = l - o.l
        val da = a - o.a
        val db = b - o.b
        return sqrt(dl * dl + da * da + db * db)
    }

    /** Linear red, green and blue; outside 0..1 = sRGB can't show it. */
    private fun linear(): DoubleArray {
        val x = (l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val y = (l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val z = (l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        return doubleArrayOf(
            4.0767416621 * x - 3.3077115913 * y + 0.2309699292 * z,
            -1.2684380046 * x + 2.6097574011 * y - 0.3413193965 * z,
            -0.0041960863 * x - 0.7034186147 * y + 1.7076147010 * z,
        )
    }

    fun inGamut(): Boolean = linear().all { it in -0.0001..1.0001 }

    /** Opaque ARGB (clipped if [inGamut] is false). */
    fun argb(): Int {
        val (r, g, b) = linear().map { v ->
            val x = v.coerceIn(0.0, 1.0)
            ((if (x <= 0.0031308) 12.92 * x else 1.055 * x.pow(1 / 2.4) - 0.055) * 255).roundToInt()
        }
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    companion object {
        fun lch(l: Double, c: Double, h: Double) = Lab(l, c * cos(h * PI / 180), c * sin(h * PI / 180))

        fun of(argb: Int): Lab {
            fun ch(shift: Int): Double {
                val v = (argb shr shift and 0xFF) / 255.0
                return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            }
            val r = ch(16)
            val g = ch(8)
            val b = ch(0)
            val x = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val y = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val z = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            return Lab(
                0.2104542553 * x + 0.7936177850 * y - 0.0040720468 * z,
                1.9779984951 * x - 2.4285922050 * y + 0.4505937099 * z,
                0.0259040371 * x + 0.7827717662 * y - 0.8086757660 * z,
            )
        }

        fun mean(px: List<Lab>) = Lab(px.sumOf { it.l } / px.size, px.sumOf { it.a } / px.size, px.sumOf { it.b } / px.size)
    }
}
