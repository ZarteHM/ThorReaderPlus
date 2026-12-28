package dev.thorreader.app

import dev.thorreader.app.update.AppVersion
import dev.thorreader.app.update.ReadyNote
import dev.thorreader.app.update.Release
import dev.thorreader.app.update.UpdateFail
import dev.thorreader.app.update.UpdateLogic
import dev.thorreader.app.update.UpdateServer
import dev.thorreader.app.update.UpdateState
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/** Updates of the app: which version, which address, when, and what the screen is told. */
class UpdateTest {
    private fun v(s: String) = AppVersion.parse(s)!!
    private val sha = "ab".repeat(32)
    private fun release(name: String, sha: String = this.sha) = Release(name, "https://github.com/x.apk", 14_696_016, sha, "", "")

    private fun asset(name: String, digest: String? = "sha256:$sha", state: String = "uploaded", size: Long = 14_696_016) =
        """{"name":"$name","state":"$state","size":$size,"digest":${digest?.let { "\"$it\"" }},"label":null,
            "browser_download_url":"https://github.com/ZarteHM/ThorReaderPlus/releases/download/t/$name"}"""

    private fun entry(tag: String, vararg assets: String, draft: Boolean = false, body: String = "\"## New\\n- One\"") =
        """{"tag_name":"$tag","draft":$draft,"prerelease":true,"html_url":"https://github.com/r/$tag","body":$body,"assets":[${assets.joinToString()}]}"""

    private fun newest(installed: String, vararg entries: String) = UpdateLogic.newest("[${entries.joinToString()}]", v(installed))

    // ---- versions ----------------------------------------------------------------------------------

    @Test
    fun versionsCompareAsNumbers() {
        val order = listOf("0.3-plus.1", "0.3-plus.2", "0.3.1-plus.1", "0.3.1-plus.3", "0.3.1-plus.10", "0.3.2-plus.1", "0.4-plus.1", "0.10.0-plus.1", "1.0.0-plus.1")
        assertEquals(order, order.shuffled(java.util.Random(4)).sortedBy(::v))
        assertEquals(v("0.3-plus.2"), v("0.3.0-plus.2"))
        assertEquals(v("0.3.1-plus.4"), v("v0.3.1-plus.4"))
    }

    /** From 6.0 on, our versions are plain numbers. The first one is published as "6.0.0-plus.1", for the versions that read nothing else. */
    @Test
    fun plainNumbersFromSixOn() {
        val order = listOf("0.3.1-plus.25", "6.0.0-plus.1", "6.0.0-plus.2", "6.0", "6.0.1", "6.1", "6.2", "6.10", "7.0")
        assertEquals(order, order.shuffled(java.util.Random(4)).sortedBy(::v))
        assertEquals(v("6.0"), v("6.0.0"))
        assertEquals(v("6.1"), v("v6.1"))
        assertEquals(0, v("6.0").compareTo(v("6.0.0")))
        for (t in listOf("0.3", "0.4.0", "1.0", "5.9.9", "6", "6.0.0.1", "6.0-rc1", "6.0-", "6.0\n", "6.0-plus")) assertNull(t, AppVersion.parse(t))
    }

    @Test
    fun sixIsReachedOnceAndDoesntOfferItself() {
        val six = entry("6.0.0-plus.1", asset("ThorReaderPlus-6.0.0-plus.1.apk"))
        val next = entry("6.1", asset("other.apk"), asset("ThorReaderPlus-6.1.apk"))
        val original = entry("0.4", asset("ThorReader-0.4.0.apk"))
        assertEquals("6.0.0-plus.1", newest("0.3.1-plus.25", original, six)?.name)
        assertNull("installed from that very release", newest("6.0", original, six))
        assertEquals("6.1", newest("6.0", six, next)?.name)
        assertEquals("6.10", newest("6.1", entry("6.10", asset("a.apk")), next, six, entry("6.2", asset("a.apk")))?.name)
        assertNull(newest("6.1", six, next))
        assertTrue(newest("6.0", next)!!.url.endsWith("/ThorReaderPlus-6.1.apk"))
        // What was kept before the app was replaced by it.
        val kept = Release.fromJson(release("6.0.0-plus.1").toJson())!!
        assertEquals(UpdateState.UpToDate, UpdateLogic.restored(v("6.0"), kept, true, now))
        assertEquals(UpdateState.Ready(kept), UpdateLogic.restored(v("0.3.1-plus.25"), kept, true, now))
        val one = Release.fromJson(release("6.1").toJson())!!
        assertEquals(UpdateState.Available(one), UpdateLogic.restored(v("6.0"), one, false, now))
        assertEquals(UpdateState.UpToDate, UpdateLogic.restored(v("6.1"), one, true, now))
        assertEquals(UpdateState.Ready(one), UpdateLogic.answered(UpdateState.Ready(one), one))
    }

