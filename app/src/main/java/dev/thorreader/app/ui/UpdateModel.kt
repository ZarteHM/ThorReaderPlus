package dev.thorreader.app.ui

import dev.thorreader.app.update.ReadyNote
import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateFail
import dev.thorreader.app.update.UpdateState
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
import org.commonmark.parser.Parser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong
import org.commonmark.node.Text as MdText

// What the screens say about updates of the app (PLAN.md "Updates from the app"). Pure, unit-tested (UpdateUiTest).

/** What a button of Settings → About does. */
internal enum class UpdateAct(val label: String) {
    CHECK("Check now"), CANCEL("Cancel"), DOWNLOAD("Download"), WAIT("Downloading…"), INSTALL("Install"), RETRY("Try again"),
}

internal data class UpdateButton(val act: UpdateAct, val enabled: Boolean = true)

/** The state block of Settings → About and its two buttons: always the same two, whatever they say. */
internal data class UpdatePanel(
    val title: String, val detail: String, val left: UpdateButton, val right: UpdateButton?,
    val warning: Boolean = false,
    /** 0..1, or null: no line. */
    val progress: Float? = null,
) {
    /** Changes with what the buttons are for, not with the percentage. */
    val step: Any get() = listOf(title, left, right, warning)

    companion object {
        fun of(s: UpdateState, installed: String, answeredAt: Long, blocked: Boolean, now: Long, zone: ZoneId = ZoneId.systemDefault()): UpdatePanel {
            val base = settled(s.base, installed, answeredAt, blocked, now, zone)
            fun UpdatePanel.waiting() = copy(left = left.copy(enabled = false), right = right?.copy(enabled = false))
            val name = s.release?.name
            return when (s) {
                is UpdateState.Settled, is UpdateState.NeedsPermission -> base
                is UpdateState.Checking -> base.waiting().copy(detail = "Checking…")
                is UpdateState.Downloading -> UpdatePanel(
                    "Downloading $name",
                    if (s.percent < 0) "Downloading… You can go on reading." else "${s.percent} % of ${size(s.base.release.size)}. You can go on reading.",
                    UpdateButton(UpdateAct.CANCEL), UpdateButton(UpdateAct.WAIT, false),
                    progress = if (s.percent < 0) null else s.percent / 100f,
                )
                is UpdateState.Verifying ->
                    if (s.base is UpdateState.Ready) base.waiting().copy(title = "Installing $name", detail = CHECKING_FILE)
                    else UpdatePanel("Downloaded $name", CHECKING_FILE, UpdateButton(UpdateAct.CANCEL, false), UpdateButton(UpdateAct.WAIT, false))
                is UpdateState.Confirming -> base.waiting().copy(title = "Installing $name", detail = if (s.installing) "Android is installing it. The app closes by itself." else "Answer Android's question to go on.")
                is UpdateState.Failed -> when {
                    s.reason.ofCheck -> base.copy(detail = failure(s.reason), warning = true)
                    // Books are being added: it says why the button is off.
                    base.right?.enabled == false -> base.copy(right = UpdateButton(UpdateAct.RETRY, false))
                    else -> base.copy(detail = failure(s.reason, installing = s.base is UpdateState.Ready), warning = true, right = UpdateButton(UpdateAct.RETRY))
                }
            }
        }

        private const val CHECKING_FILE = "Checking the file…"

        private fun settled(s: UpdateState.Settled, installed: String, answeredAt: Long, blocked: Boolean, now: Long, zone: ZoneId): UpdatePanel {
            val check = UpdateButton(UpdateAct.CHECK)
            return when (s) {
                UpdateState.Idle -> UpdatePanel("Version $installed", "Not checked yet.", check, null)
                UpdateState.UpToDate -> UpdatePanel("Version $installed", "Up to date. ${checked(answeredAt, now, zone)}", check, null)
                is UpdateState.Available -> UpdatePanel(
                    "Version ${s.release.name} is available",
                    "You have $installed." + if (s.release.size > 0) " The download is ${size(s.release.size)}." else "",
                    check, UpdateButton(UpdateAct.DOWNLOAD),
                )
                is UpdateState.Ready -> UpdatePanel(
                    "Ready to install ${s.release.name}",
                    if (blocked) "Books are still being added. Install when they are done." else when (s.note) {
                        ReadyNote.NONE -> "Thor Reader+ closes to install it: open it again after. Your books and your place in them are kept."
                        ReadyNote.ALLOWED -> "Allowed. Thor Reader+ closes to install the update: open it again after."
                        ReadyNote.DECLINED -> "Not installed. Nothing has changed."
                    },
                    check, UpdateButton(UpdateAct.INSTALL, !blocked),
                )
            }
        }

        private fun failure(f: UpdateFail, installing: Boolean = false): String = when (f) {
            UpdateFail.OFFLINE -> "Can't check: you're offline."
            UpdateFail.SERVER -> "Can't check: GitHub didn't answer. Try again later."
            UpdateFail.LIMIT -> "GitHub is busy. Try again in an hour."
            UpdateFail.DOWNLOAD -> "The download stopped."
            UpdateFail.SPACE -> if (installing) "Not enough free space to install it." else "Not enough free space for the download."
            UpdateFail.BAD_FILE -> "The file didn't pass the check and was deleted."
            UpdateFail.MISSING -> "The downloaded file is gone. Download it again."
            UpdateFail.INSTALL -> "Android couldn't install it. Nothing has changed."
        }

        /** "Checked today at 14:05.", "Checked on 12 Dec.". */
        fun checked(at: Long, now: Long, zone: ZoneId): String {
            val t = Instant.ofEpochMilli(at).atZone(zone)
            return if (t.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) "Checked today at ${TIME.format(t)}." else "Checked on ${DAY.format(t)}."
        }

        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)

        /** "14 MB". */
        fun size(bytes: Long): String = "${(bytes / (1024.0 * 1024)).roundToLong().coerceAtLeast(1)} MB"
    }
}

/** The library's row about an update: what it says, and when it may be there. */
internal object UpdateBannerRules {
    fun title(ready: Boolean): String = if (ready) "Update ready to install" else "Update available"

    fun detail(r: Release, ready: Boolean): String =
        "Version ${r.name}" + if (!ready && r.size > 0) " · ${UpdatePanel.size(r.size)}" else ""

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
