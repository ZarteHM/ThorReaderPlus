package dev.thorreader.app.ui

import androidx.annotation.StringRes
import dev.thorreader.app.R
import dev.thorreader.app.UiText
import dev.thorreader.app.facts
import dev.thorreader.app.megabytes
import dev.thorreader.app.percent
import dev.thorreader.app.ui
import dev.thorreader.app.update.ReadyNote
import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateFail
import dev.thorreader.app.update.UpdateState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.Code
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as MdText
import org.commonmark.parser.Parser

// What the screens say about updates of the app (PLAN.md "Updates from the app"). Pure, unit-tested (UpdateUiTest).

/** What a button of Settings → About does. */
internal enum class UpdateAct(@StringRes val label: Int) {
    CHECK(R.string.update_check), CANCEL(R.string.cancel), DOWNLOAD(R.string.download), WAIT(R.string.downloading), INSTALL(R.string.update_install), RETRY(R.string.try_again),
}

internal data class UpdateButton(val act: UpdateAct, val enabled: Boolean = true)

/** The state block of Settings → About and its two buttons: always the same two, whatever they say. */
internal data class UpdatePanel(
    val title: UiText, val detail: UiText, val left: UpdateButton, val right: UpdateButton?,
    val warning: Boolean = false,
    /** 0..1, or null: no line. */
    val progress: Float? = null,
) {
    /** Changes with what the buttons are for, not with the percentage. */
    val step: Any get() = listOf(title, left, right, warning)

    companion object {
        fun of(s: UpdateState, installed: String, answeredAt: Long, blocked: Boolean, now: Long): UpdatePanel {
            val base = settled(s.base, installed, answeredAt, blocked, now)
            fun UpdatePanel.waiting() = copy(left = left.copy(enabled = false), right = right?.copy(enabled = false))
            val name = s.release?.name.orEmpty()
            return when (s) {
                is UpdateState.Settled, is UpdateState.NeedsPermission -> base
                is UpdateState.Checking -> base.waiting().copy(detail = ui(R.string.checking))
                is UpdateState.Downloading -> UpdatePanel(
                    ui(R.string.update_downloading, name),
                    if (s.percent < 0) ui(R.string.update_downloading_help)
                    else ui(R.string.update_downloading_percent, percent(s.percent), size(s.base.release.size)),
                    UpdateButton(UpdateAct.CANCEL), UpdateButton(UpdateAct.WAIT, false),
                    progress = if (s.percent < 0) null else s.percent / 100f,
                )
                is UpdateState.Verifying ->
                    if (s.base is UpdateState.Ready) base.waiting().copy(title = ui(R.string.update_installing, name), detail = ui(R.string.update_checking_file))
                    else UpdatePanel(ui(R.string.update_downloaded, name), ui(R.string.update_checking_file), UpdateButton(UpdateAct.CANCEL, false), UpdateButton(UpdateAct.WAIT, false))
                is UpdateState.Confirming -> base.waiting().copy(title = ui(R.string.update_installing, name), detail = ui(if (s.installing) R.string.update_android_installing else R.string.update_answer))
                is UpdateState.Failed -> when {
                    s.reason.ofCheck -> base.copy(detail = failure(s.reason), warning = true)
                    // Books are being added: it says why the button is off.
                    base.right?.enabled == false -> base.copy(right = UpdateButton(UpdateAct.RETRY, false))
                    else -> base.copy(detail = failure(s.reason, installing = s.base is UpdateState.Ready), warning = true, right = UpdateButton(UpdateAct.RETRY))
                }
            }
        }

        private fun settled(s: UpdateState.Settled, installed: String, answeredAt: Long, blocked: Boolean, now: Long): UpdatePanel {
            val check = UpdateButton(UpdateAct.CHECK)
            return when (s) {
                UpdateState.Idle -> UpdatePanel(ui(R.string.version, installed), ui(R.string.update_not_checked), check, null)
                UpdateState.UpToDate -> UpdatePanel(ui(R.string.version, installed), checked(answeredAt, now), check, null)
                is UpdateState.Available -> UpdatePanel(
                    ui(R.string.update_version_available, s.release.name),
                    if (s.release.size > 0) ui(R.string.update_you_have_size, installed, size(s.release.size)) else ui(R.string.update_you_have, installed),
                    check, UpdateButton(UpdateAct.DOWNLOAD),
                )
                is UpdateState.Ready -> UpdatePanel(
                    ui(R.string.update_ready, s.release.name),
                    ui(if (blocked) R.string.update_books_arriving else when (s.note) {
                        ReadyNote.NONE -> R.string.update_ready_help
                        ReadyNote.ALLOWED -> R.string.update_allowed
                        ReadyNote.DECLINED -> R.string.update_declined
                    }),
                    check, UpdateButton(UpdateAct.INSTALL, !blocked),
                )
            }
        }

        private fun failure(f: UpdateFail, installing: Boolean = false): UiText = ui(when (f) {
            UpdateFail.OFFLINE -> R.string.update_offline
            UpdateFail.SERVER -> R.string.update_server
            UpdateFail.LIMIT -> R.string.update_limit
            UpdateFail.DOWNLOAD -> R.string.update_stopped
            UpdateFail.SPACE -> if (installing) R.string.update_no_space_install else R.string.update_no_space
            UpdateFail.BAD_FILE -> R.string.update_bad_file
            UpdateFail.MISSING -> R.string.update_missing
            UpdateFail.INSTALL -> R.string.update_not_installed
        })

        /** "Up to date. Checked today at 14:05.", "Up to date. Checked on Dec 12.". */
        private fun checked(at: Long, now: Long): UiText {
            fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
            return if (day(at) == day(now)) ui(R.string.update_checked_today, UiText.Moment(at, "", time = true))
            else ui(R.string.update_checked_on, UiText.Moment(at, "MMMd"))
        }

        /** "14 MB". */
        fun size(bytes: Long): UiText = megabytes(bytes.coerceAtLeast(1L shl 20))
    }
}