    @Test
    fun otherTagsAreNotVersions() {
        for (t in listOf("", "0.3.1", "nightly", "0.3.1-plus", "0.3.1-plus.x", "0.3.1-plus.4-rc1", "0.3.1.2-plus.1", "0.3.1-plus.99999999999", " 0.3.1-plus.4", "0.3.1-plus.4\n", "-1.0.0-plus.1")) {
            assertNull(t, AppVersion.parse(t))
        }
    }

    @Test
    fun theInstalledVersionIsReadable() = assertNotNull(AppVersion.parse(BuildConfig.VERSION_NAME))

    // ---- GitHub's answer -----------------------------------------------------------------------------

    @Test
    fun newestWhateverTheOrder() {
        val r = newest(
            "0.3.1-plus.3",
            entry("0.3.1-plus.4", asset("ThorReaderPlus-0.3.1-plus.4.apk")),
            entry("0.3.1-plus.10", asset("ThorReaderPlus-0.3.1-plus.10.apk")),
            entry("0.3.1-plus.3", asset("ThorReaderPlus-0.3.1-plus.3.apk")),
        )!!
        assertEquals("0.3.1-plus.10", r.name)
        assertEquals(sha, r.sha256)
        assertEquals(14_696_016, r.size)
        assertEquals("## New\n- One", r.notes)
        assertEquals("https://github.com/r/0.3.1-plus.10", r.page)
    }

    @Test
    fun neverBack() {
        assertNull(newest("0.3.1-plus.3", entry("0.3.1-plus.3", asset("a.apk")), entry("0.3.1-plus.1", asset("a.apk")), entry("0.3-plus.9", asset("a.apk"))))
        assertNull(newest("0.3.1-plus.3"))
    }

    @Test
    fun skipsWhatCannotBeInstalled() {
        val good = entry("0.3.1-plus.4", asset("ThorReaderPlus-0.3.1-plus.4.apk"))
        for (bad in listOf(
            entry("0.3.1-plus.5", asset("a.apk"), draft = true),
            entry("nightly", asset("a.apk")),
            entry("0.3.1-plus.5"),
            entry("0.3.1-plus.5", asset("source.zip")),
            entry("0.3.1-plus.5", asset("ThorReader-0.3.1-plus.5-debug.apk")),
            entry("0.3.1-plus.5", asset("a.apk", state = "starter")),
            entry("0.3.1-plus.5", asset("a.apk", digest = null)),
            entry("0.3.1-plus.5", asset("a.apk", digest = "sha512:$sha")),
            entry("0.3.1-plus.5", asset("a.apk", digest = "sha256:abcd")),
            entry("0.3.1-plus.5", asset("a.apk"), asset("b.apk")),
            """{"tag_name":"0.3.1-plus.5"}""",
            "null",
        )) assertEquals(bad, "0.3.1-plus.4", newest("0.3.1-plus.3", bad, good)?.name)
    }

    @Test
    fun severalApksOnlyByName() {
        val r = newest("0.3.1-plus.3", entry("0.3.1-plus.4", asset("other.apk"), asset("ThorReaderPlus-0.3.1-plus.4.apk")))
        assertTrue(r!!.url.endsWith("/ThorReaderPlus-0.3.1-plus.4.apk"))
    }

    @Test
    fun emptyNotesAndUnknownSize() {
        val r = newest("0.3.1-plus.3", entry("0.3.1-plus.4", asset("a.apk", size = 0), body = "null"))!!
        assertEquals("", r.notes)
        assertEquals(-1, r.size)
    }

    @Test
    fun anErrorPageIsNotAnAnswer() {
        assertThrows(JSONException::class.java) { UpdateLogic.newest("""{"message":"Not Found"}""", v("0.3.1-plus.3")) }
        assertThrows(JSONException::class.java) { UpdateLogic.newest("<html>", v("0.3.1-plus.3")) }
    }

    @Test
    fun aReleaseIsKeptWhole() {
        val r = Release("0.3.1-plus.4", "https://github.com/a?b=c", -1, sha, "- \"One\"\n- Émile", "https://github.com/p")
        assertEquals(r, Release.fromJson(r.toJson()))
        assertNull(Release.fromJson(null))
        assertNull(Release.fromJson("{}"))
        assertNull(Release.fromJson("broken"))
    }

    // ---- addresses -----------------------------------------------------------------------------------

