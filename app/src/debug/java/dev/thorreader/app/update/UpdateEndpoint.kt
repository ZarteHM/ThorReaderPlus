package dev.thorreader.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.thorreader.app.TAG
import dev.thorreader.app.engine.Opds

/**
 * Debug builds only (release builds have GitHub and nothing else): updates can come from a test
 * server on the local network. The file is checked as always: checksum, app, version, signature.
 *
 *     adb shell am broadcast -n dev.thorreader.app.plus/dev.thorreader.app.update.UpdateTestReceiver \
 *         --es url http://10.0.2.2:8000/releases.json
 *
 * Without "url": GitHub again. Force-stop the app after it: what it knew is forgotten.
 */
internal object UpdateEndpoint {
    private const val PREFS = "update_test"

    fun server(context: Context): UpdateServer =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("url", null)?.let(::local) ?: UpdateServer.GITHUB

    /** A server at [url], a local address: only that very server is asked. Null for any other address. */
    fun local(url: String): UpdateServer? {
        val own = UpdateServer(url) { (it.scheme == "http" || it.scheme == "https") && Opds.isLocalHost(it.host) }.check(url) ?: return null
        return UpdateServer(url) { it.scheme == own.scheme && it.host == own.host && it.port == own.port }
    }

    fun set(context: Context, url: String?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("url", url).commit()
        context.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().clear().commit()
    }
}

/** Only adb may call it (android.permission.DUMP, in the debug manifest). */
class UpdateTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val url = intent.getStringExtra("url")
        if (url != null && UpdateEndpoint.local(url) == null) {
            Log.w(TAG, "Update test: not a local address")
            return
        }
        UpdateEndpoint.set(context, url)
        Log.i(TAG, "Update test: updates come from ${url ?: "GitHub"}; force-stop the app now")
    }
}