/** The library's row about an update: what it says, and when it may be there. */
internal object UpdateBannerRules {
    @StringRes
    fun title(ready: Boolean): Int = if (ready) R.string.update_ready_title else R.string.update_available

    fun detail(r: Release, ready: Boolean): UiText =
        facts(ui(R.string.version, r.name), if (!ready && r.size > 0) UpdatePanel.size(r.size) else null)!!

    /**
     * Once there, it stays as long as this holds; once gone, it only comes back when the library shows again
     * (the app opens or comes back, a book closes): nothing moves under the finger. A check in Settings
     * doesn't take it away, a download or an install does.
     */
    fun stays(s: UpdateState, on: Boolean, noBooks: Boolean, tutorial: Boolean, otherNotice: Boolean): Boolean =
        on && s.release != null && !noBooks && !tutorial && !otherNotice &&
            s !is UpdateState.Downloading && s !is UpdateState.Verifying && s !is UpdateState.Confirming
}

/**
 * For buttons whose meaning changes by itself ("Download", then "Install"): a press only counts if it began a
 * moment ([TooSoon.MOMENT]) after the last change, and one that doesn't count starts that moment again. So
 * hammering A on one never presses the next. Times in ms. Pure, unit-tested.
 */
internal class PressGate(private val now: () -> Long) {
    private var quietUntil = Long.MIN_VALUE

    /** The press under way: whether it counts. Null: none seen (a screen reader's click). */
    private var press: Boolean? = null

    fun changed() {
        quiet()
        if (press != null) press = false
    }

    fun down() {
        press = now() >= quietUntil
        if (press == false) quiet()
    }

    /** The button acts, if this is true. */
    fun click(): Boolean {
        val ok = press ?: (now() >= quietUntil)
        press = null
        if (!ok) quiet()
        return ok
    }

    private fun quiet() { quietUntil = now() + TooSoon.MOMENT }
}

/** A version's notes, cut in blocks small enough to read one after the other with the d-pad. */
internal data class NoteBlock(val lines: List<Line>) {
    enum class Kind { HEADING, BULLET, TEXT }

    data class Span(val text: String, val bold: Boolean)
    data class Line(val kind: Kind, val spans: List<Span>) {
        val text: String get() = spans.joinToString("") { it.text }
    }

