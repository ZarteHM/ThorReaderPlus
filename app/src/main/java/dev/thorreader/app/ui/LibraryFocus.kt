package dev.thorreader.app.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import dev.thorreader.app.ThorApp

/**
 * Where the gamepad is in the library. When the control with the focus goes away (a pop-up closes,
 * a group opens, a book is removed), Android puts the focus on the first control of the screen: the
 * library's tabs or sort chip. This remembers the place that had it, by name ([libraryPlace]), and
 * puts it back. Nothing here is read while composing, so moving the focus recomposes nothing.
 */
internal class LibraryFocus {
    private val places = HashMap<String, FocusRequester>()

    /** The place with the focus now, and the last one that had it. */
    var current: String? = null
        private set
    var last: String? = null
        private set

    /** A pop-up is over the library: the focus moving behind it means nothing. */
    var covered = false

    /** Since the library was opened, the gamepad has not been put in the books yet. */
    var fresh = true
        private set

    /** Changes when the gamepad must be put in the books ([ShelfArrival] does it, once they show). */
    var wanted by mutableIntStateOf(1)
        private set
    private var done = 0
    val pending: Boolean get() = done != wanted && !waiting
    private var waiting = false

    /** The item next to one that has gone. */
    var near: String? = null
        private set
    private var keys: List<String> = emptyList()
    private var shown: List<ShelfItem> = emptyList()

    /** Another shelf or list was asked for: it starts at its own first place, not next to the old one. */
    private var elsewhere = false

    /** What kind of place has the gamepad (for the help line: only that reads it while composing). */
    var on by mutableStateOf(FocusOn.BOOK)
        private set

    /** The same place as [last], for the help line while a row shows "Hide?" (read only then). */
    var place by mutableStateOf<String?>(null)
        private set
    private var asked: String? = null
    private var touched = false
    private var resume: String? = null

    fun add(key: String, r: FocusRequester) { places[key] = r }
    fun remove(key: String, r: FocusRequester) { if (places[key] === r) places.remove(key) }

    /** The button to come to in the row over the books ("Update available", the free key hint), or null: no such row. */
    val notice: FocusRequester? get() = NOTICES.firstNotNullOfOrNull { places[it] }

    /** The first chip over that row, or null (search is open in its place). */
    val chips: FocusRequester? get() = places[PLACE_SORT] ?: places[BarMenu.SOURCES.place]

    fun gained(key: String) {
        if (covered && key != asked) return
        current = key
        last = key
        place = key
        on = FocusOn.of(key)
    }

    fun lost(key: String) { if (current == key) current = null }

    /** [key] was tapped: that's where the gamepad goes on from. */
    fun mark(key: String) {
        last = key
        near = null
        if (touched) resume = key
    }

    /** Put the gamepad in the books shown. */
    fun want() { wanted++ }

    /** Forget a request not done yet (search opens, the gamepad is already back in its place), so it can't take the focus later. */
    fun drop() {
        waiting = false
        elsewhere = false
        wanted++ // stops one being done
        done = wanted
    }

    /** The same in the books about to replace them, once they are here. */
    fun wantNext() {
        waiting = true
        elsewhere = true
        near = null
        want()
    }

    /** They are. */
    fun contentReady() {
        if (!waiting) return
        waiting = false
        wanted++
    }

    fun arrived() {
        done = wanted
        fresh = false
        elsewhere = false
        near = null
    }

    /** [contentChanges] for books: one that joined or left a series is followed to where it is now. */
    fun itemsChange(to: List<ShelfItem>) {
        val old = shown
        shown = to
        contentChanges(to.map { it.key }) { gone -> ShelfItems.heir(old, gone, to) }
    }

    /**
     * The books or groups about to show: if the one with the focus isn't among them, find it a new
     * place ([heir] first, else its neighbour). Behind a pop-up or while touch is in use nothing has
     * the focus: the place is only remembered in [near], for when the gamepad comes back.
     */
    fun contentChanges(to: List<String>, heir: (String) -> String? = { null }) {
        waiting = false
        val away = covered || touched
        val at = current ?: last.takeIf { away }
        val gone = at != null && !at.startsWith(BAR) && at !in to
        if (!elsewhere) {
            // Gone now, or already gone and followed so far by [near].
            val from = if (gone && at in keys) at else near
            near = from?.let { if (it in to) it else heir(it)?.takeIf { h -> h in to } ?: neighbour(keys, it, to) }
        }
        if (gone && !away) want()
        keys = to
    }

