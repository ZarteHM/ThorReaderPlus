package dev.thorreader.app.ui

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.util.Log
import android.view.Display
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import dev.thorreader.app.HostActivity
import dev.thorreader.app.ReadingMode
import dev.thorreader.app.TAG
import dev.thorreader.app.ThorApp

/** An installed dictionary or translator that takes a few words. */
internal class LookUpApp(val component: ComponentName, val action: String, val label: String, val icon: ImageBitmap?)

/**
 * The words chosen, given to another app: only to the one the reader picks in our own list, and only the words. The app must
 * say itself that it takes them ([ACTIONS], the same three as in the manifest); nothing is sent before.
 */
internal object LookUp {
    val ACTIONS = listOf(Intent.ACTION_PROCESS_TEXT, Intent.ACTION_TRANSLATE, Intent.ACTION_DEFINE)

    /** Not on the main thread. The one used last comes first. */
    fun apps(app: ThorApp, last: String?): List<LookUpApp> {
        val pm = app.packageManager
        val found = ACTIONS.flatMap { action ->
            runCatching { pm.queryIntentActivities(ask(action), PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())) }
                .onFailure { Log.w(TAG, "Look up: could not ask for $action", it) }.getOrDefault(emptyList())
                .filter { usable(it, app.packageName) }
                .map { LookUpApp(ComponentName(it.activityInfo.packageName, it.activityInfo.name), action, it.loadLabel(pm).toString().ifBlank { it.activityInfo.packageName }, icon(it, pm)) }
        }
        return order(found, last, { it.component.packageName to it.label }, { it.component.flattenToString() }, { it.label })
    }

    /** One row per name in a package (an app can take the same words in several ways), by name, the [last] used first. Pure, unit-tested. */
    fun <T> order(found: List<T>, last: String?, same: (T) -> Any, id: (T) -> String, name: (T) -> String): List<T> =
        found.distinctBy(same).sortedWith(compareBy<T> { id(it) != last }.thenBy(String.CASE_INSENSITIVE_ORDER, name))

    private fun usable(r: ResolveInfo, own: String): Boolean =
        r.activityInfo?.let { it.exported && it.permission == null && it.packageName != own } == true

    private fun icon(r: ResolveInfo, pm: PackageManager): ImageBitmap? = runCatching { r.loadIcon(pm).toBitmap(ICON_PX, ICON_PX).asImageBitmap() }.getOrNull()

    private fun ask(action: String): Intent = Intent(action).apply { if (action == Intent.ACTION_PROCESS_TEXT) type = "text/plain" }

    private fun give(to: LookUpApp, words: String): Intent = ask(to.action).setComponent(to.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply {
        if (to.action == Intent.ACTION_PROCESS_TEXT) {
            putExtra(Intent.EXTRA_PROCESS_TEXT, words)
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        } else {
            putExtra(Intent.EXTRA_TEXT, words)
        }
    }

    /** Opens [to] with [words], on the screen the page isn't on if Android lets it. False: it couldn't be opened. */
    fun open(app: ThorApp, to: LookUpApp, words: String): Boolean {
        val from = HostActivity.front() ?: return false
        val intent = give(to, words)
        val other = if (app.settings.mode == ReadingMode.BOTTOM) Display.DEFAULT_DISPLAY else app.bottomDisplay()?.displayId
        val there = other != null && runCatching { app.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(from, other, intent) }.getOrDefault(false)
        if (there && runCatching { from.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(other!!).toBundle()) }.isSuccess) {
            Log.i(TAG, "Look up: ${to.component.packageName} on display $other")
            return true
        }
        return runCatching { from.startActivity(intent) }
            .onSuccess { Log.i(TAG, "Look up: ${to.component.packageName}, where Android puts it") }
            .onFailure { Log.w(TAG, "Look up: ${to.component.packageName} did not open", it) }.isSuccess
    }

    private const val ICON_PX = 96
}
