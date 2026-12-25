package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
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

/** One labelled text field. [setting]: as in Settings, and scrolled into view while it is typed in. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    singleLine: Boolean = true,
    hidden: Boolean = false,
    hint: String = "",
    number: Boolean = false,
    modifier: Modifier = Modifier,
    setting: Boolean = false,
) {
    val shape = RoundedCornerShape(if (setting) Radius.Field else 10.dp)
    val view = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    // The keyboard on the same screen (Bottom screen mode) leaves the sheet half its height.
    if (setting) LaunchedEffect(typing) {
        if (!typing) return@LaunchedEffect
        repeat(3) { withFrameNanos {} } // laid out in what is left
        view.bringIntoView()
    }
    Column(Modifier.bringIntoViewRequester(view), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (setting) Text(label.uppercase(), Modifier.padding(horizontal = 12.dp), style = TypeScale.Overline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else Text(label, color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
        // Typing happens on the bottom screen (keyboard there); this shows the text live.
        TypingField(
            value, onChange,
            modifier
                .fillMaxWidth()
                .heightIn(min = if (singleLine) 44.dp else 80.dp)
                .clip(shape)
                .background(Surface.Row),
            shape = shape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            hint = hint,
            label = label,
            kind = when {
                number -> TypingSession.Kind.NUMBER
                hidden -> TypingSession.Kind.SECRET
                !singleLine -> TypingSession.Kind.MULTILINE
                else -> TypingSession.Kind.TEXT
            },
            onTyping = { typing = it },
        )
    }
}

// ---- Settings --------------------------------------------------------------------------------

/** What the open tab of the Settings sheet ([SettingsPanel]) shows, one under the other. */
@Composable
internal fun SettingsTabContent(tab: SettingsTab) = when (tab) {
    SettingsTab.GENERAL -> GeneralTab()
    SettingsTab.ANIMATIONS -> AnimationsTab()
    SettingsTab.LIBRARY -> LibraryTab()
    SettingsTab.JOURNAL -> JournalTab()
    SettingsTab.CATALOGS -> {
        CatalogsSection()
        AutoDownloadSection()
    }
    SettingsTab.LISTS -> TrackingSection()
    SettingsTab.SYNC -> SyncSection()
    SettingsTab.BACKUP -> BackupTab()
    SettingsTab.ABOUT -> AboutTab()
}

// (Page theme and Header & page number are set in the reader menu.)
@Composable
private fun GeneralTab() {
    val app = ThorApp.instance
    SectionLabel("Theme colour", first = true)
    ThemeColorPicker()

    SectionLabel("Reading mode for new books")
    HelpText(
        "The mode books open in, by type. A book whose mode you change while reading (or from its popup) keeps that one.",
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(
            t, listOf<dev.thorreader.app.ReadingMode?>(null) + dev.thorreader.app.ReadingMode.entries, app.settings.typeModes[t],
            { it?.title ?: "Last used" },
        ) { app.settings.updateTypeMode(t, it) }
    }

    SectionLabel("Endless scroll")
    HelpText(
        "Read by scrolling, the pages one under the other (webtoons, long strips, books), in the Top screen and Bottom " +
            "screen modes. By type; each book can also switch in its reading menu.",
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(t, listOf(false, true), app.settings.typeScroll[t] == true, { if (it) "Scroll" else "Pages" }) { app.settings.updateTypeScroll(t, it) }
    }

    SectionLabel("Controls")
    HoldToMenuRow()
    SelectButtonRow()
    SwipeSwapRow()

    SectionLabel("Screen", icon = ThorIcons.Brightness)
    ScreenSaverRow()
    HelpText(
        "Protects the screens from burn-in: after this long without a touch or button they dim, then go black " +
            "(the first touch only wakes them). Everything also moves by a pixel or two now and then - only as a page turns, never while you read.",
    )
    ModeBadgeRow()

    SectionLabel("Bookmark and highlight colour", icon = ThorIcons.Bookmark)
    BookmarkColorPicker()
}

