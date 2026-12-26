package dev.thorreader.app

import android.content.Context
import android.content.res.Resources
import android.text.format.DateFormat
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Texts of the interface, all in res/values/strings_*.xml (PLAN.md "Languages"). In a composable:
 * stringResource / pluralStringResource. Anywhere else (a status, an error, what a pure function works
 * out): a [UiText], which is only read when it is shown, so it is always in the language of the moment.
 */

/** A text that is not read yet: which one, and what goes in it. Can be compared, so states only change when it does. */
@Immutable
sealed interface UiText {
    /** One of the resources. The [args] can be texts too. */
    data class Res(@StringRes val id: Int, val args: List<Any> = emptyList()) : UiText

    /** One of the plurals, for [n]. */
    data class Count(@PluralsRes val id: Int, val n: Int, val args: List<Any>) : UiText

    /** Not of the interface, the same in all languages: a title, a name. */
    data class Plain(val text: String) : UiText

    /** Facts that each stand alone, side by side. Never the pieces of a sentence. */
    data class Joined(val parts: List<UiText>, val between: String) : UiText

    /** A number with the decimals of the language: 1.5, or 1,5. */
    data class Decimal(val value: Double, val least: Int = 0, val most: Int = 1) : UiText

    /** A date ([skeleton]: what is in it, as for [DateFormat.getBestDateTimePattern]), and the time of day if [time]. */
    data class Moment(val ms: Long, val skeleton: String, val time: Boolean = false) : UiText
}

fun ui(@StringRes id: Int, vararg args: Any): UiText = UiText.Res(id, args.asList())

/** [n] things. The text gets [n] first, then [more]. */
fun uiCount(@PluralsRes id: Int, n: Int, vararg more: Any): UiText = UiText.Count(id, n, listOf<Any>(n) + more)

/** A title, a name: the same in every language. */
fun plain(text: String): UiText = UiText.Plain(text)

/** Facts side by side, without the ones that are missing; null if none is there. */
fun facts(vararg parts: UiText?, between: String = " · "): UiText? = facts(parts.asList(), between)

fun facts(parts: List<UiText?>, between: String = " · "): UiText? {
    val there = parts.filterNotNull()
    return if (there.size < 2) there.firstOrNull() else UiText.Joined(there, between)
}

fun percent(value: Int): UiText = ui(R.string.percent, value)

/** Where texts are read from: the app's resources, or the English file in the unit tests. */
interface Words {
    val locale: Locale
    val hours24: Boolean
    fun text(@StringRes id: Int): String
    fun count(@PluralsRes id: Int, n: Int): String
    fun datePattern(skeleton: String): String
}

fun UiText.read(w: Words): String {
    fun List<Any>.read() = Array(size) { i -> this[i].let { if (it is UiText) it.read(w) else it } }
    return when (this) {
        is UiText.Res -> if (args.isEmpty()) w.text(id) else String.format(w.locale, w.text(id), *args.read())
        is UiText.Count -> String.format(w.locale, w.count(id, n), *args.read())
        is UiText.Plain -> text
        is UiText.Joined -> parts.joinToString(between) { it.read(w) }
        is UiText.Decimal -> NumberFormat.getInstance(w.locale).let {
            it.minimumFractionDigits = least
            it.maximumFractionDigits = most
            it.isGroupingUsed = false
            it.roundingMode = java.math.RoundingMode.HALF_UP
            it.format(value)
        }
        is UiText.Moment -> {
            val pattern = w.datePattern(if (!time) skeleton else skeleton + if (w.hours24) "Hm" else "hm")
            SimpleDateFormat(pattern, w.locale).format(Date(ms))
        }
    }
}

private class ResourceWords(private val context: Context) : Words {
    private val res: Resources = context.resources
    override val locale: Locale get() = AppLanguage.shown(res)
    override val hours24: Boolean get() = DateFormat.is24HourFormat(context)
    override fun text(id: Int): String = res.getString(id)
    override fun count(id: Int, n: Int): String = res.getQuantityText(id, n).toString()
    override fun datePattern(skeleton: String): String = DateFormat.getBestDateTimePattern(locale, skeleton)
}

/** The texts as [context] has them. */
fun wordsOf(context: Context): Words = ResourceWords(context)

/** In the language of [context]: for notifications and the like. On screen: the other [read]. */
fun UiText.read(context: Context): String = if (this is UiText.Plain) text else read(ResourceWords(context))

/** In the language of the screen, and again in the new one when it changes. */
@Composable
fun UiText.read(): String {
    LocalConfiguration.current
    return read(LocalContext.current)
}

/** Why it failed, after a sentence of ours that says what did: ours if there is one, else the system's (in English). */
fun Throwable.why(): UiText = said ?: plain((message ?: javaClass.simpleName).take(120))

/** For the log, which is always in English. */
fun UiText.logged(): String = runCatching { read(ThorApp.instance.english) }.getOrElse { toString() }

/** Something went wrong, and [said] tells the user what. */
interface Told {
    val said: UiText
}

/** A failure whose text can be shown. Any other one is only for the log. */
open class SaidException(final override val said: UiText, cause: Throwable? = null) : IOException(null, cause), Told {
    override val message: String get() = said.logged()
}

fun said(@StringRes id: Int, vararg args: Any, cause: Throwable? = null) = SaidException(ui(id, *args), cause)

/** What to tell the user of this failure, if it says something for them. Never the system's own words. */
val Throwable.said: UiText? get() = (this as? Told)?.said

/** [bytes] in whole megabytes. */
fun megabytes(bytes: Long): UiText = ui(R.string.size_mb, UiText.Decimal(bytes / 1048576.0, most = 0))

/** [bytes] in the unit that suits them: "1.5 GB", "3.0 MB", "12 KB". */
fun fileSize(bytes: Long): UiText = when {
    bytes >= 1L shl 30 -> ui(R.string.size_gb, UiText.Decimal(bytes / (1024.0 * 1024 * 1024), 1, 1))
    bytes >= 1L shl 20 -> ui(R.string.size_mb, UiText.Decimal(bytes / (1024.0 * 1024), 1, 1))
    bytes >= 1L shl 10 -> ui(R.string.size_kb, bytes shr 10)
    else -> ui(R.string.size_b, bytes)
}
