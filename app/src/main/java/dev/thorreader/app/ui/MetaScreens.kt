package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.thorreader.app.AppLanguage
import dev.thorreader.app.R
import dev.thorreader.app.ThorApp
import dev.thorreader.app.UiText
import dev.thorreader.app.appLocale
import dev.thorreader.app.data.Book
import dev.thorreader.app.data.saveMeta
import dev.thorreader.app.facts
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.importer.formatNumber
import dev.thorreader.app.megabytes
import dev.thorreader.app.metadata.Candidate
import dev.thorreader.app.metadata.Genres
import dev.thorreader.app.percent
import dev.thorreader.app.plain
import dev.thorreader.app.read
import dev.thorreader.app.said
import dev.thorreader.app.ui
import dev.thorreader.app.uiCount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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
    /** Not words: the keyboard starts in Latin letters, also in Japanese. */
    latin: Boolean = false,
) {
    val shape = RoundedCornerShape(if (setting) Radius.Field else 10.dp)
    val view = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    // The keyboard on the same screen (Bottom screen mode) leaves the sheet little of its height.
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
            latin = latin,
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
/** The language of the app ([AppLanguage]): Android keeps it, and its own settings of the app show the same. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LanguageSection() {
    val app = ThorApp.instance
    val guard = LocalSettleGuard.current
    val view = remember { BringIntoViewRequester() }
    val shown = appLocale()
    SectionLabel(stringResource(R.string.language), ThorIcons.Globe, first = true)
    Column(Modifier.bringIntoViewRequester(view)) {
        ChoiceRow(
            stringResource(R.string.language_app), AppLanguage.Choice.entries, app.language, { stringResource(it.label) },
            note = if (app.language != AppLanguage.Choice.SYSTEM) null
            else stringResource(R.string.language_same, stringResource(AppLanguage.of(listOf(shown.toLanguageTag())).label)),
        ) {
            if (it != app.language) {
                app.chooseLanguage(it)
                // Everything around may move: a double tap must not press what comes under the finger.
                guard?.moved()
            }
        }
    }
    HelpText(stringResource(R.string.language_help))
    ChoiceRow(
        stringResource(R.string.setting_keyboard), listOf<KeyboardLayout?>(null) + KeyboardLayout.entries, app.settings.keyboardLayout,
        { it?.label ?: stringResource(R.string.keyboard_auto) },
        note = if (app.settings.keyboardLayout == null) KeyboardLayout.of(shown.language).label else null,
    ) { app.settings.updateKeyboardLayout(it) }
    // All texts have another length now: the row stays in view, with the gamepad on it.
    val last = remember { arrayOf(shown) }
    LaunchedEffect(shown) {
        if (last[0] != shown) {
            last[0] = shown
            withFrameNanos { }
            view.bringIntoView()
        }
    }
}

@Composable
private fun GeneralTab() {
    val app = ThorApp.instance
    LanguageSection()
    SectionLabel(stringResource(R.string.settings_theme_colour))
    ThemeColorPicker()

    SectionLabel(stringResource(R.string.settings_new_book_mode))
    HelpText(
        stringResource(R.string.settings_new_book_mode_help),
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(
            stringResource(LibraryLogic.typeLabel(t)), listOf<dev.thorreader.app.ReadingMode?>(null) + dev.thorreader.app.ReadingMode.entries, app.settings.typeModes[t],
            { stringResource(it?.title ?: R.string.mode_last_used) },
        ) { app.settings.updateTypeMode(t, it) }
    }

    SectionLabel(stringResource(R.string.settings_scroll))
    HelpText(
        stringResource(R.string.settings_scroll_help),
    )
    dev.thorreader.app.ui.LibraryLogic.TYPES.forEach { t ->
        ChoiceRow(stringResource(LibraryLogic.typeLabel(t)), listOf(false, true), app.settings.typeScroll[t] == true, { stringResource(if (it) R.string.read_scroll else R.string.read_pages) }) { app.settings.updateTypeScroll(t, it) }
    }

    SectionLabel(stringResource(R.string.settings_controls))
    HoldToMenuRow()
    SelectButtonRow()
    SwipeSwapRow()

    SectionLabel(stringResource(R.string.settings_screen), icon = ThorIcons.Brightness)
    ScreenSaverRow()
    HelpText(
        stringResource(R.string.setting_screen_saver_help),
    )
    ModeBadgeRow()
    ReadingPanelRow()
    HelpText(stringResource(R.string.setting_panel_help))
    TopReadingPanelRow()
    HelpText(stringResource(R.string.setting_top_panel_help))
    RecapRow()
    HelpText(stringResource(R.string.setting_recap_help))

    SectionLabel(stringResource(R.string.settings_mark_colour), icon = ThorIcons.Bookmark)
    BookmarkColorPicker()
}

@Composable
private fun AnimationsTab() {
    SectionLabel(stringResource(R.string.setting_background), first = true)
    BackgroundRow()
    HelpText(
        stringResource(R.string.setting_background_help),
    )
    SectionLabel(stringResource(R.string.settings_page_turns))
    PageTurnStyleRow()
    PageTurnSpeedRow()
    ButtonTurnCornerRow()
    dev.thorreader.app.engine.TurnSupport.curlDisabledReason?.let {
        HelpText(stringResource(R.string.turn_no_curl))
    }
    SectionLabel(stringResource(R.string.settings_books_and_screens))
    BookAnimRows()
    SwapAnimRows()
    EdgeShadowRow()
    SectionLabel(stringResource(R.string.settings_battery), icon = ThorIcons.Battery)
    LowBatteryRow()
    HelpText(
        stringResource(R.string.setting_low_battery_help),
    )
}

@Composable
private fun LibraryTab() {
    SectionLabel(stringResource(R.string.settings_folders), first = true)
    WatchedFoldersSection()

    SectionLabel(stringResource(R.string.view_grid))
    GridModeIconsRow()

    SectionLabel(stringResource(R.string.mode_bottom))
    BookCardRow()
    HelpText(
        stringResource(R.string.setting_book_card_help),
    )

    HiddenItemsSection()

    BookInfoSection()

    SectionLabel(stringResource(R.string.settings_storage))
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
            FoldHeader(stringResource(if (folded) R.string.settings_book_info_saved else R.string.settings_book_info), open, step.start, if (folded) ThorIcons.Check else null) { open = !open }
        } else SectionLabel(stringResource(R.string.settings_book_info))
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
    var message by remember { mutableStateOf<Said?>(null) }
    var testing by remember { mutableStateOf(false) }
    OnOffRow(stringResource(R.string.setting_lookup), settings.lookupOnline) { on ->
        settings.updateLookupOnline(on)
        if (on) scope.launch(Dispatchers.IO) { app.lookup.enqueue(app.db.books().all().filter { it.lookupState == "off" }.map { it.id }, "turned on") }
    }
    HelpText(
        stringResource(R.string.setting_lookup_help),
    )
    ChoiceRow(stringResource(R.string.setting_manga_source), dev.thorreader.app.MangaSource.entries, settings.mangaSource, { it.label.read() }) { settings.updateMangaSource(it) }
    ChoiceRow(stringResource(R.string.setting_comic_source), dev.thorreader.app.ComicSource.entries, settings.comicSource, { it.label.read() }) { settings.updateComicSource(it) }
    HelpText(
        stringResource(R.string.setting_sources_help),
    )
    MetronTokenBlock(typedToken)
    Field(stringResource(R.string.key_label), key, { key = it.trim(); message = null }, hidden = !show, hint = stringResource(R.string.key_hint), setting = true, latin = true)
    message?.Show()
    fun test(k: String, then: (Boolean) -> Unit) {
        testing = true
        scope.launch {
            val err = app.lookup.testKey(k)
            message = err?.let(::Said) ?: Said(ui(R.string.key_works), good = true)
            testing = false
            then(err == null)
        }
    }
    ButtonRow {
        GlassButton(stringResource(if (show) R.string.hide else R.string.show)) { show = !show }
        GlassButton(stringResource(R.string.key_save)) {
            app.lookup.secrets.comicVineKey = key
            settings.updateComicVineKeyOk(false)
            message = Said(ui(if (key.isEmpty()) R.string.key_removed else R.string.key_saved), good = true)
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
        GlassButton(stringResource(if (testing) R.string.testing else R.string.key_test)) {
            if (testing || key.isEmpty()) {
                if (key.isEmpty()) message = Said(ui(R.string.key_paste_first))
                return@GlassButton
            }
            test(key) { ok -> if (ok && key == app.lookup.secrets.comicVineKey) settings.updateComicVineKeyOk(true) }
        }
    }
    HelpText(stringResource(R.string.key_none_help))
    GlassButton(stringResource(R.string.key_get)) { app.openWebPage(COMICVINE_KEY_URL) }
    HelpText(
        stringResource(R.string.key_help),
    )
    GlassButton(stringResource(R.string.lookup_again)) { app.lookup.lookUpAllAgain() }
    HelpText(
        stringResource(R.string.lookup_again_help),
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
    var message by remember { mutableStateOf<Said?>(null) }
    Field(stringResource(R.string.token_label), token, { token = it.trim(); message = null }, hidden = !show, hint = stringResource(R.string.token_hint), setting = true, latin = true)
    message?.Show()
    ButtonRow {
        GlassButton(stringResource(if (show) R.string.hide else R.string.show)) { show = !show }
        GlassButton(stringResource(R.string.token_save)) {
            app.lookup.secrets.metronToken = token
            message = Said(ui(if (token.isEmpty()) R.string.token_removed else R.string.token_saved), good = true)
            if (token.isNotEmpty()) scope.launch(Dispatchers.IO) {
                val ids = app.db.books().all().filter {
                    it.lookupState in setOf("nokey", "badkey", "review", "nomatch", "done (ComicInfo / file name)") &&
                        runCatching { BookFormat.valueOf(it.format).comic }.getOrDefault(false)
                }.map { it.id }
                app.lookup.enqueue(ids, "Metron token saved")
            }
        }
        GlassButton(stringResource(if (testing) R.string.testing else R.string.token_test)) {
            if (testing) return@GlassButton
            if (token.isEmpty()) {
                message = Said(ui(R.string.token_paste_first))
                return@GlassButton
            }
            testing = true
            scope.launch {
                message = app.lookup.testMetronToken(token)?.let(::Said) ?: Said(ui(R.string.token_works), good = true)
                testing = false
            }
        }
    }
    HelpText(stringResource(R.string.token_help))
    GlassButton(stringResource(R.string.token_get)) { app.openWebPage(METRON_URL) }
}

/** What a button of Settings answered; anything not [good] is a warning. */
internal data class Said(val text: UiText, val good: Boolean = false) {
    @Composable
    fun Show() = HelpText(text.read(), if (good) Ink.Secondary else Ink.WarningOnRow)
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
    NoticeRow(ThorIcons.Info, stringResource(R.string.key_hint_notice), wide) {
        GlassButton(stringResource(R.string.key_get), place("get")) { app.openWebPage(COMICVINE_KEY_URL) }
        GlassButton(stringResource(R.string.settings), place("settings")) { app.settingsTab = SettingsTab.LIBRARY; app.settingsOpen = true; app.lookup.showKeyHint = false }
        RoundIconButton(ThorIcons.Close, stringResource(R.string.close), place("close"), size = 44.dp) { close() }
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
    var message by remember { mutableStateOf<Said?>(null) }

    SectionLabel(stringResource(R.string.sync_title), first = true)
    HelpText(
        stringResource(R.string.sync_help),
    )
    val step = rememberStep(sync.signedIn)
    StepColumn(step) {
        if (sync.signedIn) {
            OnOffRow(stringResource(R.string.sync_on), sync.enabled) { sync.updateEnabled(it) }
            AskFirst(
                stringResource(R.string.sync_sign_out_ask), stringResource(R.string.sync_sign_out_detail), stringResource(R.string.sync_sign_out),
                onYes = {
                    sync.logOut()
                    password = ""
                    message = null
                },
            ) { button, ask ->
                EntryRow(stringResource(R.string.sync_signed_in_as, sync.user), sync.server.removePrefix("https://")) { GlassButton(stringResource(R.string.sync_sign_out), button, onClick = ask) }
            }
            // (The gamepad starts on the chosen segment: pressing it changes nothing.)
            ChoiceRow(stringResource(R.string.sync_match), listOf(false, true), sync.byFileName, { stringResource(if (it) R.string.sync_match_name else R.string.sync_match_contents) }, start = step.start) { sync.updateByFileName(it) }
            OnOffRow(stringResource(R.string.sync_send_info), sync.sendBookInfo) { sync.updateSendBookInfo(it) }
            sync.status?.let { HelpText(it.read()) }
            message?.let { HelpText(it.text.read()) }
        } else {
            // Which reader's server: one tap for the common ones, or type your own (self-hosted, Calibre-Web...).
            val servers = dev.thorreader.app.sync.ProgressSync.SERVERS
            val known = servers.firstOrNull { it.second == server.trimEnd('/') }
            ChoiceRow(stringResource(R.string.sync_server), servers + null, known, { it?.first ?: stringResource(R.string.sync_server_own) }, start = step.start) {
                if (it != null) server = it.second else if (known != null) server = "https://"
            }
            Field(stringResource(R.string.sync_address), server, { server = it }, hint = dev.thorreader.app.sync.ProgressSync.DEFAULT_SERVER, setting = true, latin = true)
            Field(stringResource(R.string.username), name, { name = it }, setting = true, latin = true)
            Field(stringResource(R.string.password), password, { password = it }, hidden = true, setting = true)
            message?.let { HelpText(it.text.read(), Ink.WarningOnRow) }
            ButtonRow {
                fun go(create: Boolean) {
                    if (busy) return
                    busy = true
                    message = null
                    sync.updateServer(server)
                    scope.launch {
                        message = Said(sync.logIn(name, password, create))
                        if (sync.signedIn) password = ""
                        busy = false
                    }
                }
                PrimaryButton(stringResource(if (busy) R.string.signing_in else R.string.sign_in)) { go(false) }
                GlassButton(stringResource(R.string.sync_create)) { go(true) }
            }
            HelpText(stringResource(R.string.sync_server_help))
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
        stringResource(
            R.string.folders_help,
            dev.thorreader.app.Settings.WATCH_INTERVAL_MIN,
        ),
    )
    OnOffRow(stringResource(R.string.folders_auto), settings.autoRefreshFolders) { settings.updateAutoRefreshFolders(it) }
    val step = rememberStep(settings.watchedFolders.size)
    StepColumn(step) {
        settings.watchedFolders.sorted().forEach { f ->
            androidx.compose.runtime.key(f) {
                val internal = stringResource(R.string.folders_internal)
                val label = folderLabel(f, internal)
                val name by produceState(initialValue = label, f, label) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val tree = android.net.Uri.parse(f)
                            val doc = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                                tree, android.provider.DocumentsContract.getTreeDocumentId(tree),
                            )
                            dev.thorreader.app.io.queryFileInfo(app, doc)?.name
                        }.getOrNull() ?: label
                    }
                }
                // Its books stay in the library; they just stop following the folder.
                EntryRow(name, label) { GlassButton(stringResource(R.string.folders_stop)) { settings.removeWatchedFolder(f) } }
            }
        }
        ButtonRow {
            GlassButton(stringResource(R.string.add_folder), step.start, ThorIcons.Add) { host?.pickFolder() }
            if (settings.watchedFolders.isNotEmpty()) GlassButton(stringResource(R.string.folders_refresh)) { app.importer.refreshWatched("Refresh now", manual = true) }
        }
    }
    app.importer.status?.let { HouseBadge(it.read(), maxLines = 4) }
}

