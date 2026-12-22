package dev.thorreader.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.ThorApp
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.metadata.Candidate
import dev.thorreader.app.metadata.Genres
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val COMICVINE_KEY_URL = "https://comicvine.gamespot.com/api"
const val METRON_URL = "https://metron.cloud"

/** A full-screen overlay panel in the house style (library only). */
@Composable
internal fun OverlayPanel(
    title: String,
    onClose: () -> Unit,
    /** Stays put above the scrolling content (e.g. Settings' tabs). */
    header: (@Composable () -> Unit)? = null,
    /** A new key starts the content scrolled to the top (e.g. another tab). */
    scrollKey: Any? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .popupFocus()
            .background(Color(0xCC000000))
            .tapOnly { onClose() },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(16.dp)
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .glassPanel(GlassKind.Frosted, RoundedCornerShape(Radius.Panel))
                .tapOnly {},
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (header != null) 4.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PopupFocusAnchor()
                    Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Chip("Close", icon = ThorIcons.Close) { onClose() }
                }
                header?.invoke()
            }
            androidx.compose.runtime.key(scrollKey) {
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content() }
            }
        }
    }
}

/** Settings' tabs: a segmented pill like the library's Library | Completed switch. */
@Composable
private fun SettingsTabs(current: SettingsTab, onSelect: (SettingsTab) -> Unit) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Surface.Row)
            .border(1.dp, HouseStyle.Hairline, RoundedCornerShape(50))
            .padding(3.dp),
    ) {
        SettingsTab.entries.forEach { t ->
            val selected = t == current
            Text(
                t.label,
                color = if (selected) OnAccent else Color.White,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .accentFill(selected)
                    .focusClick(RoundedCornerShape(50), if (selected) AccentRing else FocusRing.Inside) { onSelect(t) }
                    .padding(horizontal = 16.dp, vertical = 7.dp),
            )
        }
    }
}

/** Settings is split into these tabs (the long groups get their own). */
enum class SettingsTab(val label: String) {
    GENERAL("General"), ANIMATIONS("Animations"), LIBRARY("Library"),
    CATALOGS("Catalogs"), LISTS("Reading lists"), SYNC("Sync"),
}

/** One labelled text field. */
@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    singleLine: Boolean = true,
    hidden: Boolean = false,
    hint: String = "",
    number: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
        // Typing happens on the bottom screen (keyboard there); this shows the text live.
        TypingField(
            value, onChange,
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 44.dp else 80.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Surface.Row),
            shape = RoundedCornerShape(10.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            hint = hint.ifEmpty { label },
            kind = when {
                number -> TypingSession.Kind.NUMBER
                hidden -> TypingSession.Kind.SECRET
                !singleLine -> TypingSession.Kind.MULTILINE
                else -> TypingSession.Kind.TEXT
            },
        )
    }
}

// ---- Settings --------------------------------------------------------------------------------

@Composable
fun SettingsPanel() {
    val app = ThorApp.instance
    val settings = app.settings
    val scope = rememberCoroutineScope()
    val tab = app.settingsTab
    OverlayPanel(
        "Settings", onClose = { app.settingsOpen = false },
        header = { SettingsTabs(tab) { app.settingsTab = it } },
        scrollKey = tab,
    ) {
        when (tab) {
            SettingsTab.GENERAL -> GeneralTab()
            SettingsTab.ANIMATIONS -> AnimationsTab()
            SettingsTab.LIBRARY -> LibraryTab()
            SettingsTab.CATALOGS -> {
                CatalogsSection()
                AutoDownloadSection()
            }
            SettingsTab.LISTS -> TrackingSection()
            SettingsTab.SYNC -> SyncSection()
        }
    }
}

