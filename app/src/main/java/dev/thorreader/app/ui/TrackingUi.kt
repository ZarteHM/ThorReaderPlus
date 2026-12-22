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
import androidx.compose.ui.text.style.TextOverflow
import dev.thorreader.app.ThorApp
import dev.thorreader.app.tracking.Service
import dev.thorreader.app.tracking.TrackApi
import dev.thorreader.app.tracking.Tracking
import dev.thorreader.app.tracking.Work
import kotlinx.coroutines.launch

/**
 * Settings → Reading lists: connect AniList / MyAnimeList (manga) and Hardcover
 * (books); see and fix which work each series or book is linked to.
 */
@Composable
internal fun TrackingSection() {
    val app = ThorApp.instance
    val t = app.tracking
    SectionLabel("Reading lists", first = true)
    HelpText(
        "Keep your lists up to date by themselves: when you close a manga volume or chapter, AniList and MyAnimeList " +
            "move to it (\"Reading\", then \"Completed\" at the end of the series); a book moves on Hardcover. " +
            "Lists only ever go forward. Nothing is sent until you connect an account.",
    )
    ServiceRow(Service.ANILIST, Tracking.ANILIST_DEV_PAGE)
    ServiceRow(Service.MAL, Tracking.MAL_DEV_PAGE)
    HardcoverRow()
    if (t.accounts.isNotEmpty()) {
        OnOffRow("Update my lists when I close a book", t.enabled) { t.updateEnabled(it) }
        LinksList()
        if (t.activity.isNotEmpty()) {
            SectionLabel("Recent updates")
            t.activity.take(6).forEach { Text("• $it", Modifier.padding(horizontal = SettingPad), color = Ink.Primary, style = HelpStyle, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun ServiceRow(s: Service, devPage: String) {
    val app = ThorApp.instance
    val t = app.tracking
    var clientId by remember { mutableStateOf(t.clientId(s)) }
    var message by remember { mutableStateOf<String?>(null) }
    val name = t.accounts[s]
    val step = rememberStep(name != null)
    StepColumn(step) {
        if (name != null) ConnectedRow(s, name, step.start)
        else EntryRow(s.label) {
            GlassButton("Connect", step.start) {
                t.setClientId(s, clientId)
                message = t.connect(s)
            }
        }
        // Only needed when this build has no id of its own: create a free "app" on the site.
        if (name == null && t.builtInClientId(s).isBlank()) {
            Field("${s.label} Client ID", clientId, { clientId = it; t.setClientId(s, it) }, setting = true)
            HelpText("Create an app on the site (type \"other\" / \"android\"), redirect URL ${TrackApi.REDIRECT}, then paste its Client ID here.")
            GlassButton("Create one") { app.openWebPage(devPage) }
        }
        (message ?: t.status[s])?.let { HelpText(it) }
    }
}

/** A connected account. "Disconnect" asks first, in its place. */
@Composable
private fun ConnectedRow(s: Service, name: String, start: Modifier) {
    val t = ThorApp.instance.tracking
    AskFirst(
        "Disconnect ${s.label}?", "Its list is no longer updated. What is already on it stays; connect again any time.", "Disconnect",
        onYes = { t.disconnect(s) },
    ) { button, ask ->
        EntryRow(s.label, "Connected as $name") { GlassButton("Disconnect", button.then(start), onClick = ask) }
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
            Field("Hardcover API token", token, { token = it }, hidden = true, setting = true)
            HelpText("On hardcover.app: Settings → API, copy the token, then Paste it here.")
            ButtonRow {
                GlassButton(if (busy) "Checking…" else "Connect", step.start) {
                    if (busy) return@GlassButton
                    busy = true
                    scope.launch {
                        t.saveHardcoverToken(token)
                        if (t.connected(s)) token = ""
                        busy = false
                    }
                }
                GlassButton("Get my token") { app.openWebPage(TrackApi.Hardcover.TOKEN_PAGE) }
            }
        }
        t.status[s]?.let { HelpText(it) }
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
        HelpText("Your series and books show here after you read them.")
        return
    }
    val toLink = rows.filter { (k, _, s) -> t.link(s, k) == null && t.missing(s, k) }
    SectionLabel("Linked series and books")
    if (toLink.isNotEmpty()) HelpText("${toLink.size} to link", Ink.WarningOnRow)
    // The ones waiting for a choice first.
    (toLink + (rows - toLink.toSet())).forEach { (key, name, s) ->
        val link = t.link(s, key)
        androidx.compose.runtime.key(key, s) {
            val open = editing == s to key
            val step = rememberStep(open)
            StepColumn(step) {
                EntryRow(
                    name,
                    "${s.label}: " + when {
                        link == null && t.missing(s, key) -> "not found for sure, choose it"
                        link == null -> "linked on the next update"
                        link.id == Tracking.NOT_TRACKED -> "not tracked"
                        else -> link.title
                    },
                    if (link == null && t.missing(s, key)) Ink.WarningOnRow else Ink.Secondary,
                ) { GlassButton(if (link == null) "Choose" else "Change", step.start) { editing = if (open) null else s to key } }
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
    Field("Search ${s.label}", term, { term = it }, setting = true)
    ButtonRow {
        GlassButton(if (busy) "Searching…" else "Search") { go() }
        GlassButton("Don't track") { t.setLink(s, key, null); done() }
        if (t.link(s, key) != null) GlassButton("Find again later") { t.unlink(s, key); done() }
    }
    results?.let { list ->
        if (list.isEmpty()) HelpText("Nothing found.")
        list.forEach { w ->
            val extra = listOfNotNull(
                w.year?.toString(),
                w.authors.firstOrNull(),
                w.volumes?.let { "$it vol." },
                w.chapters?.let { "$it ch." },
                w.pages?.let { "$it p." },
            ).joinToString(" · ")
            EntryRow(w.title, extra.ifEmpty { null }) { GlassButton("This one") { t.setLink(s, key, w); done() } }
        }
    }
}
