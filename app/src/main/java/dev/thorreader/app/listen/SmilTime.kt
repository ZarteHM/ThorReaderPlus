package dev.thorreader.app.listen

/**
 * SMIL clock values, as EPUB Media Overlays write them: "0:01:02.5" (hours:minutes:seconds),
 * "01:02.5" (minutes:seconds), "62.5s", "1500ms", "2min", "1.5h", or a plain number of seconds.
 */
object SmilTime {
    private val metric = Regex("""(\d+(?:\.\d*)?|\.\d+)\s*(h|min|s|ms)?""")
    private val clock = Regex("""(?:(\d+):)?(\d{1,2}):(\d{1,2}(?:\.\d*)?)""")

    /** Milliseconds, or null if [text] isn't a time. */
    fun parse(text: String?): Long? {
        val t = text?.trim()?.lowercase()?.removePrefix("npt=") ?: return null
        clock.matchEntire(t)?.let { m ->
            val h = m.groupValues[1].ifEmpty { "0" }.toLongOrNull()?.takeIf { it < 10_000 } ?: return null
            val min = m.groupValues[2].toLong()
            val s = m.groupValues[3].toDouble()
            if (min > 59 || s >= 60.0) return null
            return h * 3_600_000 + min * 60_000 + Math.round(s * 1000)
        }
        val m = metric.matchEntire(t) ?: return null
        val n = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2]) {
            "h" -> 3_600_000.0
            "min" -> 60_000.0
            "ms" -> 1.0
            else -> 1000.0
        }
        return Math.round(n * unit).takeIf { it in 0..MAX_MS }
    }

    /** 10,000 hours: more is a damaged file. */
    private const val MAX_MS = 36_000_000_000L
}
