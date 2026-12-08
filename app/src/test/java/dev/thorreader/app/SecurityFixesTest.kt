package dev.thorreader.app

import dev.thorreader.app.data.Book
import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.engine.MangaUnits.Kind
import dev.thorreader.app.engine.Opds
import dev.thorreader.app.importer.BookFormat
import dev.thorreader.app.metadata.Candidate
import dev.thorreader.app.metadata.MetaApply
import dev.thorreader.app.tracking.Tracking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixes from the review of the merged contributor changes. */
class SecurityFixesTest {

    // ---- catalogs: who gets a sign-in over plain http ------------------------------------------

    @Test
    fun signInOverHttpOnlyToPrivateIpAddresses() {
        for (h in listOf(
            "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.3.4",
            "::1", "[::1]", "fd12::1", "[fc00::5]", "fe80::1", "febf::1",
        )) {
            assertTrue(h, Opds.signInOverHttpAllowed(h, tailscaleUp = false))
        }
        for (h in listOf(
            // Names: answered by whatever network the device is on.
            "localhost", "nas.local", "server.lan", "box.home.arpa", "my.localhost",
            // The internet, and look-alikes.
            "8.8.8.8", "172.32.0.1", "192.169.1.1", "11.0.0.1", "2001:db8::1", "fec0::1",
            "010.0.0.1", "192.168.1", "192.168.1.256", "fdexample.com", "10.0.0.5.nip.io", null,
        )) {
            assertFalse(h.toString(), Opds.signInOverHttpAllowed(h, tailscaleUp = true))
        }
    }

    @Test
    fun tailscaleRangeOnlyWithTailscaleOn() {
        for (h in listOf("100.64.0.1", "100.101.5.6", "100.127.255.254")) {
            assertTrue(h, Opds.isTailscaleIp(h))
            assertTrue(h, Opds.signInOverHttpAllowed(h, tailscaleUp = true))
            assertFalse(h, Opds.signInOverHttpAllowed(h, tailscaleUp = false))
        }
        for (h in listOf("100.63.0.1", "100.128.0.1", "100.64.0")) assertFalse(h, Opds.isTailscaleIp(h))
    }

    @Test
    fun homeNamesStillBrowseOverHttp() {
        // Browsing (no sign-in) over http stays allowed for home-network names.
        for (h in listOf("nas.local", "server.lan", "box.home.arpa", "localhost", "192.168.1.20", "100.101.5.6")) {
            assertTrue(h, Opds.isLocalHost(h))
        }
        assertFalse(Opds.isLocalHost("example.com"))
    }

    // ---- reading lists: a sign-in answer is only taken when one was started ---------------------

    @Test
    fun signInAnswerNeedsThePendingSignIn() {
        val now = 1_000_000L
        val until = now + Tracking.AuthCheck.PENDING_MS
        fun ok(ps: String?, st: String?, u: Long, svc: String, ret: String?, req: Boolean) =
            Tracking.AuthCheck.accepts(ps, st, u, now, svc, ret, req)
        // Started and answered with its state.
        assertTrue(ok("ANILIST", "anilistabc", until, "ANILIST", "anilistabc", false))
        assertTrue(ok("MAL", "malxyz", until, "MAL", "malxyz", true))
        // AniList without a state back: the pending sign-in alone. MyAnimeList: never.
        assertTrue(ok("ANILIST", "anilistabc", until, "ANILIST", null, false))
        assertFalse(ok("MAL", "malxyz", until, "MAL", null, true))
        // Nothing started (a link from another app or web page), wrong state, other service, too late.
        assertFalse(ok(null, null, 0L, "ANILIST", null, false))
        assertFalse(ok("ANILIST", "anilistabc", until, "ANILIST", "anilistEVIL", false))
        assertFalse(ok("MAL", "malxyz", until, "ANILIST", "malxyz", false))
        assertFalse(ok("ANILIST", "anilistabc", now - 1, "ANILIST", "anilistabc", false))
        // A deadline further away than a sign-in may wait (clock changed): not trusted.
        assertFalse(ok("ANILIST", "anilistabc", now + 2 * Tracking.AuthCheck.PENDING_MS, "ANILIST", "anilistabc", false))
    }