    /** [place] is still in the books but not laid out (moved far away): the gamepad goes to it, not to the first. */
    private fun aim(place: String?) {
        if (near == null && place != null && place in keys) near = place
    }

    /** Puts the focus on [key], as soon as it is laid out; false if it can't take it (not there, or touch in use). */
    suspend fun go(key: String): Boolean {
        asked = key
        try {
            var tries = 0
            var missing = 0
            var steady = 0
            repeat(30) {
                withFrameNanos {}
                val r = places[key]
                if (r == null) {
                    if (++missing > 10) return false
                    return@repeat
                }
                if (current == key) {
                    if (++steady >= 2) return true
                } else {
                    steady = 0
                    if (++tries > 6) return false
                    runCatching { r.requestFocus() }
                }
            }
            return current == key
        } finally {
            if (asked == key) asked = null
        }
    }

    /** The pop-up over the library has closed: back to what opened it. */
    suspend fun uncovered() {
        val back = last
        // A button that has gone (the downloads badge, "Choose matches"): one that is always there, so the books don't move.
        val ok = back != null && (go(back) || (back.startsWith(BAR) && go(PLACE_MORE)))
        covered = false
        when {
            ok -> arrived()
            !touched || fresh -> { aim(back); want() }
            else -> drop()
        }
    }

    /** Touch or gamepad in use: after a touch, the gamepad goes on from where it was. */
    suspend fun inputMode(touch: Boolean) {
        if (touch) {
            touched = true
            resume = last
        } else if (touched) {
            touched = false
            if (covered) return
            val back = resume
            if (back == null || !go(back)) { aim(back); want() }
        }
    }

    companion object {
        /** Keys of the tabs, buttons and chips over the books. */
        const val BAR = "bar:"

        /** Not "Later": a press too many must not hide it. */
        val NOTICES = listOf(BAR + "update:go", BAR + "key-hint:get")

        /** The item to go to when [gone], one of [old], isn't in [now] any more: the next one still there, else the one before. */
        fun neighbour(old: List<String>, gone: String, now: List<String>): String? {
            val i = old.indexOf(gone)
            if (i < 0) return null
            val left = now.toHashSet()
            return old.drop(i + 1).firstOrNull { it in left } ?: old.take(i).lastOrNull { it in left }
        }
    }
}

/** The kinds of places in the library, as far as A and X differ on them. */
internal enum class FocusOn {
    BOOK, SERIES, GROUP, BAR,

    /** A single book of a catalog: there is no 3D one to inspect, A reads it. */
    ONLINE;

    companion object {
        fun of(key: String): FocusOn = when {
            key.startsWith(LibraryFocus.BAR) -> BAR
            key.startsWith("series:") -> SERIES
            key.startsWith("group:") -> GROUP
            key.startsWith(FollowedShelf.SINGLE) -> ONLINE
            else -> BOOK
        }
    }
}

internal val LocalLibraryFocus = staticCompositionLocalOf<LibraryFocus?> { null }

/** Names this control (before its `clickable` / `focusable`), so [LibraryFocus] can come back to it. */
internal fun Modifier.libraryPlace(key: String): Modifier = composed {
    val f = LocalLibraryFocus.current ?: return@composed this
    val r = remember(key) { FocusRequester() }
    DisposableEffect(f, key, r) {
        f.add(key, r)
        onDispose { f.remove(key, r) }
    }
    this.focusRequester(r).onFocusChanged { if (it.hasFocus) f.gained(key) else f.lost(key) }
}

/**
 * The way up and down between the chips, the row over the books and the books. Android takes the nearest
 * control by its centre: with the row's buttons at its right end, a chip or a book as wide as the screen
 * was always nearer, and the gamepad jumped over the row. Without a row, nothing changes.
 */
internal fun Modifier.downToNotice(): Modifier = composed {
    val f = LocalLibraryFocus.current ?: return@composed this
    focusProperties { f.notice?.let { down = it } }
}

/** On the row itself. */
internal fun Modifier.upToChips(): Modifier = composed {
    val f = LocalLibraryFocus.current ?: return@composed this
    focusProperties { f.chips?.let { up = it } }
}

/** On all the books: only the way out of them, at the top. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.upToNotice(): Modifier = composed {
    val f = LocalLibraryFocus.current ?: return@composed this
    focusProperties { exit = { if (it == FocusDirection.Up) f.notice ?: FocusRequester.Default else FocusRequester.Default } }.focusGroup()
}

/** Follows the pop-ups ([covered]) and touch / gamepad changes for [f]. */
@Composable
internal fun LibraryFocusKeeper(f: LibraryFocus, covered: Boolean) {
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    // At once: the pop-up is about to take the focus.
    SideEffect { if (covered) f.covered = true }
    LaunchedEffect(covered) { if (!covered && f.covered) f.uncovered() }
    LaunchedEffect(touch) { f.inputMode(touch) }
}