    @Test
    fun onlyGitHubOverHttps() {
        val s = UpdateServer.GITHUB
        for (u in listOf(
            s.releases,
            "https://github.com/ZarteHM/ThorReaderPlus/releases/download/0.3.1-plus.3/ThorReaderPlus-0.3.1-plus.3.apk",
            "https://release-assets.githubusercontent.com/github-production-release-asset/1?sig=kK%2B&x=a%3Bb",
            "https://objects.githubusercontent.com:443/a",
        )) assertNotNull(u, s.check(u))
        for (u in listOf(
            "http://github.com/a", "https://github.com.evil.example/a", "https://evilgithub.com/a", "https://githubusercontent.com.evil/a",
            "https://evilgithubusercontent.com/a", "https://github.com@evil.example/a", "https://user@github.com/a", "https://github.com:8443/a",
            "https://192.168.1.4/a", "http://10.0.2.2:8000/a", "file:///sdcard/a.apk", "ftp://github.com/a", "github.com/a", "", "https://", "https://git hub.com/",
        )) assertNull(u, s.check(u))
    }

    @Test
    fun redirectsAreResolvedThenChecked() {
        val s = UpdateServer.GITHUB
        val from = URI("https://github.com/a/b")
        assertEquals("https://github.com/c", s.check("/c", from).toString())
        assertNull(s.check("//evil.example/c", from))
        assertNull(s.check("http://github.com/c", from))
        assertNull(s.check("", URI("https://evil.example/")))
    }

    // ---- when ----------------------------------------------------------------------------------------

    private val day = 24 * 3_600_000L
    private val now = 1_800_000_000_000L

    @Test
    fun onceAnHourAfterAnAnswer() {
        val hour = 3_600_000L
        assertTrue(UpdateLogic.due(now, 0, 0))
        assertFalse(UpdateLogic.due(now, now - hour + 1, now - hour + 1))
        assertTrue(UpdateLogic.due(now, now - hour, now - hour))
        assertTrue(UpdateLogic.due(now, now + 24 * hour, 0)) // the clock was set back
        // Without an answer: at a later opening, not at once.
        assertFalse(UpdateLogic.due(now, 0, now - 60_000))
        assertTrue(UpdateLogic.due(now, 0, now - 15 * 60_000))
    }

    @Test
    fun laterHidesOneVersionForAWeek() {
        val four = UpdateState.Available(release("0.3.1-plus.4"))
        fun offer(s: UpdateState, at: Long, on: Boolean = true) = UpdateLogic.offer(s, on, "0.3.1-plus.4", at, now)?.name
        assertNull(offer(four, now))
        assertNull(offer(UpdateState.Ready(four.release), now - 7 * day + 1))
        assertEquals("0.3.1-plus.4", offer(four, now - 7 * day))
        assertEquals("0.3.1-plus.5", offer(UpdateState.Available(release("0.3.1-plus.5")), now))
        assertNull(offer(UpdateState.Available(release("0.3.1-plus.5")), now, on = false))
    }

    @Test
    fun nothingIsAnnouncedWhileItIsUnderWay() {
        val a = UpdateState.Available(release("0.3.1-plus.4"))
        val r = UpdateState.Ready(a.release)
        fun offer(s: UpdateState) = UpdateLogic.offer(s, true, null, 0, now)?.name
        for (s in listOf(UpdateState.Checking(a), UpdateState.Downloading(a, 4), UpdateState.Verifying(a), UpdateState.Confirming(r), UpdateState.Idle, UpdateState.UpToDate)) assertNull(offer(s))
        for (s in listOf(a, r, UpdateState.Failed(a, UpdateFail.DOWNLOAD), UpdateState.NeedsPermission(r))) assertEquals("0.3.1-plus.4", offer(s))
    }

    @Test
    fun howLongGitHubAsksToWait() {
        fun wait(code: Int, remaining: String? = null, reset: Long? = null, after: String? = null) =
            UpdateLogic.limitWait(code, remaining, reset?.toString(), after, now)
        assertEquals(600_000L, wait(403, "0", now / 1000 + 600))
        assertEquals(120_000L, wait(429, after = "120"))
        assertEquals(UpdateLogic.LIMIT_MS, wait(429))
        assertEquals(UpdateLogic.LIMIT_MS, wait(403, "0", now / 1000 + 999_999))
        assertEquals(60_000L, wait(403, "0", now / 1000 + 1))
        assertNull(wait(403, "44", now / 1000 + 600)) // refused, but not for that
        assertNull(wait(404))
        assertNull(wait(500))
    }

    // ---- states ---------------------------------------------------------------------------------------

