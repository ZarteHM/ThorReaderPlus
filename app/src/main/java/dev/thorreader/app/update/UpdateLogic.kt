package dev.thorreader.app.update

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI

/**
 * "0.3.1-plus.4", then, from 6.0 on, simply "6.0" or "6.0.1". The numbers are compared as numbers: plus.10 comes after plus.3,
 * 6.10 after 6.2. A plain number is newer than the same one with "-plus": 6.0 was published as "6.0.0-plus.1", the only form
 * the versions before it can read, and must not offer itself.
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int, val plus: Int) : Comparable<AppVersion> {
    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.plus })

    companion object {
        private val FORM = Regex("""v?(\d{1,6})\.(\d{1,6})(?:\.(\d{1,6}))?(?:-plus\.(\d{1,6}))?""")

        /** [plus] of a plain number: after all the others. */
        private const val PLAIN = Int.MAX_VALUE

        /** The first of our versions with a plain number. */
        private const val FIRST_PLAIN = 6

        /** Null for anything else: a plain number below 6 is a tag of the original app. */
        fun parse(text: String): AppVersion? {
            val (major, minor, patch, plus) = FORM.matchEntire(text)?.destructured ?: return null
            if (plus.isEmpty() && major.toInt() < FIRST_PLAIN) return null
            return AppVersion(major.toInt(), minor.toInt(), patch.toIntOrNull() ?: 0, plus.toIntOrNull() ?: PLAIN)
        }
    }
}

/** A version published on GitHub, and its APK. [size] is -1 when unknown. */
data class Release(
    val name: String, val url: String, val size: Long, val sha256: String,
    /** What's new, in Markdown; may be empty. */
    val notes: String,
    /** The version's page on GitHub. */
    val page: String,
) {
    val version: AppVersion? get() = AppVersion.parse(name)

    fun toJson(): String = JSONObject()
        .put("name", name).put("url", url).put("size", size).put("sha256", sha256).put("notes", notes).put("page", page).toString()

    companion object {
        fun fromJson(text: String?): Release? = try {
            text?.let(::JSONObject)?.let {
                Release(it.getString("name"), it.getString("url"), it.getLong("size"), it.getString("sha256"), it.getString("notes"), it.getString("page"))
            }?.takeIf { it.version != null }
        } catch (e: JSONException) {
            null
        }
    }
}

/** Why it stopped. The exact cause is only in the log. */
enum class UpdateFail {
    // The check.
    OFFLINE, SERVER, LIMIT,

    // The download; SPACE also when installing.
    DOWNLOAD, SPACE,

    /** Wrong size, checksum, app, version or signature: the file is deleted. */
    BAD_FILE,

    /** The file downloaded before is gone (Android empties caches when space is short). */
    MISSING,

    /** Android refused to install it. */
    INSTALL;

    val ofCheck: Boolean get() = this == OFFLINE || this == SERVER || this == LIMIT
}

/** What happened just before [UpdateState.Ready]. */
enum class ReadyNote {
    NONE,

    /** Android's permission has just been given. Nothing installs by itself. */
    ALLOWED,

    /** The user said no in Android's window. */
    DECLINED,
}

/** Where the update is. [Settled] ones last; the others carry the settled one they came from or go to. */
sealed interface UpdateState {
    /** The settled state behind this one: what is known, and which button makes sense. */
    val base: Settled

    /** The version it is about, or null. */
    val release: Release? get() = base.release

    sealed interface Settled : UpdateState {
        override val base: Settled get() = this
        override val release: Release?
    }

    /** Never checked. */
    data object Idle : Settled {
        override val release: Release? get() = null
    }

    data object UpToDate : Settled {
        override val release: Release? get() = null
    }

    data class Available(override val release: Release) : Settled

    /** Downloaded and checked. */
    data class Ready(override val release: Release, val note: ReadyNote = ReadyNote.NONE) : Settled

    /** Asked by the user (an automatic check doesn't show). */
    data class Checking(override val base: Settled) : UpdateState

    /** [percent] is -1 when the size is unknown. */
    data class Downloading(override val base: Available, val percent: Int) : UpdateState

    /** The file is being checked: after the download, and again before installing. */
    data class Verifying(override val base: Settled) : UpdateState