    // ---- manga volumes / chapters from names ----------------------------------------------------

    @Test
    fun titlesStartingWithLettersAndNumbersAreNotUnits() {
        for (n in listOf(
            "T 2 Judgment Day.epub", "V3 Rising.cbz", "#1 Bestseller.epub", "T2 - Trainspotting.epub",
            "t2.cbz", "v3.cbz", "#1.cbz", "c047.cbz", "V 3 Title.cbz", "Volume3x.cbz",
        )) {
            assertNull(n, MangaUnits.fromFileName(n))
        }
    }

    @Test
    fun yearsAreNotChapters() {
        assertNull(MangaUnits.fromFileName("Batman 1989.cbz"))
        assertNull(MangaUnits.fromFileName("Spider-Man 2099.cbz"))
        assertNull(MangaUnits.fromFileName("Dune 2021.epub"))
        // Real chapter numbers still are.
        assertEquals(MangaUnits.Unit("One Piece", Kind.CHAPTER, null, 1045f), MangaUnits.fromFileName("One Piece 1045.cbz"))
        assertEquals(MangaUnits.Unit("Blue Period", Kind.CHAPTER, null, 47f), MangaUnits.fromFileName("Blue Period 047.cbz"))
    }

    @Test
    fun seriesLessNamesStillWork() {
        assertEquals(MangaUnits.Unit(null, Kind.CHAPTER, null, 47f), MangaUnits.fromFileName("Chapitre 47.cbz"))
        assertEquals(MangaUnits.Unit(null, Kind.VOLUME, 3f, null), MangaUnits.fromFileName("Tome 3.cbz"))
        assertEquals(MangaUnits.Unit(null, Kind.CHAPTER, 2f, 12.5f), MangaUnits.fromFileName("Vol.02 Ch.012.5.cbz"))
        assertEquals(MangaUnits.Unit("Series", Kind.CHAPTER, 5f, 47f), MangaUnits.fromFileName("Series v05 c047.cbz"))
    }

    // ---- applying online info -------------------------------------------------------------------

    private fun manga(name: String, number: Float?, description: String? = null) = Book(
        uri = "u:$name", fileName = name, format = BookFormat.CBZ.name, sizeBytes = 1,
        title = name.substringBeforeLast('.'), isManga = true, seriesNumber = number, description = description,
    )

    private fun found(volume: Float?, story: String? = null) = Candidate(
        source = "AniList", id = "1", title = "Series", series = "Series", isManga = true,
        description = "The series", volumeNumber = volume, volumeDescription = story,
    )

    @Test
    fun aChapterIsNeverMadeAVolume() {
        val b = manga("Series v05 c047.cbz", 47f)
        val a = MetaApply.apply(b, found(5f))
        assertEquals(47f, a.seriesNumber)
        assertEquals("Series v05 c047", a.title)
    }

    @Test
    fun onlineVolumeNumberOnlyFillsAGap() {
        // No number yet: filled.
        assertEquals(4f, MetaApply.apply(manga("Series v04.cbz", null), found(4f)).seriesNumber)
        // A number the file name doesn't give: kept.
        val other = manga("Series Special.cbz", 7f)
        assertEquals(7f, MetaApply.apply(other, found(2f)).seriesNumber)
    }

    @Test
    fun ownDescriptionIsKept() {
        val b = manga("Series v04.cbz", 4f, description = "From ComicInfo")
        assertEquals("From ComicInfo", MetaApply.apply(b, found(4f, story = "Open Library story")).description)
        // None of its own: the volume's story first, then the series'.
        assertEquals("Open Library story", MetaApply.apply(manga("Series v04.cbz", 4f), found(4f, story = "Open Library story")).description)
        assertEquals("The series", MetaApply.apply(manga("Series v04.cbz", 4f), found(4f)).description)
    }
}