    @Test
    fun afterAnAnswer() {
        val four = release("0.3.1-plus.4")
        val five = release("0.3.1-plus.5", "cd".repeat(32))
        val ready = UpdateState.Ready(four, ReadyNote.DECLINED)
        assertEquals(UpdateState.UpToDate, UpdateLogic.answered(UpdateState.Idle, null))
        assertEquals(UpdateState.UpToDate, UpdateLogic.answered(ready, null)) // taken back
        assertEquals(UpdateState.Available(four), UpdateLogic.answered(UpdateState.UpToDate, four))
        assertEquals(ready, UpdateLogic.answered(ready, four))
        assertEquals(ready.copy(release = four.copy(notes = "new")), UpdateLogic.answered(ready, four.copy(notes = "new")))
        assertEquals(UpdateState.Available(five), UpdateLogic.answered(ready, five))
        // The same version published again with another file: the old file is no good.
        val again = four.copy(sha256 = five.sha256)
        assertEquals(UpdateState.Available(again), UpdateLogic.answered(ready, again))
    }

    @Test
    fun afterARestart() {
        val four = release("0.3.1-plus.4")
        assertEquals(UpdateState.Ready(four), UpdateLogic.restored(v("0.3.1-plus.3"), four, true, now))
        assertEquals(UpdateState.Available(four), UpdateLogic.restored(v("0.3.1-plus.3"), four, false, now))
        assertEquals(UpdateState.UpToDate, UpdateLogic.restored(v("0.3.1-plus.4"), four, true, now)) // installed
        assertEquals(UpdateState.Idle, UpdateLogic.restored(v("0.3.1-plus.3"), null, false, 0))
    }

    @Test
    fun aFailureKeepsWhatIsKnown() {
        val a = UpdateState.Available(release("0.3.1-plus.4"))
        val f = UpdateState.Failed(UpdateState.Checking(a).base, UpdateFail.OFFLINE)
        assertEquals(a.release, f.release)
        assertFalse(UpdateLogic.busy(f))
        assertEquals(listOf(UpdateFail.OFFLINE, UpdateFail.SERVER, UpdateFail.LIMIT), UpdateFail.entries.filter { it.ofCheck })
    }

    @Test
    fun whereAFailureLeadsAndWhatTryAgainDoes() {
        val a = UpdateState.Available(release("0.3.1-plus.4"))
        val r = UpdateState.Ready(a.release)
        fun again(base: UpdateState.Settled, f: UpdateFail) = UpdateLogic.retry(UpdateState.Failed(UpdateLogic.afterFailure(base, f), f))
        assertEquals(UpdateLogic.Step.CHECK, again(r, UpdateFail.OFFLINE))
        assertEquals(UpdateLogic.Step.DOWNLOAD, again(a, UpdateFail.DOWNLOAD))
        assertEquals(UpdateLogic.Step.DOWNLOAD, again(a, UpdateFail.SPACE))
        assertEquals(UpdateLogic.Step.DOWNLOAD, again(r, UpdateFail.MISSING))
        assertEquals(UpdateLogic.Step.CHECK, again(r, UpdateFail.BAD_FILE)) // published again with another file?
        assertEquals(UpdateLogic.Step.INSTALL, again(r, UpdateFail.INSTALL))
        assertEquals(UpdateLogic.Step.INSTALL, again(r, UpdateFail.SPACE))
        assertEquals(a, UpdateLogic.afterFailure(r, UpdateFail.BAD_FILE))
        assertEquals(r, UpdateLogic.afterFailure(r, UpdateFail.INSTALL))
    }

    @Test
    fun androidIsAtWork() {
        assertFalse(UpdateLogic.installing(null))
        assertFalse(UpdateLogic.installing(0.8f)) // copied, asking
        assertTrue(UpdateLogic.installing(0.9f))
    }

    // ---- the file --------------------------------------------------------------------------------------

    @Test
    fun onlyANewerVersionOfThisVeryApp() {
        val own = UpdateLogic.Apk("dev.thorreader.app.plus", 8, setOf("key"))
        assertNull(UpdateLogic.apkProblem(own.copy(versionCode = 9), own))
        for (bad in listOf(
            null, own, own.copy(versionCode = 7), own.copy(packageName = "dev.thorreader.app", versionCode = 9),
            own.copy(versionCode = 9, signers = setOf("other")), own.copy(versionCode = 9, signers = emptySet()),
            own.copy(versionCode = 9, signers = setOf("key", "other")),
        )) assertNotNull("$bad", UpdateLogic.apkProblem(bad, own))
        assertNotNull(UpdateLogic.apkProblem(own.copy(versionCode = 9, signers = emptySet()), own.copy(signers = emptySet())))
    }
}