/** "primary:Books/Manga" -> "Books/Manga" (internal storage), else the raw document path. */
private fun folderLabel(treeUri: String, internal: String): String {
    val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(android.net.Uri.parse(treeUri)) }.getOrNull()
        ?: return treeUri
    val (volume, path) = id.substringBefore(':') to id.substringAfter(':', "")
    val where = if (volume == "primary") internal else volume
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
    SectionLabel(stringResource(R.string.auto_title))
    HelpText(
        stringResource(R.string.auto_help),
    )
    val step = rememberStep(asking)
    StepColumn(step) {
        ChoiceRow(stringResource(R.string.auto_ahead), listOf(0, 1, 2, 3, 4, 5), settings.downloadAhead, { if (it == 0) stringResource(R.string.off) else it.toString() }) {
            settings.updateDownloadAhead(it)
        }
        ChoiceRow(
            stringResource(R.string.auto_remove), listOf(-1, 0, 1, 2), settings.removeFinished,
            {
                stringResource(
                    when (it) {
                        -1 -> R.string.auto_remove_never
                        0 -> R.string.auto_remove_all
                        1 -> R.string.auto_remove_but_1
                        else -> R.string.auto_remove_but_2
                    },
                )
            },
            start = if (asking == null) step.start else Modifier,
        ) {
            // Turning it on (from Never) asks first; changing how many are kept doesn't.
            if (it >= 0 && settings.removeFinished < 0) asking = it to settings.removeFromFolders
            else { settings.updateRemoveFinished(it); asking = null }
        }
        if (settings.removeFinished >= 0) {
            ChoiceRow(
                stringResource(R.string.auto_from), listOf(false, true), settings.removeFromFolders,
                { stringResource(if (it) R.string.auto_from_folders else R.string.auto_from_catalogs) },
            ) {
                if (it && !settings.removeFromFolders) asking = settings.removeFinished to true
                else { settings.updateRemoveFromFolders(it); asking = null }
            }
            if (settings.removeFromFolders) {
                HelpText(
                    stringResource(R.string.auto_from_folders_help),
                    Ink.WarningOnRow,
                )
            }
            if (app.online.folderDeleteRefused) {
                HelpText(
                    stringResource(R.string.auto_refused),
                    Ink.WarningOnRow,
                )
            }
        }
        asking?.let { (keep, folders) ->
            Question(
                stringResource(if (folders && settings.removeFinished >= 0) R.string.auto_ask_folders else R.string.auto_ask),
                stringResource(
                    when {
                        folders && settings.removeFinished >= 0 -> R.string.auto_ask_folders_detail
                        folders -> R.string.auto_ask_both_detail
                        else -> R.string.auto_ask_detail
                    },
                ),
                stringResource(R.string.turn_on), step.start, onCancel = { asking = null },
            ) {
                settings.updateRemoveFinished(keep)
                settings.updateRemoveFromFolders(folders)
                asking = null
            }
        }
    }
    GlassButton(stringResource(R.string.auto_open_downloads)) {
        app.settingsOpen = false
        app.downloads.screenOpen = true
    }
    HelpText(
        stringResource(
            when (settings.removeFinished) {
                -1 -> R.string.auto_help_never
                0 -> R.string.auto_help_all
                1 -> R.string.auto_help_but_1
                else -> R.string.auto_help_but_2
            },
        ),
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
    var draft by remember { mutableStateOf(CatalogDraft()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Said?>(null) }

    val setup = app.backupModel.setup
    androidx.compose.runtime.LaunchedEffect(setup) {
        if (setup != null) {
            adding = true
            draft.name = setup.name
            draft.url = setup.url
            message = Said(ui(R.string.catalogs_complete))
        }
    }

    SectionLabel(stringResource(R.string.catalogs_title), first = true)
    HelpText(
        stringResource(R.string.catalogs_help),
    )
    // Its size: the rows under one that is removed move up, and must not take the second press of a double one.
    val step = rememberStep(catalogs.list.size to adding)
    val withBooks = rememberCatalogsWithBooks()
    val busyId = rememberBusyCatalog()
    StepColumn(step) {
        catalogs.list.forEach { c -> androidx.compose.runtime.key(c.id) { CatalogRow(c, updates = c.id in withBooks, busy = c.id == busyId) } }
        // Free catalogs not added yet: one tap.
        val free = dev.thorreader.app.opds.Catalogs.FREE.filter { (_, u) -> catalogs.list.none { it.url == u } }
        if (free.isNotEmpty()) {
            HelpText(stringResource(R.string.catalogs_free))
            ButtonRow {
                free.forEach { (label, u) ->
                    GlassButton(label, icon = ThorIcons.Add) {
                        if (busy) return@GlassButton
                        busy = true
                        message = null
                        scope.launch {
                            message = catalogs.add(label, u, null, null)?.let { Said(ui(R.string.named_fact, label, it)) }
                            busy = false
                        }
                    }
                }
            }
        }
        val answer: @Composable () -> Unit = { message?.Show() }
        if (!adding) {
            GlassButton(stringResource(R.string.catalogs_add), step.start, ThorIcons.Add) { adding = true }
            answer()
        } else {
            CatalogForm(draft, step.start, R.string.add, busy, answer, onCancel = { adding = false; message = null; app.backupModel.setup = null }) {
                busy = true
                message = null
                scope.launch {
                    // A restored catalog keeps its id, and with it its series links.
                    val restored = app.backupModel.setup?.id
                    val err = catalogs.add(draft.name, draft.url, draft.user, draft.password, restored)
                    busy = false
                    if (err == null) {
                        adding = false
                        draft = CatalogDraft()
                        message = Said(ui(R.string.catalogs_added), good = true)
                        restored?.let(app.backupModel::catalogDone)
                    } else {
                        message = Said(err)
                    }
                }
            }
        }
    }
}

/** What is typed in a [CatalogForm]. */
private class CatalogDraft(name: String = "", url: String = "https://", user: String = "") {
    var name by mutableStateOf(name)
    var url by mutableStateOf(url)
    var user by mutableStateOf(user)
    var password by mutableStateOf("")
}

/** A catalog's name, address and sign-in, to add it or to change it. B does [onCancel]. [keeps]: it has a saved password, that stays when none is typed. */
@Composable
private fun CatalogForm(
    draft: CatalogDraft, start: Modifier, ok: Int, busy: Boolean, answer: @Composable () -> Unit, keeps: Boolean = false, onCancel: () -> Unit, onOk: () -> Unit,
) {
    BackLevel(onCancel)
    Field(stringResource(R.string.catalogs_name), draft.name, { draft.name = it }, hint = stringResource(R.string.catalogs_name_hint), modifier = start, setting = true)
    Field(stringResource(R.string.catalogs_address), draft.url, { draft.url = it }, hint = "https://your-server/opds", setting = true, latin = true)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.weight(1f)) { Field(stringResource(R.string.catalogs_user), draft.user, { draft.user = it }, setting = true, latin = true) }
        Box(Modifier.weight(1f)) { Field(stringResource(R.string.catalogs_password), draft.password, { draft.password = it }, hidden = true, setting = true) }
    }
    if (keeps) HelpText(stringResource(R.string.catalogs_password_keep))
    answer()
    ButtonRow {
        GlassButton(stringResource(R.string.cancel), onClick = onCancel)
        PrimaryButton(stringResource(if (busy) R.string.checking else ok)) { if (!busy) onOk() }
    }
    HelpText(stringResource(R.string.catalogs_address_help))
}

