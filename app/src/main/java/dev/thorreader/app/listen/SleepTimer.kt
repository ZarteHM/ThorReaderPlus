package dev.thorreader.app.listen

import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.ui
import dev.thorreader.app.plain

/** What the sleep timer can be set to: [short] in the bar's panel, [label] in the reader menu. */
enum class SleepChoice(val minutes: Int) {
    OFF(0),
    M15(15),
    M30(30),
    M45(45),
    M60(60),
    CHAPTER(0);

    val short: UiText get() = if (minutes > 0) plain("$minutes") else ui(if (this == OFF) R.string.off else R.string.sleep_chapter_short)
    val label: UiText get() = if (minutes > 0) ui(R.string.minutes, minutes) else ui(if (this == OFF) R.string.off else R.string.sleep_chapter)
}

/**
 * Counts down the time listened to: it only goes on between [run] and [hold]. Has no clock of its own,
 * every call says what time it is (`elapsedRealtime`). Pure, unit-tested.
 */
class SleepTimer {
    var choice = SleepChoice.OFF
        private set

    /** Time left when the count last started or stopped. */
    private var leftMs = 0L

    /** When the sound started, or null while it is silent. */
    private var since: Long? = null

    /** Any choice, even the same one, starts from its whole length. */
    fun choose(c: SleepChoice, now: Long) {
        choice = c
        leftMs = c.minutes * 60_000L
        if (since != null) since = now
    }

    /** The sound plays (it may have been playing already: a new speed). */
    fun run(now: Long) {
        if (since == null) since = now
    }

    /** The sound stops, whatever the reason. */
    fun hold(now: Long) {
        leftMs = left(now) ?: 0L
        since = null
    }

    /** Milliseconds left, never below 0; null without a length in minutes. */
    fun left(now: Long): Long? =
        if (choice.minutes == 0) null else (leftMs - (since?.let { now - it } ?: 0L)).coerceAtLeast(0L)

    companion object {
        const val FADE_MS = 10_000L

        /** How often the volume goes down during the fade. */
        const val FADE_STEP_MS = 250L

        /** The volume with [leftMs] to go: 1, then down to 0 over the last [FADE_MS]. */
        fun volume(leftMs: Long): Float = (leftMs.toFloat() / FADE_MS).coerceIn(0f, 1f)

        /** How long to sleep at most before looking again: exactly to the start of the fade, then in small steps. */
        fun nextLook(leftMs: Long): Long = if (leftMs > FADE_MS) leftMs - FADE_MS else minOf(leftMs, FADE_STEP_MS)

        /** Rounded up, and never "0 min". */
        fun minutes(leftMs: Long): Int = ((leftMs + 59_999) / 60_000).toInt().coerceAtLeast(1)

        /** The first clip of the chapter after the one of clip [i], or null in the last one. */
        fun nextChapter(clips: List<Clip>, i: Int): Int? = (i + 1..clips.lastIndex).firstOrNull { clips[it].chapter != clips[i].chapter }

        /**
         * The clip to start again from once the timer is over, at clip [i]: the one the fade started on ([fadeFrom], or -1),
         * so nothing is skipped by a pause during the fade; the next chapter's first one if the chapter was heard to its end.
         */
        fun startAgain(clips: List<Clip>, i: Int, fadeFrom: Int, chapterHeard: Boolean): Int =
            (if (chapterHeard) nextChapter(clips, i) else null) ?: if (fadeFrom >= 0) fadeFrom else i

        /** Is clip [i] the last one of its chapter, with another chapter after it? */
        fun endsChapter(clips: List<Clip>, i: Int): Boolean = clips.getOrNull(i + 1)?.let { it.chapter != clips[i].chapter } == true

        /**
         * Audio left in the chapter of clip [i] at [posMs] of its file, which lasts [durationMs] (0: not known).
         * Stops adding up past [enough]. Null: not known, or no chapter comes after this one (the audio ends by itself).
         */
        fun chapterLeft(clips: List<Clip>, i: Int, posMs: Long, durationMs: Long, enough: Long): Long? {
            var left = 0L
            var from = posMs
            var k = i
            while (true) {
                val c = clips[k]
                val end = when {
                    c.endMs >= 0 -> c.endMs
                    c.audio == clips[i].audio && durationMs > 0 -> durationMs
                    else -> return null
                }
                left += (end - from).coerceAtLeast(0L)
                if (left > enough) return left
                val next = clips.getOrNull(k + 1) ?: return null
                if (next.chapter != c.chapter) return left
                // (The silence between two clips is played too.)
                from = if (ClipOrder.follows(c, next)) c.endMs else next.beginMs
                k++
            }
        }
    }
}