// (Page theme and Header & page number are set in the reader menu.)
@Composable
private fun GeneralTab() {
    val app = ThorApp.instance
    SectionLabel("Theme colour")
    ThemeColorPicker()

    SectionLabel("Reading mode for new books")
    Text(
        "The mode books open in, by type. A book whose mode you change while reading (or from its popup) keeps that one.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(
            t, listOf<dev.thorreader.app.ReadingMode?>(null) + dev.thorreader.app.ReadingMode.entries, app.settings.typeModes[t],
            { it?.title ?: "Last used" },
        ) { app.settings.updateTypeMode(t, it) }
    }

    SectionLabel("Endless scroll")
    Text(
        "Read by scrolling, the pages one under the other (webtoons, long strips, books), in the Top screen and Bottom " +
            "screen modes. By type; each book can also switch in its reading menu.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(t, listOf(false, true), app.settings.typeScroll[t] == true, { if (it) "Scroll" else "Pages" }) { app.settings.updateTypeScroll(t, it) }
    }

    SectionLabel("Controls")
    HoldToMenuRow()
    SelectButtonRow()
    SwipeSwapRow()

    SectionLabel("Screen")
    ScreenSaverRow()
    Text(
        "Protects the screens from burn-in: after this long without a touch or button they dim, then go black " +
            "(the first touch only wakes them). Everything also moves by a pixel or two now and then - only as a page turns, never while you read.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    ModeBadgeRow()

    SectionLabel("Bookmark")
    BookmarkColorPicker()

    SectionLabel("About")
    val version = remember {
        runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    Text("Thor Reader $version", color = Color.White, fontSize = 15.sp)
    Text(
        "Made for the AYN Thor. Uses MuPDF (AGPL), junrar, Apache Commons Compress, XZ for Java and commonmark.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    Chip("Show tutorial again") {
        app.restartTutorial()
        app.settingsOpen = false
    }
}

@Composable
private fun AnimationsTab() {
    SectionLabel("Background")
    BackgroundRow()
    Text(
        "Gentle: the colours drift for about 20 seconds after you pick another book, then stay still. Still: they never move.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    SectionLabel("Page turns")
    PageTurnStyleRow()
    PageTurnSpeedRow()
    ButtonTurnCornerRow()
    dev.thorreader.app.engine.TurnSupport.curlDisabledReason?.let {
        Text("Curl isn't available on this device right now, so Slide is used.", color = HouseStyle.Subtle, fontSize = 13.sp)
    }
    SectionLabel("Books and screens")
    BookAnimRows()
    SwapAnimRows()
    EdgeShadowRow()
    SectionLabel("Battery")
    LowBatteryRow()
    Text(
        "Below 15 % (not charging), pages fade, books open with a quick fade and the background stays still.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
}

@Composable
private fun LibraryTab() {
    SectionLabel("Watched folders")
    WatchedFoldersSection()

    SectionLabel("Grid")
    GridModeIconsRow()

    SectionLabel("Bottom screen")
    BookCardRow()
    Text(
        "In the Top screen mode, the bottom screen shows the selected book. Turn off to leave it free for other apps. " +
            "If another app takes the bottom screen, the details stay away: the round \"i\" button at the top of the library brings them back.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )

    SectionLabel("Hidden items")
    HiddenItemsSection()

    BookInfoSection()

    SectionLabel("Storage")
    StorageSection()
}

/**
 * Book info: online lookup and the ComicVine key. Collapsed to one line ("Book info · key saved"
 * and a check) once a key is saved and has tested OK; tap to expand. Expanded when there is no key.
 */
@Composable
private fun BookInfoSection() {
    val app = ThorApp.instance
    val settings = app.settings
    val scope = rememberCoroutineScope()
    val saved = app.lookup.secrets.comicVineKey
    var key by remember { mutableStateOf(saved ?: "") }
    var show by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val collapsible = !saved.isNullOrEmpty() && settings.comicVineKeyOk
    var open by remember { mutableStateOf(!collapsible) }
    // A key saved before this setting existed: test it once, quietly; if it works, fold the section.
    androidx.compose.runtime.LaunchedEffect(saved) {
        if (!saved.isNullOrEmpty() && !settings.comicVineKeyOk && settings.lookupOnline) {
            if (app.lookup.testKey(saved) == null) {
                settings.updateComicVineKeyOk(true)
                open = false
            }
        }
    }
    if (collapsible && !open) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Surface.Row)
                .focusClick(RoundedCornerShape(10.dp)) { open = true }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Tertiary, Modifier.folded(open = false))
            Text("BOOK INFO  ·  key saved", color = Ink.Tertiary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            ThorIcon(ThorIcons.Check, null, 16.dp, Ink.Tertiary)
        }
        return
    }
    if (collapsible) FoldHeader("Book info", true) { open = false } else SectionLabel("Book info")
    OnOffRow("Look up book info online", settings.lookupOnline) { on ->
        settings.updateLookupOnline(on)
        if (on) scope.launch(Dispatchers.IO) { app.lookup.enqueue(app.db.books().all().filter { it.lookupState == "off" }.map { it.id }, "turned on") }
    }
    Text(
        "Only book details (title, authors, series, genres, description, cover) are looked up: manga on AniList / MangaUpdates, " +
            "books on Open Library, comics on Metron / ComicVine. Your books themselves never leave the device.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    ChoiceRow("Manga info from", dev.thorreader.app.MangaSource.entries, settings.mangaSource, { it.label }) { settings.updateMangaSource(it) }
    ChoiceRow("Comic info from", dev.thorreader.app.ComicSource.entries, settings.comicSource, { it.label }) { settings.updateComicSource(it) }
    Text(
        "Best match asks every source (comics: the ones with a key or token below) and keeps the closest match. " +
            "Manga data from MangaUpdates (mangaupdates.com) and AniList; comic data from Metron (metron.cloud, CC BY-SA) and ComicVine.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    MetronTokenBlock()
    Text("ComicVine key (for comic info)", color = Color.White, fontSize = 14.sp)
    Field("API key", key, { key = it.trim(); message = null }, hidden = !show, hint = "Paste your ComicVine API key")
    fun test(k: String, then: (Boolean) -> Unit) {
        testing = true
        scope.launch {
            val err = app.lookup.testKey(k)
            message = err ?: "Key works"
            testing = false
            then(err == null)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(if (show) "Hide" else "Show") { show = !show }
        Chip("Save key", primary = true) {
            app.lookup.secrets.comicVineKey = key
            settings.updateComicVineKeyOk(false)
            message = if (key.isEmpty()) "Key removed." else "Key saved. Comics without info will be looked up."
            if (key.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    val ids = app.db.books().all().filter {
                        it.lookupState in setOf("nokey", "badkey", "review", "nomatch", "done (ComicInfo / file name)") &&
                            runCatching { BookFormat.valueOf(it.format).comic }.getOrDefault(false)
                    }.map { it.id }
                    app.lookup.enqueue(ids, "ComicVine key saved")
                }
                // A saved key that tests OK lets this section fold away next time.
                test(key) { ok -> if (ok) settings.updateComicVineKeyOk(true) }
            }
        }
        Chip(if (testing) "Testing…" else "Test key") {
            if (testing || key.isEmpty()) {
                if (key.isEmpty()) message = "Paste a key first."
                return@Chip
            }
            test(key) { ok -> if (ok && key == app.lookup.secrets.comicVineKey) settings.updateComicVineKeyOk(true) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip("Get a free key") { app.openWebPage(COMICVINE_KEY_URL) }
        Text("Free account, then copy the key from that page.", color = HouseStyle.Subtle, fontSize = 13.sp)
    }
    message?.let { HouseBadge(it, color = if (it == "Key works" || it.startsWith("Key saved") || it == "Key removed.") Color.White else HouseStyle.Warning) }
    Text(
        "Each person needs their own key: ComicVine limits how often one key may be used. " +
            "The key is stored encrypted on this device only.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    Chip("Look up all books again") { app.lookup.lookUpAllAgain() }
    Text(
        "When it's done, a window asks you to choose the right match for the books it wasn't sure about.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
}

/** The Metron API token: paste, show / hide, save (encrypted), test. */
@Composable
private fun MetronTokenBlock() {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf(app.lookup.secrets.metronToken ?: "") }
    var show by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    Text("Metron token (for comic info)", color = Color.White, fontSize = 14.sp)
    Field("API token", token, { token = it.trim(); message = null }, hidden = !show, hint = "Paste your Metron API token")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip(if (show) "Hide" else "Show") { show = !show }
        Chip("Save token", primary = true) {
            app.lookup.secrets.metronToken = token
            message = if (token.isEmpty()) "Token removed." else "Token saved. Comics without info will be looked up."
            if (token.isNotEmpty()) scope.launch(Dispatchers.IO) {
                val ids = app.db.books().all().filter {
                    it.lookupState in setOf("nokey", "badkey", "review", "nomatch", "done (ComicInfo / file name)") &&
                        runCatching { BookFormat.valueOf(it.format).comic }.getOrDefault(false)
                }.map { it.id }
                app.lookup.enqueue(ids, "Metron token saved")
            }
        }
        Chip(if (testing) "Testing…" else "Test token") {
            if (testing) return@Chip
            if (token.isEmpty()) {
                message = "Paste a token first."
                return@Chip
            }
            testing = true
            scope.launch {
                message = app.lookup.testMetronToken(token) ?: "Token works"
                testing = false
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Chip("Get a free account") { app.openWebPage(METRON_URL) }
        Text("Free account on metron.cloud, then create an API token in your profile.", color = HouseStyle.Subtle, fontSize = 13.sp)
    }
    message?.let { HouseBadge(it, color = if (it == "Token works" || it.startsWith("Token saved") || it == "Token removed.") Color.White else HouseStyle.Warning) }
}

@Composable
internal fun SectionLabel(t: String) {
    Text(t.uppercase(), color = Ink.Tertiary, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
}

/** One-time hint after importing comics without a ComicVine key. House style. */
@Composable
fun ComicVineHint() {
    val app = ThorApp.instance
    Row(
        Modifier
            .fillMaxWidth()
            .clip(HouseStyle.PanelShape)
            .background(HouseStyle.Background)
            .border(1.dp, HouseStyle.Hairline, HouseStyle.PanelShape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "Comic info (writer, artist, genre) needs a free Metron token or ComicVine key.",
            color = HouseStyle.TextColor, fontSize = HouseStyle.ItemTextSize, modifier = Modifier.weight(1f),
        )
        Chip("Get a free key") { app.openWebPage(COMICVINE_KEY_URL) }
        Chip("Settings") { app.settingsTab = SettingsTab.LIBRARY; app.settingsOpen = true; app.lookup.showKeyHint = false }
        RoundIconButton(ThorIcons.Close, "Close") { app.lookup.showKeyHint = false }
    }
}

// ---- Sync --------------------------------------------------------------------------------------

/**
 * Reading progress sync with a KOReader sync server - CrossPoint's (the Xteink X4) by default.
 * Sign in with the same account as on the X4; then it runs by itself.
 */
@Composable
private fun SyncSection() {
    val app = ThorApp.instance
    val sync = app.progressSync
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(sync.server) }
    var name by remember { mutableStateOf(sync.user) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    SectionLabel("Reading progress")
    Text(
        "Continue where you left off on another e-reader, and the other way round: CrossPoint (Xteink X4) and " +
            "KOReader (on Kobo, Kindle, PocketBook, Boox, Android) all use the same open sync. Use the same account " +
            "and the same book files on both. Kindle's own sync, Kobo's and Apple Books' are closed to other apps.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    if (sync.signedIn) {
        OnOffRow("Sync reading progress", sync.enabled) { sync.updateEnabled(it) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Signed in as ${sync.user} · ${sync.server.removePrefix("https://")}", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Chip("Sign out") {
                sync.logOut()
                password = ""
                message = null
            }
        }
        ChoiceRow("Match books by", listOf(false, true), sync.byFileName, { if (it) "File name" else "File contents" }) { sync.updateByFileName(it) }
        OnOffRow("Send book title and author", sync.sendBookInfo) { sync.updateSendBookInfo(it) }
        sync.status?.let { Text(it, color = HouseStyle.Subtle, fontSize = 13.sp) }
    } else {
        // Which reader's server: one tap for the common ones, or type your own (self-hosted, Calibre-Web...).
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Server", color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
            dev.thorreader.app.sync.ProgressSync.SERVERS.forEach { (label, url) ->
                Chip(label, server.trimEnd('/') == url) { server = url }
            }
            Chip("Your own", dev.thorreader.app.sync.ProgressSync.SERVERS.none { it.second == server.trimEnd('/') }) {
                if (dev.thorreader.app.sync.ProgressSync.SERVERS.any { it.second == server.trimEnd('/') }) server = "https://"
            }
        }
        Field("Server address", server, { server = it }, hint = dev.thorreader.app.sync.ProgressSync.DEFAULT_SERVER)
        Field("Username", name, { name = it })
        Field("Password", password, { password = it }, hidden = true)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            fun go(create: Boolean) {
                if (busy) return
                busy = true
                message = null
                sync.updateServer(server)
                scope.launch {
                    message = sync.logIn(name, password, create)
                    if (sync.signedIn) password = ""
                    busy = false
                }
            }
            Chip(if (busy) "Signing in…" else "Sign in", true) { go(false) }
            Chip("Create account") { go(true) }
        }
        Text(
            "Pick the server your other reader uses (CrossPoint's is the X4's default). Only an encrypted (https) connection is used.",
            color = HouseStyle.Subtle, fontSize = 12.sp,
        )
    }
    message?.let { Text(it, color = if (sync.signedIn) HouseStyle.Subtle else HouseStyle.Warning, fontSize = 13.sp) }
}

// ---- Watched folders ---------------------------------------------------------------------------

/**
 * Folders added with "Add folder" are watched: scanned again when the app comes back and every
 * few minutes, so new books appear, deleted ones leave and changed ones are read again.
 */
@Composable
private fun WatchedFoldersSection() {
    val app = ThorApp.instance
    val settings = app.settings
    val host = LocalHost.current
    Text(
        "Folders you add are kept up to date: new books appear, deleted files leave the library and changed files " +
            "are read again (reading position kept); a renamed or moved file stays the same book, and a book you remove " +
            "stays removed. Checked when the app comes to the front, at most every ${dev.thorreader.app.Settings.WATCH_INTERVAL_MIN} minutes.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    OnOffRow("Refresh automatically", settings.autoRefreshFolders) { settings.updateAutoRefreshFolders(it) }
    settings.watchedFolders.sorted().forEach { f ->
        val name by produceState(initialValue = folderLabel(f), f) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val tree = android.net.Uri.parse(f)
                    val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                        tree, android.provider.DocumentsContract.getTreeDocumentId(tree),
                    )
                    dev.thorreader.app.io.queryFileInfo(app, doc)?.name
                }.getOrNull() ?: folderLabel(f)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(folderLabel(f), color = HouseStyle.Subtle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Its books stay in the library; they just stop following the folder.
            Chip("Stop watching") { settings.removeWatchedFolder(f) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Chip("Add folder", icon = ThorIcons.Add) { host?.pickFolder() }
        if (settings.watchedFolders.isNotEmpty()) Chip("Refresh now", primary = true) { app.importer.refreshWatched("Refresh now", manual = true) }
    }
    app.importer.status?.let { HouseBadge(it) }
}

/** "primary:Books/Manga" -> "Books/Manga" (internal storage), else the raw document path. */
private fun folderLabel(treeUri: String): String {
    val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(treeUri)) }.getOrNull()
        ?: return treeUri
    val (volume, path) = id.substringBefore(':') to id.substringAfter(':', "")
    val where = if (volume == "primary") "Internal storage" else volume
    return if (path.isEmpty()) where else "$where/$path"
}

// ---- Catalogs (OPDS) ---------------------------------------------------------------------------

/**
 * OPDS catalogs: Calibre (content server or Calibre-Web), Kavita, Komga, or free ones. Open one
 * to browse and download books straight into the library.
 */
/**
 * Automatic downloads for series read from a catalog (Suwayomi…): volumes / chapters kept ahead
 * of the reader, and finished ones removed but the last few.
 */
@Composable
private fun AutoDownloadSection() {
    val app = ThorApp.instance
    val settings = app.settings
    if (app.catalogs.list.isEmpty()) return
    // A choice that deletes files waits for a plain "yes": (remove finished, from folders too).
    var asking by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    SectionLabel("Automatic downloads")
    Text(
        "For series you downloaded from a catalog (Suwayomi…), or linked to one in its Series info: when you close " +
            "a volume or chapter or reach its end, the next ones are downloaded from the catalog, and finished ones " +
            "can be removed. Other series are never touched, even with the same name.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    ChoiceRow("Download ahead", listOf(0, 1, 2, 3, 4, 5), settings.downloadAhead, { if (it == 0) "Off" else it.toString() }) {
        settings.updateDownloadAhead(it)
    }
    ChoiceRow(
        "Remove finished", listOf(-1, 0, 1, 2), settings.removeFinished,
        {
            when (it) {
                -1 -> "Never"
                0 -> "All"
                1 -> "All but the last"
                else -> "All but the last 2"
            }
        },
    ) {
        // Turning it on (from Never) asks first; changing how many are kept doesn't.
        if (it >= 0 && settings.removeFinished < 0) asking = it to settings.removeFromFolders
        else { settings.updateRemoveFinished(it); asking = null }
    }
    if (settings.removeFinished >= 0) {
        ChoiceRow(
            "Remove from", listOf(false, true), settings.removeFromFolders,
            { if (it) "Catalog downloads and watched folders" else "Catalog downloads only" },
        ) {
            if (it && !settings.removeFromFolders) asking = settings.removeFinished to true
            else { settings.updateRemoveFromFolders(it); asking = null }
        }
        if (settings.removeFromFolders) {
            Text(
                "Finished volumes in your watched folders (Mihon's downloads…) are deleted from the folder too.",
                color = HouseStyle.Warning, fontSize = 12.sp,
            )
        }
        if (app.online.folderDeleteRefused) {
            Text(
                "A watched folder doesn't allow deleting yet: add it again with Add folder (same folder) and allow access.",
                color = HouseStyle.Warning, fontSize = 12.sp,
            )
        }
    }
    asking?.let { (keep, folders) ->
        Text(
            if (folders && settings.removeFinished >= 0) {
                "Finished volumes and chapters in your watched folders (Mihon's downloads…) will be deleted from the " +
                    "folder for good, as soon as you move on from them. They can't be brought back."
            } else {
                "Finished volumes and chapters will be deleted for good (the file too), as soon as you move on from " +
                    "them" + (if (folders) ", in your watched folders too" else "") + ". They can't be brought back."
            },
            color = HouseStyle.Warning, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip("Turn on", primary = true) {
                settings.updateRemoveFinished(keep)
                settings.updateRemoveFromFolders(folders)
                asking = null
            }
            Chip("Cancel") { asking = null }
        }
    }
    Chip("Open the Downloads screen") {
        app.settingsOpen = false
        app.downloads.screenOpen = true
    }
    Text(
        when (settings.removeFinished) {
            -1 -> "Finished volumes stay in the library."
            0 -> "A finished volume or chapter is removed (file too) once you close it."
            1 -> "The last finished one stays; older finished ones are removed (file too)."
            else -> "The last two finished stay; older finished ones are removed (file too)."
        },
        color = HouseStyle.Subtle, fontSize = 12.sp,
    )
}

@Composable
private fun CatalogsSection() {
    val app = ThorApp.instance
    val catalogs = app.catalogs
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    SectionLabel("Catalogs (OPDS)")
    Text(
        "Browse a book catalog and download books straight into your library (they are saved in Download/Thor Reader): " +
            "Calibre's content server or Calibre-Web, Kavita, Komga, Suwayomi, or free catalogs.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
    catalogs.list.forEach { c ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(c.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(c.host + if (c.user != null) " · signed in as ${c.user}" else "", color = HouseStyle.Subtle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Chip("Open", primary = true) {
                app.settingsOpen = false
                app.browsing = c
            }
            Chip("Remove") { catalogs.remove(c) }
        }
    }
    // Free catalogs not added yet: one tap.
    val free = dev.thorreader.app.opds.Catalogs.FREE.filter { (_, u) -> catalogs.list.none { it.url == u } }
    if (free.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Free:", color = HouseStyle.Subtle, fontSize = 13.sp)
            free.forEach { (label, u) ->
                Chip(label, icon = ThorIcons.Add) {
                    if (busy) return@Chip
                    busy = true
                    message = null
                    scope.launch {
                        message = catalogs.add(label, u, null, null)?.let { "$label: $it" }
                        busy = false
                    }
                }
            }
        }
    }
    if (!adding) {
        Chip("Add a catalog", icon = ThorIcons.Add) { adding = true }
    } else {
        Field("Name (optional)", name, { name = it }, hint = "e.g. My Calibre")
        Field("Catalog address", url, { url = it }, hint = "https://your-server/opds")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { Field("Username (if needed)", user, { user = it }) }
            Box(Modifier.weight(1f)) { Field("Password (if needed)", password, { password = it }, hidden = true) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip(if (busy) "Checking…" else "Add", true) {
                if (busy) return@Chip
                busy = true
                message = null
                scope.launch {
                    val err = catalogs.add(name, url, user, password)
                    busy = false
                    if (err == null) {
                        adding = false
                        name = ""; url = "https://"; user = ""; password = ""
                        message = "Catalog added."
                    } else {
                        message = err
                    }
                }
            }
            Chip("Cancel") { adding = false; message = null }
        }
        Text(
            "Calibre: Preferences → Sharing over the net, then use https://<address>/opds. Calibre-Web: https://<address>/opds. " +
                "Kavita: the OPDS link in your user settings. Komga: https://<address>/opds/v1.2/catalog. " +
                "Suwayomi: its address on your network, e.g. 192.168.1.20:4567 (the OPDS path is added for you). " +
                "Plain http works only for servers on your own network; anything else needs https.",
            color = HouseStyle.Subtle, fontSize = 12.sp,
        )
    }
    message?.let { Text(it, color = if (it == "Catalog added.") HouseStyle.Subtle else HouseStyle.Warning, fontSize = 13.sp) }
}

// ---- Choose the right match ----------------------------------------------------------------------

/**
 * The books the online lookup wasn't sure about, one after the other: pick the right result
 * (top 5 from the book's sources), search again under another name, skip, or "None of these".
 */
@Composable
fun ReviewPanel(ids: List<Long>) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    var index by remember(ids) { mutableStateOf(0) }
    var book by remember { mutableStateOf<Book?>(null) }
    var candidates by remember { mutableStateOf<List<Candidate>?>(null) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(0) }

    fun close() { app.lookup.reviewing = null }
    fun next() { index++ }
    fun search(b: Book, typed: String?) {
        candidates = null
        error = null
        scope.launch {
            candidates = withContext(Dispatchers.IO) {
                runCatching { app.lookup.candidatesFor(b, typed) }
                    .onFailure { error = "Search failed: ${it.message ?: "no connection?"}" }
                    .getOrDefault(emptyList())
            }
        }
    }

    val id = ids.getOrNull(index)
    androidx.compose.runtime.LaunchedEffect(id) {
        if (id == null) {
            close()
            return@LaunchedEffect
        }
        val b = withContext(Dispatchers.IO) { app.db.books().get(id) }
        // Removed, or sorted out meanwhile (Edit info): on to the next one.
        if (b == null || !b.needsReview) {
            next()
            return@LaunchedEffect
        }
        book = b
        name = dev.thorreader.app.metadata.MetaApply.queryFor(b).name
        search(b, null)
    }

    OverlayPanel("Choose the right match", onClose = ::close) {
        val b = book
        if (b == null || id == null) {
            Text("Loading…", color = HouseStyle.Subtle, fontSize = 14.sp)
            return@OverlayPanel
        }
        Text(
            "Book ${index + 1} of ${ids.size}" + (if (chosen > 0) " · $chosen chosen" else ""),
            color = HouseStyle.Subtle, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BookCover(b, Modifier.size(72.dp, 104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(b.fileName, color = HouseStyle.Subtle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Not sure which one this is: pick it below.", color = HouseStyle.Warning, fontSize = 13.sp)
            }
        }
        Field("Search for", name, { name = it }, hint = "Series or title")
        Chip("Search again") { if (!busy) search(b, name) }
        when (val list = candidates) {
            null -> Text(error ?: "Searching…", color = if (error != null) HouseStyle.Warning else HouseStyle.Subtle, fontSize = 13.sp)
            else -> if (list.isEmpty()) {
                Text(error ?: "Nothing found. Try another name above.", color = HouseStyle.Subtle, fontSize = 13.sp)
            } else {
                list.forEach { c ->
                    CandidateRow(c, selected = false) {
                        if (busy) return@CandidateRow
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { app.lookup.applyChoice(b, c) }.isSuccess }
                            busy = false
                            if (ok) {
                                chosen++
                                next()
                            } else {
                                error = "Couldn't save that match. Try again."
                            }
                        }
                    }
                }
            }
        }
        if (busy) Text("Saving…", color = HouseStyle.Subtle, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip("Skip") { if (!busy) next() }
            Chip("None of these") {
                if (busy) return@Chip
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { app.lookup.dismissMatch(b) } }
                    next()
                }
            }
            Chip("Close") { close() }
        }
        Text(
            "Skip keeps it in \"Needs review\" for later. None of these keeps the book's own info and stops asking.",
            color = HouseStyle.Subtle, fontSize = 12.sp,
        )
    }
}

// ---- Edit info ---------------------------------------------------------------------------------

/** Edit a book's info by hand; edited fields are never changed by the online lookup. */
@Composable
fun EditInfoPanel(book: Book) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(book.title) }
    var authors by remember { mutableStateOf(book.author ?: "") }
    var series by remember { mutableStateOf(book.series ?: "") }
    var number by remember { mutableStateOf(book.seriesNumber?.let { formatNumber(it) } ?: "") }
    var published by remember { mutableStateOf(book.year?.toString() ?: "") }
    var type by remember { mutableStateOf(book.typeOverride) } // null = automatic
    var genres by remember { mutableStateOf(Genres.split(book.genres).joinToString(", ")) }
    var description by remember { mutableStateOf(book.description ?: "") }
    var candidates by remember { mutableStateOf<List<Candidate>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Candidate?>(null) }

    fun close() { app.editInfoBook = null }

    OverlayPanel("Edit info", onClose = ::close) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BookCover(book, Modifier.size(72.dp, 104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(book.fileName, color = HouseStyle.Subtle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val source = when (book.lookupState) {
                    "done" -> "Info found online"
                    "review", "nomatch" -> "Needs review: no confident match online"
                    "nokey" -> "Comic: add a Metron token or ComicVine key in Settings for online info"
                    "badkey" -> "The ComicVine key or Metron token was rejected"
                    "retry" -> "Online lookup will be retried"
                    "pending" -> "Waiting for online lookup"
                    "off" -> "Online lookup is off"
                    else -> "From the file"
                }
                Text(source, color = if (book.needsReview) HouseStyle.Warning else HouseStyle.Subtle, fontSize = 13.sp)
                listOfNotNull(book.publisher, book.year?.toString(), book.storyArc?.let { "Arc: $it" }).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                    Text(it, color = HouseStyle.Subtle, fontSize = 13.sp)
                }
                CustomCoverChoices(book)
            }
        }
        Field("Title", title, { title = it })
        Field("Authors (comma between names)", authors, { authors = it })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(3f)) { Field("Series", series, { series = it }) }
            Box(Modifier.weight(1f)) { Field("Number", number, { number = it.filter { c -> c.isDigit() || c == '.' } }, number = true) }
            Box(Modifier.weight(1f)) { Field("Published", published, { published = it.filter { c -> c.isDigit() }.take(4) }, hint = "Year", number = true) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Type", color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("Automatic (${LibraryLogic.typeOf(book.copy(typeOverride = null))})", type == null) { type = null }
                LibraryLogic.TYPES.forEach { t -> Chip(t, type == t) { type = t } }
            }
        }
        Field("Genres (comma between genres)", genres, { genres = it }, hint = "e.g. Fantasy, Adventure")
        Field("Description", description, { description = it }, singleLine = false)

        // --- Search online (only with "Look up book info online" on: otherwise nothing is contacted) ---
        if (!app.settings.lookupOnline) {
            Text("Turn on Look up book info online in Settings → Library to search.", color = HouseStyle.Subtle, fontSize = 13.sp)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(if (searching) "Searching…" else "Search online") {
                if (searching) return@Chip
                searching = true
                searchError = null
                val probe = book.copy(
                    title = title, author = authors.ifBlank { null }, series = series.ifBlank { null },
                    seriesNumber = number.toFloatOrNull(), typeOverride = type, isManga = book.isManga || type == LibraryLogic.MANGA,
                )
                scope.launch {
                    try {
                        candidates = withContext(Dispatchers.IO) { app.lookup.candidatesFor(probe) }
                        if (candidates.isNullOrEmpty()) searchError = "Nothing found. Try changing the title or series above."
                    } catch (e: Exception) {
                        searchError = when (e) {
                            is dev.thorreader.app.metadata.OfflineException -> "No connection. Check the Wi-Fi."
                            is dev.thorreader.app.metadata.BadKeyException -> "The ComicVine key or Metron token was rejected (Settings)."
                            else -> "Search failed: ${e.message}"
                        }
                    } finally {
                        searching = false
                    }
                }
            }
            Text("Pick a result to fill in the fields, then Save.", color = HouseStyle.Subtle, fontSize = 13.sp)
        }
        searchError?.let { HouseBadge(it, color = HouseStyle.Warning) }
        candidates?.forEach { c ->
            CandidateRow(c, selected = picked == c) {
                scope.launch {
                    val full = withContext(Dispatchers.IO) {
                        runCatching { app.lookup.withVolume(book, app.lookup.complete(c)) }.getOrDefault(c)
                    }
                    picked = c
                    val comic = runCatching { BookFormat.valueOf(book.format).comic }.getOrDefault(false)
                    title = when {
                        comic && full.series != null && full.volumeNumber != null ->
                            full.series + ", Vol. " + formatNumber(full.volumeNumber) + (full.volumeTitle?.let { ": $it" } ?: "")
                        comic && full.series != null -> full.series + (full.number?.let { " #" + formatNumber(it) } ?: "")
                        else -> full.title
                    }
                    if (full.authors.isNotEmpty()) authors = full.authors.joinToString(", ")
                    full.series?.let { series = it }
                    full.number?.let { number = formatNumber(it) }
                    full.year?.let { published = it.toString() }
                    if (full.genres.isNotEmpty()) genres = (Genres.split(genres.replace(',', ';')) + full.genres).distinct().joinToString(", ")
                    (full.volumeDescription ?: full.description)?.let { description = it }
                    if (full.isManga == true) type = LibraryLogic.MANGA
                }
            }
        }

        // --- Save ---
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip("Save", primary = true) {
                val newGenres = Genres.join(genres.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && Genres.isTag(it) })
                val updated = book.copy(
                    title = title.trim().ifEmpty { book.title },
                    author = authors.trim().ifEmpty { null },
                    series = series.trim().ifEmpty { null },
                    seriesNumber = number.toFloatOrNull(),
                    year = published.toIntOrNull()?.takeIf { it in 1000..2999 },
                    typeOverride = type,
                    genres = newGenres,
                    description = description.trim().ifEmpty { null },
                )
                // Remember which fields were changed by hand: the lookup leaves them alone.
                val changed = buildList {
                    if (updated.title != book.title) add("title")
                    if (updated.author != book.author) add("authors")
                    if (updated.series != book.series) add("series")
                    if (updated.seriesNumber != book.seriesNumber) add("number")
                    if (updated.year != book.year) add("year")
                    if (updated.genres != book.genres) add("genres")
                    if (updated.description != book.description) add("description")
                    if (updated.typeOverride != book.typeOverride) add("type")
                }
                val edited = ((book.editedFields?.split(',').orEmpty()) + changed).filter { it.isNotEmpty() }.distinct().joinToString(",").ifEmpty { null }
                val final = updated.copy(editedFields = edited, needsReview = false, lookupState = if (changed.isNotEmpty() || picked != null) "done" else book.lookupState)
                scope.launch(Dispatchers.IO) {
                    app.db.books().saveMeta(final)
                    android.util.Log.i(dev.thorreader.app.TAG, "Edit info saved for '${final.title}': edited ${changed.ifEmpty { listOf("nothing") }}")
                }
                close()
            }
            Chip("Cancel") { close() }
        }
    }
}

