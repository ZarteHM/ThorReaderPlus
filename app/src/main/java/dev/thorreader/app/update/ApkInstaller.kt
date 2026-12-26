package dev.thorreader.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.IntentCompat
import dev.thorreader.app.ThorApp
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Android's side of an update: reading the APK, its permission, and the install session. */
internal class ApkInstaller(private val context: Context) {
    private val pm get() = context.packageManager
    private val installer get() = pm.packageInstaller

    val allowed: Boolean get() = pm.canRequestPackageInstalls()

    /** Android's page where this app is allowed to install (the user turns it on). */
    fun permissionPage() = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Why [f] isn't [r], or may not replace this app; null if all is well. Reads the whole file. */
    fun problem(f: File, r: Release): String? {
        if (r.size > 0 && f.length() != r.size) return "wrong size"
        if (UpdateHttp.sha256(f) != r.sha256) return "wrong checksum"
        // Android 13 reads the certificates of a file only when the old GET_SIGNATURES is asked for too.
        // Without them signingInfo is null, and the file is refused.
        @Suppress("DEPRECATION")
        val flags = PackageManager.PackageInfoFlags.of((PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong())
        val own = facts(pm.getPackageInfo(context.packageName, flags))
        return UpdateLogic.apkProblem(pm.getPackageArchiveInfo(f.path, flags)?.let(::facts), own)
    }

    private fun facts(p: PackageInfo) = UpdateLogic.Apk(
        p.packageName, p.longVersionCode,
        p.signingInfo?.apkContentsSigners.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        }.toSet(),
    )

    /** Copies [f] into a session of Android's installer. Returns its id; [commit] starts it. */
    @Throws(IOException::class)
    fun prepare(f: File): Int {
        abandonAll()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(f.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED) // Android always asks
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { s ->
                s.openWrite("update.apk", 0, f.length()).use { out ->
                    f.inputStream().use { it.copyTo(out, 64 * 1024) }
                    s.fsync(out)
                }
            }
        } catch (e: Exception) {
            abandon(id)
            throw e
        }
        return id
    }

    fun commit(id: Int) {
        // Mutable: Android adds the result to it. Explicit, and the receiver isn't exported: only
        // Android, through this very intent, can answer.
        val answer = PendingIntent.getBroadcast(
            context, id, Intent(context, UpdateReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        installer.openSession(id).use { it.commit(answer.intentSender) }
    }

    /** The user said yes and Android is at work on session [id]. */
    fun installing(id: Int): Boolean = UpdateLogic.installing(runCatching { installer.getSessionInfo(id)?.progress }.getOrNull())

    fun abandon(id: Int) {
        runCatching { installer.abandonSession(id) }
    }

    /** Sessions left by an install that never ended keep their copy of the APK. */
    fun abandonAll() {
        runCatching { installer.mySessions.forEach { abandon(it.sessionId) } }
    }
}

/** Android's answers about the install session: its question to show, then how it ended. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ThorApp.instance.updates.onInstallStatus(
            id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1),
            status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java),
        )
    }
}