    companion object {
        const val MAX_BLOCKS = 12
        const val BULLETS = 4

        /** A block longer than that could be taller than the bottom screen. */
        const val MAX_CHARS = 600

        /**
         * Markdown to blocks: at most [BULLETS] bullets, or one paragraph, each with the headings before it. Of a
         * link only the text is kept; pictures, tables and HTML are left out.
         */
        fun of(markdown: String): List<NoteBlock> {
            val blocks = ArrayList<NoteBlock>()
            val open = ArrayList<Line>()
            fun close() {
                if (open.isNotEmpty()) blocks += NoteBlock(open.toList())
                open.clear()
            }
            for (l in lines(markdown)) {
                val body = open.filter { it.kind != Kind.HEADING }
                val full = when (l.kind) {
                    Kind.HEADING, Kind.TEXT -> body.isNotEmpty()
                    Kind.BULLET -> body.size >= BULLETS || body.any { it.kind == Kind.TEXT } || body.sumOf { it.text.length } + l.text.length > MAX_CHARS
                }
                if (full && body.isNotEmpty()) close()
                open += l
            }
            close()
            return blocks.take(MAX_BLOCKS)
        }

        private fun lines(markdown: String): List<Line> {
            val out = ArrayList<Line>()
            fun add(kind: Kind, spans: List<Span>) {
                split(spans).forEachIndexed { i, part -> out += Line(if (i == 0) kind else Kind.TEXT, part) }
            }
            Parser.builder().build().parse(markdown).accept(object : AbstractVisitor() {
                override fun visit(n: Heading) = add(Kind.HEADING, spans(n))
                override fun visit(n: Paragraph) {
                    val s = spans(n)
                    if (isTable(n)) return
                    add(if (n.parent is ListItem && n.previous == null) Kind.BULLET else Kind.TEXT, s)
                }
                override fun visit(n: FencedCodeBlock) = add(Kind.TEXT, listOf(Span(n.literal.trim(), false)))
                override fun visit(n: IndentedCodeBlock) = add(Kind.TEXT, listOf(Span(n.literal.trim(), false)))
                override fun visit(n: HtmlBlock) = Unit
            })
            return out
        }

        private val TABLE = Regex("""[\s|:-]*-[\s|:-]*""")

        /** A table is a paragraph here, whose second line is "|---|---|". */
        private fun isTable(p: Paragraph): Boolean {
            val second = StringBuilder()
            var row = 0
            var n = p.firstChild
            while (n != null && row < 2) {
                if (n is SoftLineBreak || n is HardLineBreak) row++ else if (row == 1 && n is MdText) second.append(n.literal)
                n = n.next
            }
            return '|' in second && TABLE.matches(second)
        }

        private fun spans(block: Node): List<Span> {
            val out = ArrayList<Span>()
            var bold = 0
            fun add(t: String) {
                val last = out.lastOrNull()
                if (last != null && last.bold == bold > 0) out[out.lastIndex] = last.copy(text = last.text + t) else out += Span(t, bold > 0)
            }
            val visitor = object : AbstractVisitor() {
                override fun visit(n: MdText) = add(n.literal)
                override fun visit(n: Code) = add(n.literal)
                override fun visit(n: SoftLineBreak) = add(" ")
                override fun visit(n: HardLineBreak) = add(" ")
                override fun visit(n: Image) = Unit
                override fun visit(n: StrongEmphasis) {
                    bold++
                    visitChildren(n)
                    bold--
                }
            }
            var n = block.firstChild
            while (n != null) {
                n.accept(visitor)
                n = n.next
            }
            return out.filter { it.text.isNotEmpty() }.takeIf { s -> s.any { it.text.isNotBlank() } }.orEmpty()
        }

        /** [spans] in parts of [MAX_CHARS] at most, cut between words. Nothing for no text. */
        private fun split(spans: List<Span>): List<List<Span>> {
            val parts = ArrayList<List<Span>>()
            var part = ArrayList<Span>()
            var room = MAX_CHARS
            for (s in spans) {
                var rest = s.text
                while (rest.length > room) {
                    val cut = rest.lastIndexOf(' ', room).takeIf { it > 0 } ?: if (part.isEmpty()) room else 0
                    if (cut > 0) part += s.copy(text = rest.take(cut))
                    if (part.isNotEmpty()) parts += part
                    part = ArrayList()
                    room = MAX_CHARS
                    rest = rest.drop(cut).trimStart()
                }
                if (rest.isNotEmpty()) part += s.copy(text = rest)
                room -= rest.length
            }
            if (part.isNotEmpty()) parts += part
            return parts
        }
    }
}