/** The form of a saved catalog, in the place of its row. [done]: saved, or left as it was; a check under way is then given up. */
@Composable
private fun CatalogEditForm(c: dev.thorreader.app.opds.Catalog, start: Modifier, done: () -> Unit) {
    val app = ThorApp.instance
    val scope = rememberCoroutineScope()
    val draft = remember { CatalogDraft(c.name, c.url, c.user.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Said?>(null) }
    // (An error is about what was typed then.)
    LaunchedEffect(draft.name, draft.url, draft.user, draft.password) { message = null }
    CatalogForm(draft, start, R.string.save, busy, { message?.Show() }, keeps = c.password != null, onCancel = done) {
        busy = true
        message = null
        scope.launch {
            val err = app.catalogs.update(c, draft.name, draft.url, draft.user, draft.password)
            busy = false
            if (err == null) done() else message = Said(err)
        }
    }
}

/** A saved catalog. "Remove" asks first, in its place; "Edit" opens its form there. [updates]: it has books here. [busy]: "Cancel" is here, for the update under way. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CatalogRow(c: dev.thorreader.app.opds.Catalog, updates: Boolean, busy: Boolean) {
    val app = ThorApp.instance
    val now = if (busy) app.serverInfo.now?.takeIf { it.running } else null
    val last = if (now == null) app.serverInfo.results[c.id] else null
    // Come from the library's badge: on "Cancel".
    val place = remember { FocusRequester() }
    var there by remember { mutableStateOf(false) }
    val view = remember { BringIntoViewRequester() }
    val inputModes = LocalInputModeManager.current
    LaunchedEffect(busy) {
        if (!busy || !app.settingsToUpdate) return@LaunchedEffect
        app.settingsToUpdate = false
        if (inputModes.inputMode == InputMode.Keyboard) grabFocus(place, null) { there }
        else {
            withFrameNanos {} // laid out first
            view.bringIntoView()
        }
    }
    val leaving by androidx.compose.runtime.produceState<dev.thorreader.app.opds.FollowStore.Leaving?>(null, c.id) { value = app.follows.countOf(c.id) }
    var editing by remember { mutableStateOf(false) }
    val step = rememberStep(editing)
    StepColumn(step) {
        if (editing) CatalogEditForm(c, step.start) { editing = false }
        else AskFirst(
            stringResource(R.string.remove_named_ask, c.name), FollowedTexts.leaves(leaving).read(), stringResource(R.string.remove),
            onYes = { app.catalogs.remove(c) },
        ) { button, ask ->
            EntryRow(
                c.name, (now?.let(ServerModel::status) ?: last?.let(ServerModel::result) ?: facts(plain(c.host), c.user?.let { ui(R.string.catalogs_signed_in_as, it) }))?.read(),
                subColor = if (last != null && ServerModel.warns(last)) Ink.WarningOnRow else Ink.Secondary, under = true,
            ) {
                GlassButton(stringResource(R.string.open)) {
                    app.settingsOpen = false
                    app.browsing = c
                }
                if (updates || busy) CatalogUpdateButton(c.id, busy, Modifier.bringIntoViewRequester(view).focusRequester(place).onFocusChanged { there = it.isFocused })
                // (Not during an update: it is for the old address.)
                GlassButton(stringResource(R.string.catalogs_edit), step.start, enabled = !busy) { editing = true }
                GlassButton(stringResource(R.string.remove), button, onClick = ask)
            }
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
    class Found<T>(val book: Long, val list: List<T>, val error: UiText?)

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
    var error by remember { mutableStateOf<UiText?>(null) }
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
                    { MatchSearch.Found(b.id, emptyList(), it.said?.let { why -> ui(R.string.search_failed_why, why) } ?: ui(R.string.search_failed)) },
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
        stringResource(R.string.match_title), onClose = ::close, scrollKey = current?.id,
        header = {
            Text(
                facts(
                    ui(R.string.match_progress, (index + 1).coerceAtMost(ids.size), ids.size),
                    if (chosen > 0) uiCount(R.plurals.match_chosen, chosen) else null,
                )!!.read(),
                color = Ink.Secondary, style = TypeScale.Caption,
            )
        },
        footer = if (current == null) null else ({
            GlassButton(stringResource(R.string.match_none)) {
                if (!ready(current)) return@GlassButton
                busy = true
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { app.lookup.dismissMatch(current) } }
                    busy = false
                    next()
                }
            }
            Spacer(Modifier.weight(1f))
            PrimaryButton(stringResource(R.string.match_skip)) { if (ready(current)) next() }
        }),
    ) {
        val b = current
        if (b == null || id == null) {
            Text(stringResource(R.string.loading), color = Ink.Secondary, style = TypeScale.Body)
            return@OverlayPanel
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BookCover(b, Modifier.size(72.dp, 104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(b.title, color = Ink.Primary, style = TypeScale.Body.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(b.fileName, color = HouseStyle.Subtle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.match_not_sure), color = Ink.WarningOnRow, fontSize = 13.sp)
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
            stringResource(R.string.match_search_for), name, { name = it }, hint = stringResource(R.string.match_search_hint),
            modifier = Modifier.onFocusChanged { onField = it.hasFocus }.panelStart(),
        )
        Chip(stringResource(R.string.match_search_again)) { if (!busy) search(b, name) }
        val found = matches.of(b.id)
        val justFound = rememberTooSoon(found)
        when {
            found == null -> Text(stringResource(R.string.searching), color = HouseStyle.Subtle, fontSize = 13.sp)
            found.list.isEmpty() ->
                Text(found.error?.read() ?: stringResource(R.string.match_nothing), color = if (found.error != null) Ink.WarningOnRow else HouseStyle.Subtle, fontSize = 13.sp)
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
                                error = ui(R.string.match_not_saved)
                            }
                        }
                    }
                }
            }
        }
        error?.let { Text(it.read(), color = Ink.WarningOnRow, fontSize = 13.sp) }
        if (busy) Text(stringResource(R.string.saving), color = HouseStyle.Subtle, fontSize = 13.sp)
        Text(
            stringResource(R.string.match_help),
            color = HouseStyle.Subtle, fontSize = 12.sp,
        )
    }
}

// ---- Edit info ---------------------------------------------------------------------------------

/** Edit a book's info by hand; edited fields are never changed by the online lookup. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun EditInfoPanel(book: Book, say: (UiText) -> Unit) {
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
    var searchError by remember { mutableStateOf<UiText?>(null) }
    var picked by remember { mutableStateOf<Candidate?>(null) }

    val offerSend by produceState(false, book.uri) {
        value = withContext(Dispatchers.Default) { app.serverSend.hasDestination(book) }
    }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<UiText?>(null) }
    fun close() { app.editInfoBook = null }

    fun save(send: Boolean = false) {
        if (saving || app.editInfoBook !== book) return
        saving = true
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
        val done = changed.isNotEmpty() || picked != null
        suspend fun write() {
            app.shelves.followingSeries(byHand = true) {
                // (Its server's info may have come while this was open: only what was changed here is written over it.)
                val now = app.db.books().get(updated.id) ?: return@followingSeries
                app.db.books().saveMeta(dev.thorreader.app.metadata.ServerRules.byHand(now, updated, changed, done))
            }
            android.util.Log.i(dev.thorreader.app.TAG, "Edit info saved for '${updated.title}': edited ${changed.ifEmpty { listOf("nothing") }}")
        }
        // Closing the panel can cancel the preview, but never the save.
        if (!send) {
            app.scope.launch(Dispatchers.IO) { write() }
            close()
            return
        }
        val writeAndRead = app.scope.async(Dispatchers.IO) {
            runCatching {
                write()
                app.db.books().get(book.id)?.takeIf { it.uri == book.uri }
            }.getOrNull()
        }
        scope.launch {
            val saved = writeAndRead.await()
            if (app.editInfoBook !== book) return@launch
            val message = SendModel.afterSave(saved)
            if (saved == null) {
                saveError = message
                saving = false
                return@launch
            }
            close()
            if (message != null) say(message) else app.serverSend.prepare(saved)
        }
    }

    if (saving) {
        OverlayPanel(stringResource(R.string.edit_info), ::close, showClose = false) {
            GlassButton(stringResource(R.string.saving), Modifier.panelStart(), enabled = false) {}
        }
        return
    }
    OverlayPanel(
        stringResource(R.string.edit_info), onClose = ::close,
        header = saveError?.let { error -> { Text(error.read(), color = Ink.WarningOnRow, style = TypeScale.Label) } },
        footer = {
            GlassButton(stringResource(R.string.cancel)) { close() }
            FlowRow(
                Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (offerSend) GlassButton(stringResource(R.string.send_save)) { save(send = true) }
                PrimaryButton(stringResource(R.string.save)) { save() }
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BookCover(book, Modifier.size(72.dp, 104.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(book.fileName, color = HouseStyle.Subtle, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val source = when (book.lookupState) {
                    "done" -> R.string.edit_from_online
                    "review", "nomatch" -> R.string.edit_needs_review
                    "nokey" -> R.string.edit_needs_key
                    "badkey" -> R.string.edit_bad_key
                    "retry" -> R.string.edit_retry
                    "pending" -> R.string.edit_pending
                    "off" -> R.string.edit_lookup_off
                    else -> R.string.edit_from_file
                }
                val server = rememberServerName(book)
                Text(
                    if (server == null) stringResource(source) else if (server.isEmpty()) "" else stringResource(R.string.server_info_from, server),
                    color = if (book.needsReview) Ink.WarningOnRow else HouseStyle.Subtle, fontSize = 13.sp, maxLines = if (server == null) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                )
                facts(book.publisher?.let(::plain), book.year?.let { plain(it.toString()) }, ServerModel.rating(book.rating), book.storyArc?.let { ui(R.string.edit_arc, it) })?.let {
                    Text(it.read(), color = HouseStyle.Subtle, fontSize = 13.sp)
                }
                CustomCoverChoices(book)
            }
        }
        // The gamepad starts here, not on the pictures above: those change at once.
        Field(stringResource(R.string.title), title, { title = it }, modifier = Modifier.panelStart())
        Field(stringResource(R.string.edit_authors), authors, { authors = it })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(3f)) { Field(stringResource(R.string.series), series, { series = it }) }
            Box(Modifier.weight(1f)) { Field(stringResource(R.string.edit_number), number, { number = it.filter { c -> c.isDigit() || c == '.' } }, number = true) }
            Box(Modifier.weight(1f)) { Field(stringResource(R.string.edit_published), published, { published = it.filter { c -> c.isDigit() }.take(4) }, hint = stringResource(R.string.edit_year), number = true) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.type), color = HouseStyle.Subtle, fontSize = HouseStyle.TextSize)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip(stringResource(R.string.edit_type_auto, stringResource(LibraryLogic.typeLabel(LibraryLogic.typeOf(book.copy(typeOverride = null))))), type == null) { type = null }
                LibraryLogic.TYPES.forEach { t -> Chip(stringResource(LibraryLogic.typeLabel(t)), type == t) { type = t } }
            }
        }
        Field(stringResource(R.string.edit_genres), genres, { genres = it }, hint = stringResource(R.string.edit_genres_hint))
        Field(stringResource(R.string.edit_description), description, { description = it }, singleLine = false)

        // --- Search online (only with "Look up book info online" on: otherwise nothing is contacted) ---
        if (!app.settings.lookupOnline) {
            Text(stringResource(R.string.edit_search_off), color = HouseStyle.Subtle, fontSize = 13.sp)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip(stringResource(if (searching) R.string.searching else R.string.edit_search)) {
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
                        if (candidates.isNullOrEmpty()) searchError = ui(R.string.edit_nothing)
                    } catch (e: Exception) {
                        searchError = when (e) {
                            is dev.thorreader.app.metadata.OfflineException -> ui(R.string.no_connection)
                            is dev.thorreader.app.metadata.BadKeyException -> ui(R.string.edit_key_rejected)
                            else -> e.said?.let { ui(R.string.search_failed_why, it) } ?: ui(R.string.search_failed)
                        }
                    } finally {
                        searching = false
                    }
                }
            }
            Text(stringResource(R.string.edit_pick_help), color = HouseStyle.Subtle, fontSize = 13.sp)
        }
        searchError?.let { HouseBadge(it.read(), color = HouseStyle.Warning, maxLines = 4) }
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
        Text(stringResource(R.string.edit_pictures), color = HouseStyle.Subtle, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterVertically))
        dev.thorreader.app.io.CustomCovers.Part.entries.forEach { part ->
            val custom = dev.thorreader.app.io.CustomCovers.has(book.id, part)
            Chip(stringResource(part.label), custom, trailing = if (custom) ThorIcons.Check else null) {
                host.pickImage { uri ->
                    scope.launch { failed = !dev.thorreader.app.io.CustomCovers.set(app, book.id, part, uri) }
                }
            }
            if (custom) {
                Chip(stringResource(if (part == dev.thorreader.app.io.CustomCovers.Part.FRONT) R.string.edit_original else R.string.edit_default), icon = ThorIcons.Refresh) {
                    dev.thorreader.app.io.CustomCovers.reset(book.id, part)
                }
            }
        }
        // One back cover for every volume of the series (a volume's own still wins).
        val series = book.series?.takeIf { it.isNotBlank() }
        if (series != null) {
            val back = dev.thorreader.app.io.CustomCovers.Part.BACK
            val forSeries = dev.thorreader.app.io.CustomCovers.seriesFile(series, back) != null
            Chip(stringResource(R.string.edit_series_back), forSeries, trailing = if (forSeries) ThorIcons.Check else null) {
                host.pickImage { uri ->
                    scope.launch { failed = !dev.thorreader.app.io.CustomCovers.setForSeries(app, series, back, uri) }
                }
            }
            if (forSeries) Chip(stringResource(R.string.edit_series_back_reset), icon = ThorIcons.Refresh) { dev.thorreader.app.io.CustomCovers.resetSeries(series, back) }
        }
    }
    if (failed) Text(stringResource(R.string.edit_picture_failed), color = Ink.WarningOnRow, fontSize = 13.sp)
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
        if (selected) ThorIcon(ThorIcons.Check, stringResource(R.string.edit_chosen), 18.dp)
        Column(horizontalAlignment = Alignment.End) {
            HouseBadge(c.source)
            Spacer(Modifier.width(1.dp))
            Text(stringResource(R.string.match_score, percent((c.score * 100).toInt()).read()), color = quiet, fontSize = 11.sp)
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
    var cleared by remember { mutableStateOf<UiText?>(null) }
    androidx.compose.runtime.LaunchedEffect(cleared, settings.cacheLimitMb) {
        bytes = withContext(dev.thorreader.app.Background.dispatcher) { dev.thorreader.app.io.CacheBudget.totalBytes(app) }
    }
    ChoiceRow(stringResource(R.string.cache_limit), dev.thorreader.app.io.CacheBudget.CHOICES_MB, settings.cacheLimitMb, { if (it >= 1000) stringResource(R.string.size_gb, it / 1000) else stringResource(R.string.size_mb, it) }) {
        settings.updateCacheLimit(it)
        app.trimCaches()
    }
    EntryRow(stringResource(R.string.cache_in_use, bytes?.let { megabytes(it).read() } ?: "…"), cleared?.read()) {
        GlassButton(stringResource(R.string.cache_clear)) {
            scope.launch {
                val freed = withContext(dev.thorreader.app.Background.dispatcher) { dev.thorreader.app.io.CacheBudget.clear(app) }
                cleared = ui(R.string.cache_freed, megabytes(freed))
            }
        }
    }
    HelpText(
        stringResource(R.string.cache_help),
    )
}