@Composable
private fun AnimationsTab() {
    SectionLabel("Background", first = true)
    BackgroundRow()
    HelpText(
        "Gentle: the colours drift for about 20 seconds after you pick another book, then stay still. Still: they never move. " +
            "You'll see it once you close Settings and pick another book.",
    )
    SectionLabel("Page turns")
    PageTurnStyleRow()
    PageTurnSpeedRow()
    ButtonTurnCornerRow()
    dev.thorreader.app.engine.TurnSupport.curlDisabledReason?.let {
        HelpText("Curl isn't available on this device right now, so Slide is used.")
    }
    SectionLabel("Books and screens")
    BookAnimRows()
    SwapAnimRows()
    EdgeShadowRow()
    SectionLabel("Battery", icon = ThorIcons.Battery)
    LowBatteryRow()
    HelpText(
        "Below 15 % (not charging), pages fade, books open with a quick fade and the background stays still.",
    )
}

@Composable
private fun LibraryTab() {
    SectionLabel("Watched folders", first = true)
    WatchedFoldersSection()

    SectionLabel("Grid")
    GridModeIconsRow()

    SectionLabel("Bottom screen")
    BookCardRow()
    HelpText(
        "In the Top screen mode, the bottom screen shows the selected book. Turn off to leave it free for other apps. " +
            "If another app takes the bottom screen, the details stay away: the round \"i\" button at the top of the library brings them back.",
    )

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
    val saved = app.lookup.secrets.comicVineKey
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
    // Typed but not saved: kept here, in memory only, while the section is folded.
    val key = remember { mutableStateOf(saved ?: "") }
    val token = remember { mutableStateOf(app.lookup.secrets.metronToken ?: "") }
    val folded = collapsible && !open
    val step = rememberStep(folded)
    StepColumn(step) {
        if (collapsible) {
            FoldHeader(if (folded) "Book info · key saved" else "Book info", open, step.start, if (folded) ThorIcons.Check else null) { open = !open }
        } else SectionLabel("Book info")
        if (!folded) BookInfoRows(key, token)
    }
}

