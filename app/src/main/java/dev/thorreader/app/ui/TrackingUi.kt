package dev.thorreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    SectionLabel("Reading lists")
    Text(
        "Keep your lists up to date by themselves: when you close a manga volume or chapter, AniList and MyAnimeList " +
            "move to it (\"Reading\", then \"Completed\" at the end of the series); a book moves on Hardcover. " +
            "Lists only ever go forward. Nothing is sent until you connect an account.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    ServiceRow(Service.ANILIST, Tracking.ANILIST_DEV_PAGE)
    ServiceRow(Service.MAL, Tracking.MAL_DEV_PAGE)
    HardcoverRow()
    if (t.accounts.isNotEmpty()) {
        OnOffRow("Update my lists when I close a book", t.enabled) { t.updateEnabled(it) }
        LinksList()
        if (t.activity.isNotEmpty()) {
            Text("Recent updates", color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
            t.activity.take(6).forEach { Text("• $it", color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s.label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (name != null) {
            Text("Connected as $name", color = HouseStyle.Subtle, fontSize = 13.sp)
            Chip("Disconnect") { t.disconnect(s) }
        } else {
            Chip("Connect", primary = true) {
                t.setClientId(s, clientId)
                message = t.connect(s)
            }
        }
    }
    if (name == null) {
        // Only needed when this build has no id of its own: create a free "app" on the site.
        if (t.builtInClientId(s).isBlank()) {
            Field("${s.label} Client ID", clientId, { clientId = it; t.setClientId(s, it) })
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Chip("Create one") { app.openWebPage(devPage) }
                Text(
                    "Create an app on the site (type \"other\" / \"android\"), redirect URL ${TrackApi.REDIRECT}, then paste its Client ID here.",
                    color = HouseStyle.Subtle, fontSize = 12.sp,
                )
            }
        }
    }
    (message ?: t.status[s])?.let { Text(it, color = HouseStyle.Subtle, fontSize = 13.sp) }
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(s.label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        if (name != null) {
            Text("Connected as $name", color = HouseStyle.Subtle, fontSize = 13.sp)
            Chip("Disconnect") { t.disconnect(s) }
        }
    }
    if (name == null) {
        Field("Hardcover API token", token, { token = it }, hidden = true)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(if (busy) "Checking…" else "Connect", true) {
                if (busy) return@Chip
                busy = true
                scope.launch {
                    t.saveHardcoverToken(token)
                    if (t.connected(s)) token = ""
                    busy = false
                }
            }
            Chip("Get my token") { app.openWebPage(TrackApi.Hardcover.TOKEN_PAGE) }
        }
        Text("On hardcover.app: Settings → API, copy the token, then Paste it here.", color = HouseStyle.Subtle, fontSize = 12.sp)
    }
    t.status[s]?.let { Text(it, color = HouseStyle.Subtle, fontSize = 13.sp) }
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
        Text("Your series and books show here after you read them.", color = HouseStyle.Subtle, fontSize = 13.sp)
        return
    }
    val toLink = rows.filter { (k, _, s) -> t.link(s, k) == null && t.missing(s, k) }
    Text(
        if (toLink.isEmpty()) "Linked series and books" else "Linked series and books · ${toLink.size} to link",
        color = if (toLink.isEmpty()) HouseStyle.Subtle else HouseStyle.Warning, fontSize = HouseStyle.TextSize,
    )
    // The ones waiting for a choice first.
    (toLink + (rows - toLink.toSet())).forEach { (key, name, s) ->
        val link = t.link(s, key)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${s.label}: " + when {
                        link == null && t.missing(s, key) -> "not found for sure, choose it"
                        link == null -> "linked on the next update"
                        link.id == Tracking.NOT_TRACKED -> "not tracked"
                        else -> link.title
                    },
                    color = if (link == null && t.missing(s, key)) HouseStyle.Warning else HouseStyle.Subtle,
                    fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Chip(if (link == null) "Choose" else "Change") { editing = if (editing == s to key) null else s to key }
        }
        if (editing == s to key) LinkPicker(s, key, name) { editing = null }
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
    Field("Search ${s.label}", term, { term = it })
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Chip(if (busy) "Searching…" else "Search", true) { go() }
        Chip("Don't track") { t.setLink(s, key, null); done() }
        if (t.link(s, key) != null) Chip("Find again later") { t.unlink(s, key); done() }
    }
    results?.let { list ->
        if (list.isEmpty()) Text("Nothing found.", color = HouseStyle.Subtle, fontSize = 13.sp)
        list.forEach { w ->
            val extra = listOfNotNull(
                w.year?.toString(),
                w.authors.firstOrNull(),
                w.volumes?.let { "$it vol." },
                w.chapters?.let { "$it ch." },
                w.pages?.let { "$it p." },
            ).joinToString(" · ")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(w.title, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (extra.isNotEmpty()) Text(extra, color = HouseStyle.Subtle, fontSize = 12.sp, maxLines = 1)
                }
                Chip("This one") { t.setLink(s, key, w); done() }
            }
        }
    }
}