    /** Android must first be told that this app may install one. */
    data class NeedsPermission(override val base: Ready) : UpdateState

    /** Android's own window is asking; [installing]: the user said yes, and Android is at work. */
    data class Confirming(override val base: Ready, val installing: Boolean = false) : UpdateState

    data class Failed(override val base: Settled, val reason: UpdateFail) : UpdateState
}

/** The decisions, without Android, so that they can be tested. */
object UpdateLogic {
    const val CHECK_EVERY_MS = 3_600_000L

    /** After a check without an answer, an automatic one waits at least this long. */
    const val RETRY_MS = 15 * 60_000L
    const val LATER_MS = 7 * 24 * 3_600_000L
    const val LIMIT_MS = 3_600_000L

    /** No APK of this app is near that. */
    const val MAX_APK = 200L shl 20
    private const val MAX_NOTES = 20_000

    /**
     * An automatic check is due: the last answer is an hour old, and the last try not a moment ago.
     * 0: never. A clock set back counts as due, not as "wait for years".
     */
    fun due(now: Long, answeredAt: Long, triedAt: Long): Boolean =
        passed(now, answeredAt, CHECK_EVERY_MS) && passed(now, triedAt, RETRY_MS)

    private fun passed(now: Long, since: Long, ms: Long) = since <= 0L || now < since || now - since >= ms

    /** "Later" was chosen for [hidden], less than 7 days ago; any other version is announced. */
    fun hidden(name: String, hidden: String?, hiddenAt: Long, now: Long): Boolean =
        name == hidden && !passed(now, hiddenAt, LATER_MS)

    /**
     * The newest version in GitHub's answer that is newer than [installed], or null. Pre-releases
     * count (most of ours are). Drafts, tags that aren't ours, releases without a finished APK or
     * without GitHub's checksum of it are skipped. Throws [JSONException] if it isn't that answer.
     */
    fun newest(json: String, installed: AppVersion): Release? {
        val all = JSONArray(json)
        return (0 until all.length()).mapNotNull { all.optJSONObject(it) }.mapNotNull(::release)
            .filter { it.version!! > installed }.maxByOrNull { it.version!! }
    }