/**
 * Your own pictures for the front cover, spine and back cover, picked from internal storage or
 * the SD card (a check when one is set; Original / Default goes back to the original cover / the default spine or
 * back). Applied at once, independent of Save / Cancel. Spine and back show in Inspect.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CustomCoverChoices(book: Book) {
    val app = ThorApp.instance
    val host = LocalHost.current ?: return
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.FlowRow(
        Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Pictures:", color = HouseStyle.Subtle, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically))
        dev.thorreader.app.io.CustomCovers.Part.entries.forEach { part ->
            val custom = dev.thorreader.app.io.CustomCovers.has(book.id, part)
            Chip(part.label, custom, trailing = if (custom) ThorIcons.Check else null) {
                host.pickImage { uri ->
                    scope.launch { failed = !dev.thorreader.app.io.CustomCovers.set(app, book.id, part, uri) }
                }
            }
            if (custom) {
                Chip(if (part == dev.thorreader.app.io.CustomCovers.Part.FRONT) "Original" else "Default", icon = ThorIcons.Refresh) {
                    dev.thorreader.app.io.CustomCovers.reset(book.id, part)
                }
            }
        }
        // One back cover for every volume of the series (a volume's own still wins).
        val series = book.series?.takeIf { it.isNotBlank() }
        if (series != null) {
            val back = dev.thorreader.app.io.CustomCovers.Part.BACK
            val forSeries = dev.thorreader.app.io.CustomCovers.seriesFile(series, back) != null
            Chip("Back for whole series", forSeries, trailing = if (forSeries) ThorIcons.Check else null) {
                host.pickImage { uri ->
                    scope.launch { failed = !dev.thorreader.app.io.CustomCovers.setForSeries(app, series, back, uri) }
                }
            }
            if (forSeries) Chip("Series back", icon = ThorIcons.Refresh) { dev.thorreader.app.io.CustomCovers.resetSeries(series, back) }
        }
    }
    if (failed) Text("That file couldn't be opened as a picture.", color = HouseStyle.Warning, fontSize = 13.sp)
}

@Composable
private fun CandidateRow(c: Candidate, selected: Boolean, onPick: () -> Unit) {
    val app = ThorApp.instance
    val image by produceState<ImageBitmap?>(null, c.coverUrl) {
        value = c.coverUrl?.let { app.lookup.thumbnail(it)?.asImageBitmap() }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Accent.copy(alpha = 0.18f) else Surface.Row)
            .focusClick(onClick = onPick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(44.dp, 64.dp).clip(RoundedCornerShape(4.dp)).background(Surface.Track)) {
            image?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f)) {
            Text(c.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(c.year?.toString(), c.authors.take(2).joinToString(", ").ifEmpty { null }, c.publisher).joinToString(" · "),
                color = SubtleText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            HouseBadge(c.source)
            Spacer(Modifier.width(1.dp))
            Text("match ${(c.score * 100).toInt()}%", color = SubtleText, fontSize = 11.sp)
        }
    }
}

/**
 * Cache limit and "Clear cache": unpacked comics, layouts, converted books and lookup answers,
 * all re-created when needed. Covers and the library itself are never removed.
 */