/** The lookup's settings, once unfolded. */
@Composable
private fun BookInfoRows(typedKey: MutableState<String>, typedToken: MutableState<String>) {
    val app = ThorApp.instance
    val settings = app.settings
    val scope = rememberCoroutineScope()
    var key by typedKey
    var show by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    OnOffRow("Look up book info online", settings.lookupOnline) { on ->
        settings.updateLookupOnline(on)
        if (on) scope.launch(Dispatchers.IO) { app.lookup.enqueue(app.db.books().all().filter { it.lookupState == "off" }.map { it.id }, "turned on") }
    }
    HelpText(
        "Only book details (title, authors, series, genres, description, cover) are looked up: manga on AniList / MangaUpdates, " +
            "books on Open Library, comics on Metron / ComicVine. Your books themselves never leave the device.",
    )
    ChoiceRow("Manga info from", dev.thorreader.app.MangaSource.entries, settings.mangaSource, { it.label }) { settings.updateMangaSource(it) }
    ChoiceRow("Comic info from", dev.thorreader.app.ComicSource.entries, settings.comicSource, { it.label }) { settings.updateComicSource(it) }
    HelpText(
        "Best match asks every source (comics: the ones with a key or token below) and keeps the closest match. " +
            "Manga data from MangaUpdates (mangaupdates.com) and AniList; comic data from Metron (metron.cloud, CC BY-SA) and ComicVine.",
    )
    MetronTokenBlock(typedToken)
    Field("ComicVine key (for comic info)", key, { key = it.trim(); message = null }, hidden = !show, hint = "Paste your ComicVine API key", setting = true)
    message?.let { HelpText(it, if (it == "Key works" || it.startsWith("Key saved") || it == "Key removed.") Ink.Secondary else Ink.WarningOnRow) }
    fun test(k: String, then: (Boolean) -> Unit) {
        testing = true
        scope.launch {
            val err = app.lookup.testKey(k)
            message = err ?: "Key works"
            testing = false
            then(err == null)
        }
    }
    ButtonRow {
        GlassButton(if (show) "Hide" else "Show") { show = !show }
        GlassButton("Save key") {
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
        GlassButton(if (testing) "Testing…" else "Test key") {
            if (testing || key.isEmpty()) {
                if (key.isEmpty()) message = "Paste a key first."
                return@GlassButton
            }
            test(key) { ok -> if (ok && key == app.lookup.secrets.comicVineKey) settings.updateComicVineKeyOk(true) }
        }
    }
    HelpText("No key yet? Free account, then copy the key from that page.")
    GlassButton("Get a free key") { app.openWebPage(COMICVINE_KEY_URL) }
    HelpText(
        "Each person needs their own key: ComicVine limits how often one key may be used. " +
            "The key is stored encrypted on this device only.",
    )
    GlassButton("Look up all books again") { app.lookup.lookUpAllAgain() }
    HelpText(
        "When it's done, a window asks you to choose the right match for the books it wasn't sure about.",
    )
}

/** The Metron API token: paste, show / hide, save (encrypted), test. */
@Composable
private fun MetronTokenBlock(typed: MutableState<String>) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    var token by typed
    var show by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    Field("Metron token (for comic info)", token, { token = it.trim(); message = null }, hidden = !show, hint = "Paste your Metron API token", setting = true)
    message?.let { HelpText(it, if (it == "Token works" || it.startsWith("Token saved") || it == "Token removed.") Ink.Secondary else Ink.WarningOnRow) }
    ButtonRow {
        GlassButton(if (show) "Hide" else "Show") { show = !show }
        GlassButton("Save token") {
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
        GlassButton(if (testing) "Testing…" else "Test token") {
            if (testing) return@GlassButton
            if (token.isEmpty()) {
                message = "Paste a token first."
                return@GlassButton
            }
            testing = true
            scope.launch {
                message = app.lookup.testMetronToken(token) ?: "Token works"
                testing = false
            }
        }
    }
    HelpText("Free account on metron.cloud, then create an API token in your profile.")
    GlassButton("Get a free account") { app.openWebPage(METRON_URL) }
}

/** A section's title in Settings, away from what is over it; the [first] of a tab starts at the top. */
@Composable
internal fun SectionLabel(t: String, icon: ImageVector? = null, first: Boolean = false) =
    SectionTitle(t, Modifier.padding(top = if (first) 0.dp else 16.dp), icon)

/** One-time hint after importing comics without a ComicVine key, over the books. When it closes, the gamepad goes on in them. */
@Composable
fun ComicVineHint(wide: Boolean) {
    val app = ThorApp.instance
    val places = LocalLibraryFocus.current
    fun place(name: String) = Modifier.libraryPlace(LibraryFocus.BAR + "key-hint:" + name)
    fun close() {
        // (Not after a tap: nothing had the focus, and the books must not move.)
        val on = places?.current?.startsWith(LibraryFocus.BAR + "key-hint:") == true
        app.lookup.showKeyHint = false
        if (on) places?.want()
    }
    NoticeRow(ThorIcons.Info, "Comic info (writer, artist, genre) needs a free Metron token or ComicVine key.", wide) {
        GlassButton("Get a free key", place("get")) { app.openWebPage(COMICVINE_KEY_URL) }
        GlassButton("Settings", place("settings")) { app.settingsTab = SettingsTab.LIBRARY; app.settingsOpen = true; app.lookup.showKeyHint = false }
        RoundIconButton(ThorIcons.Close, "Close", place("close"), size = 44.dp) { close() }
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

    SectionLabel("Reading progress", first = true)
    HelpText(
        "Continue where you left off on another e-reader, and the other way round: CrossPoint (Xteink X4) and " +
            "KOReader (on Kobo, Kindle, PocketBook, Boox, Android) all use the same open sync. Use the same account " +
            "and the same book files on both. Kindle's own sync, Kobo's and Apple Books' are closed to other apps.",
    )
    val step = rememberStep(sync.signedIn)
    StepColumn(step) {
        if (sync.signedIn) {
            OnOffRow("Sync reading progress", sync.enabled) { sync.updateEnabled(it) }
            AskFirst(
                "Sign out?", "Reading progress stops syncing. Your books and your place in them stay; sign in again any time.", "Sign out",
                onYes = {
                    sync.logOut()
                    password = ""
                    message = null
                },
            ) { button, ask ->
                EntryRow("Signed in as ${sync.user}", sync.server.removePrefix("https://")) { GlassButton("Sign out", button, onClick = ask) }
            }
            // (The gamepad starts on the chosen segment: pressing it changes nothing.)
            ChoiceRow("Match books by", listOf(false, true), sync.byFileName, { if (it) "File name" else "File contents" }, start = step.start) { sync.updateByFileName(it) }
            OnOffRow("Send book title and author", sync.sendBookInfo) { sync.updateSendBookInfo(it) }
            sync.status?.let { HelpText(it) }
            message?.let { HelpText(it) }
        } else {
            // Which reader's server: one tap for the common ones, or type your own (self-hosted, Calibre-Web...).
            val servers = dev.thorreader.app.sync.ProgressSync.SERVERS
            val known = servers.firstOrNull { it.second == server.trimEnd('/') }
            ChoiceRow("Server", servers + null, known, { it?.first ?: "Your own" }, start = step.start) {
                if (it != null) server = it.second else if (known != null) server = "https://"
            }
            Field("Server address", server, { server = it }, hint = dev.thorreader.app.sync.ProgressSync.DEFAULT_SERVER, setting = true)
            Field("Username", name, { name = it }, setting = true)
            Field("Password", password, { password = it }, hidden = true, setting = true)
            message?.let { HelpText(it, Ink.WarningOnRow) }
            ButtonRow {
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
                PrimaryButton(if (busy) "Signing in…" else "Sign in") { go(false) }
                GlassButton("Create account") { go(true) }
            }
            HelpText("Pick the server your other reader uses (CrossPoint's is the X4's default). Only an encrypted (https) connection is used.")
        }
    }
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
    HelpText(
        "Folders you add are kept up to date: new books appear, deleted files leave the library and changed files " +
            "are read again (reading position kept); a renamed or moved file stays the same book, and a book you remove " +
            "stays removed. Checked when the app comes to the front, at most every ${dev.thorreader.app.Settings.WATCH_INTERVAL_MIN} minutes.",
    )
    OnOffRow("Refresh automatically", settings.autoRefreshFolders) { settings.updateAutoRefreshFolders(it) }
    val step = rememberStep(settings.watchedFolders.size)
    StepColumn(step) {
        settings.watchedFolders.sorted().forEach { f ->
            androidx.compose.runtime.key(f) {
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
                // Its books stay in the library; they just stop following the folder.
                EntryRow(name, folderLabel(f)) { GlassButton("Stop watching") { settings.removeWatchedFolder(f) } }
            }
        }
        ButtonRow {
            GlassButton("Add folder", step.start, ThorIcons.Add) { host?.pickFolder() }
            if (settings.watchedFolders.isNotEmpty()) GlassButton("Refresh now") { app.importer.refreshWatched("Refresh now", manual = true) }
        }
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
    HelpText(
        "For series you downloaded from a catalog (Suwayomi…), or linked to one in its Series info: when you close " +
            "a volume or chapter or reach its end, the next ones are downloaded from the catalog, and finished ones " +
            "can be removed. Other series are never touched, even with the same name.",
    )
    val step = rememberStep(asking)
    StepColumn(step) {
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
            start = if (asking == null) step.start else Modifier,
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
                HelpText(
                    "Finished volumes in your watched folders (Mihon's downloads…) are deleted from the folder too.",
                    Ink.WarningOnRow,
                )
            }
            if (app.online.folderDeleteRefused) {
                HelpText(
                    "A watched folder doesn't allow deleting yet: add it again with Add folder (same folder) and allow access.",
                    Ink.WarningOnRow,
                )
            }
        }
        asking?.let { (keep, folders) ->
            Question(
                if (folders && settings.removeFinished >= 0) "Remove finished ones from your folders too?" else "Remove finished volumes and chapters?",
                if (folders && settings.removeFinished >= 0) {
                    "Finished volumes and chapters in your watched folders (Mihon's downloads…) will be deleted from the " +
                        "folder for good, as soon as you move on from them. They can't be brought back."
                } else {
                    "Finished volumes and chapters will be deleted for good (the file too), as soon as you move on from " +
                        "them" + (if (folders) ", in your watched folders too" else "") + ". They can't be brought back."
                },
                "Turn on", step.start, onCancel = { asking = null },
            ) {
                settings.updateRemoveFinished(keep)
                settings.updateRemoveFromFolders(folders)
                asking = null
            }
        }
    }
    GlassButton("Open the Downloads screen") {
        app.settingsOpen = false
        app.downloads.screenOpen = true
    }
    HelpText(
        when (settings.removeFinished) {
            -1 -> "Finished volumes stay in the library."
            0 -> "A finished volume or chapter is removed (file too) once you close it."
            1 -> "The last finished one stays; older finished ones are removed (file too)."
            else -> "The last two finished stay; older finished ones are removed (file too)."
        },
    )
}

/**
 * OPDS catalogs: Calibre (content server or Calibre-Web), Kavita, Komga, or free ones. Open one
 * to browse and download books straight into the library.
 */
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

    val setup = app.backupModel.setup
    androidx.compose.runtime.LaunchedEffect(setup) {
        if (setup != null) {
            adding = true
            name = setup.name
            url = setup.url
            message = "Backups leave out the end of the address and the sign-in. Complete them, then Add."
        }
    }

    SectionLabel("Catalogs (OPDS)", first = true)
    HelpText(
        "Browse a book catalog and download books straight into your library (they are saved in Download/Thor Reader): " +
            "Calibre's content server or Calibre-Web, Kavita, Komga, Suwayomi, or free catalogs.",
    )
    // Its size: the rows under one that is removed move up, and must not take the second press of a double one.
    val step = rememberStep(catalogs.list.size to adding)
    StepColumn(step) {
        catalogs.list.forEach { c -> androidx.compose.runtime.key(c.id) { CatalogRow(c) } }
        // Free catalogs not added yet: one tap.
        val free = dev.thorreader.app.opds.Catalogs.FREE.filter { (_, u) -> catalogs.list.none { it.url == u } }
        if (free.isNotEmpty()) {
            HelpText("Free:")
            ButtonRow {
                free.forEach { (label, u) ->
                    GlassButton(label, icon = ThorIcons.Add) {
                        if (busy) return@GlassButton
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
        val said = @Composable { message?.let { HelpText(it, if (it == "Catalog added.") Ink.Secondary else Ink.WarningOnRow) } }
        if (!adding) {
            GlassButton("Add a catalog", step.start, ThorIcons.Add) { adding = true }
            said()
        } else {
            BackLevel { adding = false; message = null; app.backupModel.setup = null }
            Field("Name (optional)", name, { name = it }, hint = "e.g. My Calibre", modifier = step.start, setting = true)
            Field("Catalog address", url, { url = it }, hint = "https://your-server/opds", setting = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { Field("Username (if needed)", user, { user = it }, setting = true) }
                Box(Modifier.weight(1f)) { Field("Password (if needed)", password, { password = it }, hidden = true, setting = true) }
            }
            said()
            ButtonRow {
                GlassButton("Cancel") { adding = false; message = null; app.backupModel.setup = null }
                PrimaryButton(if (busy) "Checking…" else "Add") {
                    if (busy) return@PrimaryButton
                    busy = true
                    message = null
                    scope.launch {
                        // A restored catalog keeps its id, and with it its series links.
                        val restored = app.backupModel.setup?.id
                        val err = catalogs.add(name, url, user, password, restored)
                        busy = false
                        if (err == null) {
                            adding = false
                            name = ""; url = "https://"; user = ""; password = ""
                            message = "Catalog added."
                            restored?.let(app.backupModel::catalogDone)
                        } else {
                            message = err
                        }
                    }
                }
            }
            HelpText(
                "Calibre: Preferences → Sharing over the net, then its address on your network, e.g. http://192.168.1.20:8080 " +
                    "(/opds is added for you). Calibre-Web: https://<address>/opds. " +
                    "Kavita: the OPDS link in your user settings. Komga: https://<address>/opds/v1.2/catalog. " +
                    "Suwayomi: its address on your network, e.g. 192.168.1.20:4567 (the OPDS path is added for you). " +
                    "Plain http works only for servers on your own network; anything else needs https.",
            )
        }
    }
}

/** A saved catalog. "Remove" asks first, in its place. */
@Composable
private fun CatalogRow(c: dev.thorreader.app.opds.Catalog) {
    val app = ThorApp.instance
    AskFirst(
        "Remove \"${c.name}\"?", "Its address and sign-in are forgotten. The books you downloaded stay in the library.", "Remove",
        onYes = { app.catalogs.remove(c) },
    ) { button, ask ->
        EntryRow(c.name, c.host + if (c.user != null) " · signed in as ${c.user}" else "") {
            GlassButton("Open") {
                app.settingsOpen = false
                app.browsing = c
            }
            GlassButton("Remove", button, onClick = ask)
        }
    }
}

// ---- Choose the right match ----------------------------------------------------------------------

/**
 * The matches found for the book on screen. An answer that comes after another search was started (Skip,
 * "Search again") is dropped, and each list says whose it is: a match is never offered, nor saved, for another
 * book. Unit-tested.
 */
internal class MatchSearch<T> {
    class Found<T>(val book: Long, val list: List<T>, val error: String?)

    private var turn = 0
    private var found by mutableStateOf<Found<T>?>(null)

    /** A search starts: what was found before goes away. The number is for [done]. */
    fun start(): Int {
        found = null
        return ++turn
    }

    /** The answer of the search [number], unless a later one was started. */
    fun done(number: Int, answer: Found<T>) {
        if (number == turn) found = answer
    }

    /** What was found for [book], or null: still searching. */
    fun of(book: Long): Found<T>? = found?.takeIf { it.book == book }
}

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
    val matches = remember { MatchSearch<Candidate>() }
    var searching by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf(0) }

    fun close() { app.lookup.reviewing = null }
    fun next() { index++ }
    fun search(b: Book, typed: String?) {
        searching?.cancel()
        error = null
        val number = matches.start()
        searching = scope.launch {
            val answer = withContext(Dispatchers.IO) {
                runCatching { app.lookup.candidatesFor(b, typed) }.fold(
                    { MatchSearch.Found(b.id, it, null) },
                    { MatchSearch.Found(b.id, emptyList(), "Search failed: ${it.message ?: "no connection?"}") },
                )
            }
            matches.done(number, answer)
        }
    }

    // B closes this window, whatever is open under it.
    androidx.compose.runtime.DisposableEffect(Unit) {
        val prev = app.libraryBack
        app.libraryBack = { if (app.typing == null) close(); true }
        onDispose { app.libraryBack = prev }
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

    val current = book
    // A second press meant for the book before does nothing to this one.
    val tooSoon = rememberTooSoon(current?.id)
    fun ready(b: Book) = !busy && b.id == id && !tooSoon() // (another id: the next one is loading)
    OverlayPanel(
        "Choose the right match", onClose = ::close, scrollKey = current?.id,
        header = {
            Text(
                "Book ${(index + 1).coerceAtMost(ids.size)} of ${ids.size}" + (if (chosen > 0) " · $chosen chosen" else ""),
                color = Ink.Secondary, style = TypeScale.Caption,
            )
        },
        footer = if (current == null) null else ({
            GlassButton("None of these") {
                if (!ready(current)) return@GlassButton
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { app.lookup.dismissMatch(current) } }
                    busy = false
                    next()
                }
            }
            Spacer(Modifier.weight(1f))
            PrimaryButton("Skip") { if (ready(current)) next() }
        }),
    ) {
        val b = current
        if (b == null || id == null) {
            Text("Loading…", color = Ink.Secondary, style = TypeScale.Body)
            return@OverlayPanel
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BookCover(b, Modifier.size(72.dp, 104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.title, color = Ink.Primary, style = TypeScale.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(b.fileName, color = HouseStyle.Subtle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Not sure which one this is: pick it below.", color = Ink.WarningOnRow, fontSize = 13.sp)
            }
        }
        // The gamepad starts here for each book, never on a match: A would take it. (Nor does it stay on
        // "None of these" or "Skip" from the book before.)
        var onField by remember { mutableStateOf(false) }
        val panel = LocalPanelFocus.current
        val inputModes = androidx.compose.ui.platform.LocalInputModeManager.current
        androidx.compose.runtime.LaunchedEffect(b.id) {
            if (panel != null && inputModes.inputMode == androidx.compose.ui.input.InputMode.Keyboard) grabFocus(panel.first, null) { onField }
        }
        Field(
            "Search for", name, { name = it }, hint = "Series or title",
            modifier = Modifier.onFocusChanged { onField = it.hasFocus }.panelStart(),
        )
        Chip("Search again") { if (!busy) search(b, name) }
        val found = matches.of(b.id)
        val justFound = rememberTooSoon(found)
        when {
            found == null -> Text("Searching…", color = HouseStyle.Subtle, fontSize = 13.sp)
            found.list.isEmpty() ->
                Text(found.error ?: "Nothing found. Try another name above.", color = if (found.error != null) Ink.WarningOnRow else HouseStyle.Subtle, fontSize = 13.sp)
            else -> {
                found.list.forEach { c ->
                    CandidateRow(c, selected = false) {
                        // (Asked again here: the matches on screen are this book's.)
                        if (!ready(b) || justFound() || matches.of(b.id) !== found) return@CandidateRow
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
        error?.let { Text(it, color = Ink.WarningOnRow, fontSize = 13.sp) }
        if (busy) Text("Saving…", color = HouseStyle.Subtle, fontSize = 13.sp)
        Text(
            "Skip keeps it in \"Needs review\" for later. None of these keeps the book's own info and stops asking.",
            color = HouseStyle.Subtle, fontSize = 12.sp,
        )
    }
}

// ---- Edit info ---------------------------------------------------------------------------------

/** Edit a book's info by hand; edited fields are never changed by the online lookup. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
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

    fun save() {
        val newGenres = Genres.join(genres.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && Genres.isTag(it) })
        val updated = book.copy(
            title = title.trim().ifEmpty { book.title },
            author = authors.trim().ifEmpty { null },
            series = series.trim().ifEmpty { null },
            // (Not a number, like "1.2.3", or not a year: what was there stays.)
            seriesNumber = if (number.isBlank()) null else number.toFloatOrNull() ?: book.seriesNumber,
            year = if (published.isBlank()) null else published.toIntOrNull()?.takeIf { it in 1000..2999 } ?: book.year,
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
        // (The app's scope: closing this window must not stop the save.)
        app.scope.launch(Dispatchers.IO) {
            app.shelves.followingSeries { app.db.books().saveMeta(final) }
            android.util.Log.i(dev.thorreader.app.TAG, "Edit info saved for '${final.title}': edited ${changed.ifEmpty { listOf("nothing") }}")
        }
        close()
    }

    OverlayPanel(
        "Edit info", onClose = ::close,
        footer = {
            GlassButton("Cancel") { close() }
            Spacer(Modifier.weight(1f))
            PrimaryButton("Save") { save() }
        },
    ) {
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
                Text(source, color = if (book.needsReview) Ink.WarningOnRow else HouseStyle.Subtle, fontSize = 13.sp)
                listOfNotNull(book.publisher, book.year?.toString(), book.storyArc?.let { "Arc: $it" }).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                    Text(it, color = HouseStyle.Subtle, fontSize = 13.sp)
                }
                CustomCoverChoices(book)
            }
        }
        // The gamepad starts here, not on the pictures above: those change at once.
        Field("Title", title, { title = it }, modifier = Modifier.panelStart())
        Field("Authors (comma between names)", authors, { authors = it })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(3f)) { Field("Series", series, { series = it }) }
            Box(Modifier.weight(1f)) { Field("Number", number, { number = it.filter { c -> c.isDigit() || c == '.' } }, number = true) }
            Box(Modifier.weight(1f)) { Field("Published", published, { published = it.filter { c -> c.isDigit() }.take(4) }, hint = "Year", number = true) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Type", color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
    FlowRow(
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
    if (failed) Text("That file couldn't be opened as a picture.", color = Ink.WarningOnRow, fontSize = 13.sp)
}

@Composable
private fun CandidateRow(c: Candidate, selected: Boolean, onPick: () -> Unit) {
    val app = ThorApp.instance
    val image by produceState<ImageBitmap?>(null, c.coverUrl) {
        value = c.coverUrl?.let { app.lookup.thumbnail(it)?.asImageBitmap() }
    }
    var focused by remember { mutableStateOf(false) }
    val quiet = if (selected || focusShown(focused)) Ink.OnFocus else Ink.Secondary
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Surface.Selected else Surface.Row)
            .onFocusChanged { focused = it.isFocused }
            // Chosen: only the ring. With the focused fill too, white text would be under 4.5:1.
            .focusClick(RoundedCornerShape(10.dp), FocusRing.Inside, fill = !selected, onClick = onPick)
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
                color = quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) ThorIcon(ThorIcons.Check, "Chosen", 18.dp)
        Column(horizontalAlignment = Alignment.End) {
            HouseBadge(c.source)
            Spacer(Modifier.width(1.dp))
            Text("match ${(c.score * 100).toInt()}%", color = quiet, fontSize = 11.sp)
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
    ChoiceRow("Cache limit", dev.thorreader.app.io.CacheBudget.CHOICES_MB, settings.cacheLimitMb, { if (it >= 1000) "${it / 1000} GB" else "$it MB" }) {
        settings.updateCacheLimit(it)
        app.trimCaches()
    }
    EntryRow("In use: " + (bytes?.let { "%.0f MB".format(it / 1048576.0) } ?: "…"), cleared) {
        GlassButton("Clear cache") {
            scope.launch {
                val freed = withContext(dev.thorreader.app.Background.dispatcher) { dev.thorreader.app.io.CacheBudget.clear(app) }
                cleared = "Freed %.0f MB".format(freed / 1048576.0)
            }
        }
    }
    HelpText(
        "Unpacked comics, page layouts, converted books and saved online answers. They are made again " +
            "when needed (the first page of a book may take a little longer once). Covers and your library stay.",
    )
}
