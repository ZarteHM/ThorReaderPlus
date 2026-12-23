package dev.thorreader.app.listen

/** What comes after a clip, and where listening starts. Pure, unit-tested. */
object ClipOrder {
    /** A silence this short between two clips is played, not jumped over (a jump can be heard). */
    const val MAX_GAP_MS = 2000L

    /** Can [b] simply go on playing after [a]? */
    fun follows(a: Clip, b: Clip): Boolean =
        a.audio == b.audio && a.endMs >= 0 && b.beginMs >= a.endMs - 50 && b.beginMs - a.endMs <= MAX_GAP_MS

    /**
     * The clip being read at [posMs], from clip [from] on, as long as the audio just goes on;
     * null: the end of clip [from] is reached and what follows is elsewhere.
     */
    fun at(clips: List<Clip>, from: Int, posMs: Long): Int? {
        var i = from
        while (true) {
            val c = clips[i]
            if (c.endMs < 0 || posMs < c.endMs) return i
            val next = clips.getOrNull(i + 1) ?: return null
            if (!follows(c, next)) return null
            if (posMs < next.beginMs) return i // the silence between them
            i++
        }
    }

    /** The audio file ended during clip [i]: the next clip that isn't past the end of that file. */
    fun afterFile(clips: List<Clip>, i: Int, durationMs: Long): Int? =
        (i + 1..clips.lastIndex).firstOrNull { clips[it].audio != clips[i].audio || clips[it].beginMs < minOf(clips[i].beginMs, durationMs) }

    /**
     * How far "next" and "previous" go at least: 0 for a book read sentence by sentence (one clip),
     * some seconds for one read word by word.
     */
    fun stepMs(clips: List<Clip>): Long {
        val lengths = clips.filter { it.endMs >= 0 }.map { it.endMs - it.beginMs }.sorted()
        return if (lengths.size > 20 && lengths[lengths.size / 2] < 900) 5000L else 0L
    }

    /** The clip [stepMs] of audio after the start of clip [i] (the next one at least), or null at the end. */
    fun next(clips: List<Clip>, i: Int, stepMs: Long): Int? {
        val c = clips[i]
        return (i + 1..clips.lastIndex).firstOrNull { clips[it].audio != c.audio || clips[it].beginMs < c.beginMs || clips[it].beginMs >= c.beginMs + stepMs }
    }

    /** The other way: the first clip of the last [stepMs] before clip [i]. */
    fun previous(clips: List<Clip>, i: Int, elapsedMs: Long, stepMs: Long): Int {
        if (stepMs == 0L) return previous(i, elapsedMs)
        val c = clips[i]
        var k = i
        while (k > 0 && clips[k - 1].audio == c.audio && clips[k - 1].beginMs in c.beginMs - stepMs..c.beginMs) k--
        return if (k == i) maxOf(i - 1, 0) else k
    }

    /** "Previous": back to the start of this one after 2 seconds of it, else the one before. */
    fun previous(i: Int, elapsedMs: Long): Int = if (elapsedMs > 2000 || i == 0) i else i - 1
}
