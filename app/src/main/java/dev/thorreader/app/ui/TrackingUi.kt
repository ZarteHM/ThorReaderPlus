package dev.thorreader.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.facts
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.tracking.Service
import dev.thorreader.app.tracking.TrackApi
import dev.thorreader.app.tracking.TrackNote
import dev.thorreader.app.tracking.Tracking
import dev.thorreader.app.tracking.Work
import dev.thorreader.app.uiCount
import kotlinx.coroutines.launch

/**
 * Settings → Reading lists: connect AniList / MyAnimeList (manga) and Hardcover
 * (books); see and fix which work each series or book is linked to.
 */
@Composable
internal fun TrackingSection() {
    val app = ThorApp.instance
    val t = app.tracking
    SectionLabel(stringResource(R.string.settings_lists), first = true)
    HelpText(stringResource(R.string.track_help))
    ServiceRow(Service.ANILIST, Tracking.ANILIST_DEV_PAGE)
    ServiceRow(Service.MAL, Tracking.MAL_DEV_PAGE)
    HardcoverRow()
    if (t.accounts.isNotEmpty()) {
        OnOffRow(stringResource(R.string.track_on_close), t.enabled) { t.updateEnabled(it) }
        LinksList()
        if (t.activity.isNotEmpty()) {
            SectionLabel(stringResource(R.string.track_recent))
            t.activity.take(6).forEach { Text("• ${TrackNote.read(it).read()}", Modifier.padding(horizontal = SettingPad), color = Ink.Primary, style = HelpStyle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun ServiceRow(s: Service, devPage: String) {
    val app = ThorApp.instance
    val t = app.tracking
    var clientId by remember { mutableStateOf(t.clientId(s)) }
    var message by remember { mutableStateOf<UiText?>(null) }
    val name = t.accounts[s]
    val step = rememberStep(name != null)
    StepColumn(step) {
        if (name != null) ConnectedRow(s, name, step.start)
        else EntryRow(s.label) {
            GlassButton(stringResource(R.string.connect), step.start) {
                t.setClientId(s, clientId)
                message = t.connect(s)
            }
        }
        // Only needed when this build has no id of its own: create a free "app" on the site.
        if (name == null && t.builtInClientId(s).isBlank()) {
            Field(stringResource(R.string.track_client_id, s.label), clientId, { clientId = it; t.setClientId(s, it) }, setting = true, latin = true)
            HelpText(stringResource(R.string.track_client_help, TrackApi.REDIRECT))
            GlassButton(stringResource(R.string.track_create_one)) { app.openWebPage(devPage) }
        }
        (message ?: t.status[s])?.let { HelpText(it.read()) }
    }
}

/** A connected account. "Disconnect" asks first, in its place. */
@Composable
private fun ConnectedRow(s: Service, name: String, start: Modifier) {
    val t = ThorApp.instance.tracking
    AskFirst(
        stringResource(R.string.track_disconnect_ask, s.label), stringResource(R.string.track_disconnect_detail), stringResource(R.string.disconnect),
        onYes = { t.disconnect(s) },
    ) { button, ask ->
        EntryRow(s.label, stringResource(R.string.track_connected_as, name)) { GlassButton(stringResource(R.string.disconnect), button.then(start), onClick = ask) }
    }
}

@Composable
private fun HardcoverRow() {
    val app = ThorApp.instance
    val t = app.tracking
    val s = Service.HARDCOVER
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val name = t.accounts[s]
    val step = rememberStep(name != null)
    StepColumn(step) {
        if (name != null) ConnectedRow(s, name, step.start)
        else {
            EntryRow(s.label)
            Field(stringResource(R.string.track_token), token, { token = it }, hidden = true, setting = true)
            HelpText(stringResource(R.string.track_token_help))
            ButtonRow {
                GlassButton(stringResource(if (busy) R.string.checking else R.string.connect), step.start) {
                    if (busy) return@GlassButton
                    busy = true
                    scope.launch {
                        t.saveHardcoverToken(token)
                        if (t.connected(s)) token = ""
                        busy = false
                    }
                }
                GlassButton(stringResource(R.string.track_get_token)) { app.openWebPage(TrackApi.Hardcover.TOKEN_PAGE) }
            }
        }
        t.status[s]?.let { HelpText(it.read()) }
    }
}

/** Every series / book met so far, with the work it is linked to on each connected site. */
@Composable
private fun LinksList() {
    val t = ThorApp.instance.tracking
    @Suppress("UNUSED_VARIABLE") val v = t.linksVersion // redraw when links change
    var editing by remember { mutableStateOf<Pair<Service, String>?>(null) }
    // Those waiting under "To link" are looked for again each time this opens, and after signing in.
    LaunchedEffect(t.accounts.keys.toSet()) { t.retryMissing() }
    val rows = t.known.entries.sortedBy { it.value.lowercase() }.flatMap { (key, name) ->
        t.servicesFor(key).filter { t.connected(it) }.map { Triple(key, name, it) }
    }
    if (rows.isEmpty()) {
        HelpText(stringResource(R.string.track_empty))
        return
    }
    val toLink = rows.filter { (k, _, s) -> t.link(s, k) == null && t.missing(s, k) }
    SectionLabel(stringResource(R.string.track_linked_title))
    if (toLink.isNotEmpty()) HelpText(pluralStringResource(R.plurals.track_to_link, toLink.size, toLink.size), Ink.WarningOnRow)
    // The ones waiting for a choice first.
    (toLink + (rows - toLink.toSet())).forEach { (key, name, s) ->
        val link = t.link(s, key)
        androidx.compose.runtime.key(key, s) {
            val open = editing == s to key
            val step = rememberStep(open)
            StepColumn(step) {
                EntryRow(
                    name,
                    stringResource(
                        R.string.named_fact, s.label,
                        when {
                            link == null && t.missing(s, key) -> stringResource(R.string.track_not_sure)
                            link == null -> stringResource(R.string.track_link_later)
                            link.id == Tracking.NOT_TRACKED -> stringResource(R.string.track_not_tracked)
                            else -> link.title
                        },
                    ),
                    if (link == null && t.missing(s, key)) Ink.WarningOnRow else Ink.Secondary,
                ) { GlassButton(stringResource(if (link == null) R.string.choose else R.string.change), step.start) { editing = if (open) null else s to key } }
                if (open) LinkPicker(s, key, name) { editing = null }
            }
        }
    }
}

@Composable
private fun LinkPicker(s: Service, key: String, name: String, done: () -> Unit) {
    val t = ThorApp.instance.tracking
    val scope = rememberCoroutineScope()
    var term by remember { mutableStateOf(name) }
    var results by remember { mutableStateOf<List<Work>?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun go() {
        if (busy) return
        busy = true
        scope.launch {
            results = t.search(s, term, name)
            busy = false
        }
    }
    // Suggestions straight away: the series' name and its shorter forms, closest first.
    LaunchedEffect(s, key) { go() }
    BackLevel(done)
    Field(stringResource(R.string.track_search, s.label), term, { term = it }, setting = true)
    ButtonRow {
        GlassButton(stringResource(if (busy) R.string.searching else R.string.search)) { go() }
        GlassButton(stringResource(R.string.track_dont)) { t.setLink(s, key, null); done() }
        if (t.link(s, key) != null) GlassButton(stringResource(R.string.track_later)) { t.unlink(s, key); done() }
    }
    results?.let { list ->
        if (list.isEmpty()) HelpText(stringResource(R.string.track_nothing))
        list.forEach { w ->
            val extra = facts(
                w.year?.let { plain("$it") },
                w.authors.firstOrNull()?.let(::plain),
                w.volumes?.let { uiCount(R.plurals.track_volumes, it) },
                w.chapters?.let { uiCount(R.plurals.chapters_short, it) },
                w.pages?.let { uiCount(R.plurals.track_pages, it) },
            )
            EntryRow(w.title, extra?.read()) { GlassButton(stringResource(R.string.track_this_one)) { t.setLink(s, key, w); done() } }
        }
    }
}
