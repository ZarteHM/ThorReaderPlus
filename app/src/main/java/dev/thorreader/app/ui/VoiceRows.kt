package dev.thorreader.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.thorreader.app.R
import dev.thorreader.app.appLocale
import dev.thorreader.app.listen.NumberedVoice
import dev.thorreader.app.listen.SpeechEngine
import dev.thorreader.app.listen.VoiceListener
import kotlinx.coroutines.CancellationException

/** These rows share the menu's scroll and focus order, even with dozens of voices. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VoiceRows(listen: VoiceListener, panes: ReaderPanes, opener: FocusRequester) {
    val open = panes.open == ReaderPane.Voice
    val language = listen.language
    val refresh = listen.refresh
    val chosen = listen.chosenEngine
    var engines by remember(refresh) { mutableStateOf(emptyList<SpeechEngine>()) }
    var current by remember(refresh) { mutableStateOf<String?>(null) }
    var voices by remember(refresh, language, chosen) { mutableStateOf(emptyList<NumberedVoice>()) }
    var saved by remember(refresh, language, chosen) { mutableStateOf<String?>(null) }
    var loading by remember(open, language, chosen, refresh) { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var unfolded by remember(language, refresh) { mutableStateOf(false) }

    // Closing cancels the lookup. When folded, only a saved name needs a number.
    LaunchedEffect(open, language, chosen, refresh) {
        if (!open && unfolded) return@LaunchedEffect
        unfolded = open
        loading = true
        failed = false
        try {
            val found = listen.engines()
            engines = found.all
            val name = found.current?.packageName
            current = name
            saved = name?.let(listen::savedVoice)
            if (name != null && (open || saved != null)) {
                val list = listen.voices(name, language)
                failed = list == null
                voices = list.orEmpty()
            } else voices = emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }

    val selected = voices.firstOrNull { it.voice.installed && it.voice.name == saved }
    val automatic = stringResource(R.string.voice_auto)
    val view = remember { BringIntoViewRequester() }
    Row(
        Modifier.fillMaxWidth().focusRequester(opener).bringIntoViewRequester(view)
            .onFocusChanged { if (it.isFocused) panes.openerFocused = ReaderPane.Voice }
            .focusClick(SettingShape) { panes.toggle(ReaderPane.Voice) }
            .background(Surface.Row, SettingShape).heightIn(min = 52.dp).padding(horizontal = SettingPad, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.voice_title), color = Ink.Primary, style = TypeScale.Body)
        Text(selected?.let { voiceLabel(it) } ?: automatic, Modifier.weight(1f), color = Ink.Secondary, style = TypeScale.Body)
        ThorIcon(ThorIcons.ChevronDown, null, 16.dp, Ink.Icon, Modifier.folded(open))
    }
    if (!open) return
    DisposableEffect(listen) { onDispose { listen.stopSample() } }
    // Leave room under the opener for the first choices, including when coming from the bar.
    val room = with(LocalDensity.current) { 232.dp.toPx() }
    LaunchedEffect(Unit) {
        withFrameNanos {}
        view.bringIntoView(Rect(0f, 0f, 1f, room))
    }

    // After an install the focused row may no longer exist.
    val modes = LocalInputModeManager.current
    fun beforeLeaving() {
        listen.stopSample()
        if (modes.inputMode == InputMode.Keyboard) opener.requestFocus()
    }

    val name = current
    val error = listen.sampleProblem
    if (selected == null && error != null) HelpText(stringResource(error.text))
    if (engines.size > 1) {
        SectionLabel(stringResource(R.string.voice_engine))
        for (engine in engines) {
            VoiceOption(engine.label, engine.packageName == name) {
                current = engine.packageName
                listen.chooseEngine(engine.packageName)
            }
        }
    }
    when {
        loading -> HelpText(stringResource(R.string.voice_loading))
        failed -> HelpText(stringResource(R.string.listen_cant))
        name == null -> {
            HelpText(stringResource(R.string.voice_no_engine))
            GlassButton(stringResource(R.string.voice_store)) {
                beforeLeaving()
                listen.openStore()
            }
        }
        else -> {
            SectionLabel(stringResource(R.string.voice_list, language.getDisplayLanguage(appLocale())))
            HelpText(stringResource(R.string.voice_privacy))
            VoiceOption(automatic, selected == null) {
                saved = null
                listen.chooseVoice(name, null)
            }
            if (voices.isEmpty()) HelpText(stringResource(R.string.voice_none))
            for (entry in voices) {
                VoiceOption(voiceLabel(entry), selected == entry) {
                    if (entry.voice.installed) saved = entry.voice.name else beforeLeaving()
                    listen.chooseVoice(name, entry.voice)
                }
                if (entry == selected && error != null) HelpText(stringResource(error.text))
            }
        }
    }
    // The list can arrive after the gamepad has already reached the last button.
    val last = remember { BringIntoViewRequester() }
    var onLast by remember { mutableStateOf(false) }
    LaunchedEffect(loading, engines, error) {
        withFrameNanos {}
        if (onLast) last.bringIntoView()
    }
    GlassButton(stringResource(R.string.voice_settings), Modifier.bringIntoViewRequester(last).onFocusChanged { onLast = it.isFocused }) {
        beforeLeaving()
        listen.openVoiceSettings()
    }
}

@Composable
private fun voiceLabel(entry: NumberedVoice): String {
    val voice = entry.voice
    val parts = mutableListOf(stringResource(R.string.voice_number, entry.number))
    voice.locale.getDisplayCountry(appLocale()).takeIf { it.isNotBlank() }?.let { parts.add(it) }
    if (!voice.installed) parts.add(stringResource(R.string.voice_missing))
    else if (voice.online) parts.add(stringResource(R.string.voice_online))
    return parts.joinToString(" · ")
}

@Composable
private fun VoiceOption(label: String, checked: Boolean, choose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusClick(SettingShape, choose).background(Surface.Row, SettingShape)
            .heightIn(min = 48.dp).padding(horizontal = SettingPad, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, Modifier.weight(1f), color = Ink.Primary, style = TypeScale.Body)
        if (checked) ThorIcon(ThorIcons.Check, stringResource(R.string.picked_one), 18.dp)
    }
}
