package dev.thorreader.app

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import android.view.ContextThemeWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.util.Locale

/**
 * The language of the app: the one of the console, or the one chosen in Settings -> General. Android keeps
 * the choice ([LocaleManager]), so its own settings of the app show the same; the app stores nothing.
 */
object AppLanguage {
    /** [tag] as Android wants it; "" = follow the console. Same order as in Settings and in locales_config.xml. */
    enum class Choice(val tag: String, val label: Int) {
        SYSTEM("", R.string.language_system),
        ENGLISH("en", R.string.language_name_en),
        FRENCH("fr", R.string.language_name_fr),
        SPANISH("es", R.string.language_name_es),
        GERMAN("de", R.string.language_name_de),
        ITALIAN("it", R.string.language_name_it),
        PORTUGUESE("pt-BR", R.string.language_name_pt),
        JAPANESE("ja", R.string.language_name_ja),
    }

    /** The choice for the first of Android's [tags] for the app (chosen there: may have a country more, or less). Pure, unit-tested. */
    fun of(tags: List<String>): Choice {
        val language = tags.firstOrNull()?.substringBefore('-')?.lowercase(Locale.ROOT).orEmpty()
        return Choice.entries.firstOrNull { it.tag.substringBefore('-') == language } ?: Choice.SYSTEM
    }

    private fun manager(context: Context) = context.getSystemService(LocaleManager::class.java)

    fun chosen(context: Context): Choice =
        of(runCatching { manager(context).applicationLocales }.getOrNull()?.let { l -> List(l.size()) { l[it].toLanguageTag() } }.orEmpty())

    fun choose(context: Context, choice: Choice) {
        manager(context).applicationLocales = LocaleList.forLanguageTags(choice.tag)
    }

    /** The languages of the console, whatever the app's: for what is not the interface (the voice, the first day of the week). */
    fun ofConsole(context: Context): List<Locale> {
        val all = runCatching { manager(context).systemLocales }.getOrNull()?.takeIf { !it.isEmpty } ?: return listOf(Locale.getDefault())
        return List(all.size()) { all[it] }
    }

    /** What the texts of [res] are really in (English for a console in a language the app doesn't have). */
    fun shown(res: Resources): Locale = shown(res.getString(R.string.language_tag), res.configuration.locales[0])

    /** With the country of [mine], for its dates, when that is the same language. Pure, unit-tested. */
    fun shown(tag: String, mine: Locale?): Locale {
        val written = Locale.forLanguageTag(tag)
        return if (mine != null && mine.language == written.language) mine else written
    }
}

/** The language of the texts on screen: for dates and names of days. */
@Composable
fun appLocale(): Locale = AppLanguage.shown(stringResource(R.string.language_tag), LocalConfiguration.current.locales[0])

/**
 * The content of each of our windows. Those on the bottom screen are Presentations: they have a context of
 * their own, which can keep the language they were opened with. They get the one of the app here, without
 * being opened again.
 */
@Composable
fun InAppLanguage(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val here = LocalConfiguration.current
    val wanted = ThorApp.instance.locales
    val fixed = remember(context, here, wanted) {
        // (Asked of the context: [here] can say the new language while the texts of the window still come in the old one.)
        // (That of a Presentation can go back to the console's language later, without a word: never left to itself.)
        if (wanted == null || context is android.app.Activity && context.resources.configuration.locales == wanted) null
        else ContextThemeWrapper(context, 0).also { it.applyOverrideConfiguration(Configuration().apply { fontScale = 0f; setLocales(wanted) }) }
    }
    // (One provider for both, or a change of language would throw away what is open below.)
    CompositionLocalProvider(
        LocalContext provides (fixed ?: context),
        LocalConfiguration provides (fixed?.resources?.configuration ?: here),
        content = content,
    )
}