@Composable
private fun StorageSection() {
    val app = ThorApp.instance
    val settings = app.settings
    val scope = rememberCoroutineScope()
    var bytes by remember { mutableStateOf<Long?>(null) }
    var cleared by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(cleared, settings.cacheLimitMb) {
        bytes = withContext(dev.thorreader.app.Background.dispatcher) { dev.thorreader.app.io.CacheBudget.totalBytes(app) }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Cache limit", color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        dev.thorreader.app.io.CacheBudget.CHOICES_MB.forEach { mb ->
            Chip(if (mb >= 1000) "${mb / 1000} GB" else "$mb MB", settings.cacheLimitMb == mb) {
                settings.updateCacheLimit(mb)
                app.trimCaches()
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "In use: " + (bytes?.let { "%.0f MB".format(it / 1048576.0) } ?: "…"),
            color = HouseStyle.Subtle, fontSize = 13.sp, modifier = Modifier.weight(1f),
        )
        Chip("Clear cache") {
            scope.launch {
                val freed = withContext(dev.thorreader.app.Background.dispatcher) { dev.thorreader.app.io.CacheBudget.clear(app) }
                cleared = "Freed %.0f MB".format(freed / 1048576.0)
            }
        }
    }
    cleared?.let { HouseBadge(it) }
    Text(
        "Unpacked comics, page layouts, converted books and saved online answers. They are made again " +
            "when needed (the first page of a book may take a little longer once). Covers and your library stay.",
        color = HouseStyle.Subtle, fontSize = 13.sp,
    )
}
