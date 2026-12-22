package dev.thorreader.app.ui

import android.graphics.Bitmap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.CoverPalette
import dev.thorreader.app.io.CustomCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The colours of the book the app is about right now ([ThorApp.ambient]): the one with the
 * gamepad's focus, being inspected, or open. Only data: the moving background that draws it comes
 * with the next step of the redesign. Main thread only. While a palette is worked out the previous
 * one stays; nothing runs between two calls.
 *
 * [busy]: a book is open or inspected, so the focus moving behind it doesn't count.
 */
class Ambient(private val scope: CoroutineScope, private val busy: () -> Boolean, private val log: (String) -> Unit) {
    var palette by mutableStateOf(CoverPalette.NEUTRAL)
        private set

    /** The accent of [palette], on its own: what reads it redraws only when the accent changes. */
    var accent by mutableIntStateOf(CoverPalette.NEUTRAL.accent)
        private set

    private var shown: String? = null
    private var wanted: String? = null
    private var waiting = false
    private var job: Job? = null

    /** Take [book]'s colours: at once (Inspect, opening), or once the focus has settled on it ([focus]). */
    fun show(book: Book, focus: Boolean = false) =
        request("${book.id}:${CustomCovers.frontPath(book)}", book.title, focus) { ThorApp.instance.palettes.of(book) }

    /** The same for a catalog's book or series with the focus; [cover]: its picture as shown (null: it has none). */
    fun showOnline(key: String, title: String, cover: Bitmap?) = request("online:$key:${cover != null}", title, focus = true) {
        if (cover == null) CoverPalette.NEUTRAL else ThorApp.instance.palettes.ofOnline(key, title, cover)
    }

    /**
     * Ask for the palette [load] gives for [key]. A new request drops the one before, so running
     * through the library works out nothing until the focus rests for [Motion.FocusDebounce] ms.
     */
    fun request(key: String, title: String, focus: Boolean, load: suspend () -> CoverPalette) {
        // Already shown or on its way (but don't let "at once" wait for the focus delay).
        if (key == wanted && (focus || !waiting)) return
        job?.cancel()
        wanted = key
        waiting = focus
        job = scope.launch {
            if (focus) {
                delay(Motion.FocusDebounce.toLong())
                waiting = false
                if (busy()) {
                    wanted = shown
                    return@launch
                }
            }
            val p = load()
            shown = key
            palette = p
            accent = p.accent
            log("Ambient: palette '$title' (${p.kind})")
        }
    }
}

/** While this (or something in it) has the focus, the app takes the colours of [book]'s cover. */
fun Modifier.ambientFocus(book: Book): Modifier =
    whileFocused("${book.id}:${CustomCovers.frontPath(book)}") { ThorApp.instance.ambient.show(book, focus = true) }

/** Runs [action] when this gets the focus, and again if [key] changes while it has it. */
fun Modifier.whileFocused(key: Any?, action: () -> Unit): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(action)
    LaunchedEffect(focused, key) { if (focused) current() }
    onFocusChanged { focused = it.hasFocus }
}
