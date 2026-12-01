package dev.thorreader.app.tracking

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.thorreader.app.ThorApp

/**
 * Where AniList / MyAnimeList send the browser back after signing in (thorreaderplus://auth).
 * Hands the answer over, brings Thor Reader back to the front (Settings still open) and closes.
 */
class AuthActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { ThorApp.instance.tracking.authReturned(it) }
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        }
        finish()
    }
}