/** Puts the gamepad on [key] when the library wants it in the books and there are none ("Nothing matches"). */
@Composable
internal fun ArriveOn(key: String) {
    val f = LocalLibraryFocus.current ?: return
    remember(key) { key.also { f.contentReady() } }
    LaunchedEffect(key, f.wanted) {
        if (!f.pending || f.covered) return@LaunchedEffect
        f.go(key)
        f.arrived()
    }
}

/**
 * For a view of [items]: a closing book lands in it, and the gamepad is put in it when the library
 * opens, another shelf or group shows, or the item with the focus has gone. [reveal] scrolls to an
 * index if it isn't on screen, [onArrive] is told which one. [recent]: when the library opens, start
 * on the last book read (else on the first item).
 */
@Composable
internal fun ShelfArrival(items: List<ShelfItem>, recent: Boolean, onArrive: (ShelfItem) -> Unit = {}, reveal: suspend (Int) -> Unit) {
    val app = ThorApp.instance
    val f = LocalLibraryFocus.current ?: return
    remember(items) { items.also(f::itemsChange) }
    // A closing book: once the (re-sorted) books are laid out, make sure its place is on screen, so
    // the cover has somewhere to land. Not here (another shelf, a filter): the fallback place.
    val landing = app.landingBookId
    LaunchedEffect(landing, items) {
        val i = landing?.let { ShelfItems.indexOf(items, it) } ?: return@LaunchedEffect
        withFrameNanos {}
        reveal(i)
        onArrive(items[i])
    }
    LaunchedEffect(items, f.wanted) {
        if (!f.pending || items.isEmpty()) return@LaunchedEffect
        val closed = if (f.fresh) app.landingBookId ?: app.closedBookId else null
        val item = ShelfItems.start(items, closed, f.near, recent && f.fresh)
        if (f.covered) {
            // The app opens on Settings (after a restore): the gamepad waits, but without a book for the card the
            // bottom screen would be left to the launcher.
            if (f.fresh && !app.card.ready) app.card.follow(items[item].now.id)
            return@LaunchedEffect
        }
        withFrameNanos {}
        reveal(item)
        onArrive(items[item])
        if (!f.go(items[item].key)) {
            // Touch in use: nothing has the focus, but the gamepad will start there.
            f.mark(items[item].key)
            if (f.fresh) {
                app.ambient.show(items[item].cover, focus = true)
                app.card.follow(items[item].now.id)
            }
        }
        app.closedBookId = null
        f.arrived()
    }
}

/** The same as [ShelfArrival] for a list of [groups]: the gamepad goes to the one just [left], else to the first. */
@Composable
internal fun GroupArrival(groups: List<Pair<String, Int>>, left: String?, state: LazyListState) {
    val f = LocalLibraryFocus.current ?: return
    remember(groups) { groups.also { f.contentChanges(it.map { g -> groupPlace(g.first) }) } }
    LaunchedEffect(groups, f.wanted) {
        if (!f.pending || f.covered || groups.isEmpty()) return@LaunchedEffect
        val near = f.near
        val i = groups.indexOfFirst { groupPlace(it.first) == near }.takeIf { it >= 0 }
            ?: groups.indexOfFirst { it.first == left }.coerceAtLeast(0)
        withFrameNanos {}
        if (state.layoutInfo.visibleItemsInfo.none { it.index == i }) state.scrollToItem((i - 1).coerceAtLeast(0))
        val key = groupPlace(groups[i].first)
        if (!f.go(key)) f.mark(key)
        f.arrived()
    }
}

/** The same for items known by their [places] only (the Online shelf): next to the one that has gone, else the first. */
@Composable
internal fun PlacesArrival(places: List<String>, reveal: suspend (Int) -> Unit) {
    val f = LocalLibraryFocus.current ?: return
    remember(places) { places.also { f.contentChanges(it) } }
    LaunchedEffect(places, f.wanted) {
        if (!f.pending || f.covered || places.isEmpty()) return@LaunchedEffect
        val i = places.indexOf(f.near).coerceAtLeast(0)
        withFrameNanos {}
        reveal(i)
        if (!f.go(places[i])) f.mark(places[i])
        f.arrived()
    }
}

internal fun groupPlace(name: String) = "group:$name"