    private fun release(o: JSONObject): Release? {
        if (o.optBoolean("draft")) return null
        val tag = o.text("tag_name")
        if (AppVersion.parse(tag) == null) return null
        val assets = o.optJSONArray("assets") ?: return null
        val apks = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }.filter {
            val n = it.text("name")
            n.endsWith(".apk", ignoreCase = true) && !n.contains("debug", ignoreCase = true) && it.text("state") == "uploaded"
        }
        // One APK, or the one named after the version: never a guess between several.
        val apk = apks.singleOrNull() ?: apks.singleOrNull { it.text("name") == "ThorReaderPlus-$tag.apk" } ?: return null
        val sha = sha256(apk.text("digest")) ?: return null
        val url = apk.text("browser_download_url").ifEmpty { return null }
        val size = apk.optLong("size", -1L).takeIf { it > 0 } ?: -1L
        return Release(tag, url, size, sha, o.text("body").trim().take(MAX_NOTES), o.text("html_url"))
    }

    /** optString() gives "null" for a JSON null on Android. */
    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

    /** "sha256:<64 hex digits>" to the digits; null for anything else. */
    fun sha256(digest: String): String? =
        digest.removePrefix("sha256:").lowercase().takeIf { digest.startsWith("sha256:") && it.length == 64 && it.all { c -> c in "0123456789abcdef" } }

    /** After an answer: [found] is the newer version, or null. A file already there stays ready. */
    fun answered(before: UpdateState.Settled, found: Release?): UpdateState.Settled = when {
        found == null -> UpdateState.UpToDate
        before is UpdateState.Ready && before.release.sha256 == found.sha256 && before.release.name == found.name -> before.copy(release = found)
        else -> UpdateState.Available(found)
    }

    /** At the start, from what was kept: an update that has been installed meanwhile is over. */
    fun restored(installed: AppVersion?, kept: Release?, ready: Boolean, answeredAt: Long): UpdateState.Settled {
        val v = kept?.version
        return when {
            installed != null && v != null && v > installed -> if (ready) UpdateState.Ready(kept) else UpdateState.Available(kept)
            answeredAt > 0L -> UpdateState.UpToDate
            else -> UpdateState.Idle
        }
    }

    /** Something is under way: another action must wait. */
    fun busy(s: UpdateState): Boolean =
        s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Verifying || s is UpdateState.Confirming

    enum class Step { CHECK, DOWNLOAD, INSTALL }

    /** "Try again" after [f]. A file that isn't right may have been published again: its checksum is asked for first. */
    fun retry(f: UpdateState.Failed): Step = when {
        f.reason.ofCheck || f.reason == UpdateFail.BAD_FILE -> Step.CHECK
        f.base is UpdateState.Ready -> Step.INSTALL
        else -> Step.DOWNLOAD
    }

    /** Where the state goes back to when a step from [base] fails: without its file, a version is only available. */
    fun afterFailure(base: UpdateState.Settled, f: UpdateFail): UpdateState.Settled =
        if (f == UpdateFail.BAD_FILE || f == UpdateFail.MISSING) UpdateState.Available(base.release!!) else base

    /**
     * From a session's progress: Android counts 0.8 for the copy, all there once it asks its question, and 0.1
     * more as soon as it starts to install (PackageInstallerSession, Android 13 and 14). Null: no session.
     */
    fun installing(progress: Float?): Boolean = progress != null && progress > 0.85f

    /** The version to announce in the library, or null. */
    fun offer(s: UpdateState, on: Boolean, hidden: String?, hiddenAt: Long, now: Long): Release? =
        s.release?.takeIf { on && !busy(s) && !hidden(it.name, hidden, hiddenAt, now) }

    /** Room for the file and for Android's own copy of it, and some to spare. */
    fun spaceNeeded(size: Long): Long = (if (size > 0) size else 30L shl 20) * 2 + (50L shl 20)

    /** The file is there already: room for Android's copy. */
    fun spaceToInstall(size: Long): Long = size + (50L shl 20)

    /** What matters of an APK, or of the installed app. */
    data class Apk(val packageName: String, val versionCode: Long, val signers: Set<String>)

    /** Why [apk] may not replace [installed] (for the log), or null if it may. */
    fun apkProblem(apk: Apk?, installed: Apk): String? = when {
        apk == null -> "not a readable APK"
        apk.packageName != installed.packageName -> "another app (${apk.packageName})"
        apk.versionCode <= installed.versionCode -> "not newer (code ${apk.versionCode}, installed ${installed.versionCode})"
        apk.signers.isEmpty() || apk.signers != installed.signers -> "signed with another key"
        else -> null
    }

    /** How long GitHub asks to wait after an answer [code], in ms; null if it isn't about too many requests. */
    fun limitWait(code: Int, remaining: String?, reset: String?, retryAfter: String?, now: Long): Long? {
        val after = retryAfter?.trim()?.toLongOrNull()?.times(1000)
        if (code != 429 && !(code == 403 && (remaining?.trim() == "0" || after != null))) return null
        val until = reset?.trim()?.toLongOrNull()?.times(1000)?.minus(now)?.takeIf { it > 0 && remaining?.trim() == "0" }
        return (after ?: until ?: LIMIT_MS).coerceIn(60_000L, LIMIT_MS)
    }
}

/** Where releases are listed, and which addresses may be asked at all (redirects too). */
class UpdateServer(val releases: String, private val allowed: (URI) -> Boolean) {
    /** [text] as an address that may be asked (resolved against [from], for a redirect), or null. */
    fun check(text: String, from: URI? = null): URI? = runCatching {
        val u = URI(text)
        if (from != null) from.resolve(u) else u
    }.getOrNull()?.takeIf { it.host != null && it.rawUserInfo == null && allowed(it) }

    companion object {
        /** Most releases of the fork are pre-releases, which "/releases/latest" leaves out: the list is read. */
        val GITHUB = UpdateServer("https://api.github.com/repos/ZarteHM/ThorReaderPlus/releases") { u ->
            val host = u.host.lowercase()
            u.scheme.equals("https", ignoreCase = true) && (u.port == -1 || u.port == 443) &&
                (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
        }
    }
}
