package dev.thorreader.app

import dev.thorreader.app.engine.MangaUnits
import dev.thorreader.app.tracking.Entry
import dev.thorreader.app.tracking.ListStatus
import dev.thorreader.app.tracking.Service
import dev.thorreader.app.tracking.TrackLogic
import dev.thorreader.app.tracking.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Reading lists: what a closed volume / chapter / book sends, and that lists only go forward. */
class TrackLogicTest {
    private fun vol(n: Float) = MangaUnits.Unit("Blue Period", MangaUnits.Kind.VOLUME, n, null)
    private fun ch(n: Float) = MangaUnits.Unit("Blue Period", MangaUnits.Kind.CHAPTER, null, n)
    private val work = Work(Service.ANILIST, 1, "Blue Period", volumes = 14, chapters = 60)

    @Test
    fun finishedVolumeCountsItself() {
        val u = TrackLogic.mangaUpdate(vol(3f), 1f, completed = true)!!
        assertEquals(3, u.count)
        assertEquals(true, u.byVolume)
    }

    @Test
    fun halfReadVolumeCountsThePreviousOnes() {
        assertEquals(2, TrackLogic.mangaUpdate(vol(3f), 0.5f, completed = false)!!.count)
        assertNull(TrackLogic.mangaUpdate(vol(1f), 0.5f, completed = false)) // nothing finished yet
    }

    @Test
    fun almostTheEndCountsAsRead() {
        assertEquals(47, TrackLogic.mangaUpdate(ch(47f), 0.98f, completed = false)!!.count)
    }

    @Test
    fun inBetweenChapter() {
        assertEquals(47, TrackLogic.mangaUpdate(ch(47.5f), 1f, completed = true)!!.count)
    }

    @Test
    fun newEntryIsReading() {
        val e = TrackLogic.nextMangaEntry(TrackLogic.mangaUpdate(ch(5f), 1f, true)!!, null, work)!!
        assertEquals(ListStatus.READING, e.status)
        assertEquals(5, e.chapters)
    }

    @Test
    fun neverGoesBack() {
        val u = TrackLogic.mangaUpdate(ch(5f), 1f, true)!!
        assertNull(TrackLogic.nextMangaEntry(u, Entry(ListStatus.READING, 10, 0), work))
    }

    @Test
    fun plannedBecomesReadingEvenAtSameCount() {
        val u = TrackLogic.mangaUpdate(ch(1f), 1f, true)!!
        assertEquals(ListStatus.READING, TrackLogic.nextMangaEntry(u, Entry(ListStatus.PLANNING, 0, 0), work)!!.status)
    }

    @Test
    fun lastVolumeCompletes() {
        val u = TrackLogic.mangaUpdate(vol(14f), 1f, true)!!
        val e = TrackLogic.nextMangaEntry(u, Entry(ListStatus.READING, 50, 13), work)!!
        assertEquals(ListStatus.COMPLETED, e.status)
        assertEquals(14, e.volumes)
        assertEquals(50, e.chapters) // chapters left as they were
    }

    @Test
    fun ongoingSeriesWithoutTotalStaysReading() {
        val u = TrackLogic.mangaUpdate(ch(200f), 1f, true)!!
        val e = TrackLogic.nextMangaEntry(u, null, work.copy(chapters = null))!!
        assertEquals(ListStatus.READING, e.status)
        assertEquals(200, e.chapters)
    }

    @Test
    fun completedSeriesIsLeftAlone() {
        val u = TrackLogic.mangaUpdate(vol(2f), 1f, true)!!
        assertNull(TrackLogic.nextMangaEntry(u, Entry(ListStatus.COMPLETED, 0, 1), work))
    }

    @Test
    fun bookPages() {
        assertEquals(150, TrackLogic.bookUpdate(0.5f, false, 300)!!.pages)
        assertEquals(300, TrackLogic.bookUpdate(0.2f, true, 300)!!.pages)
        assertNull(TrackLogic.bookUpdate(0f, false, 300))
    }

    @Test
    fun onlyExactNamesAreLinked() {
        val works = listOf(
            Work(Service.ANILIST, 1, "A Bitter Fruit", altTitles = listOf("Blue Period Spin-off")),
            Work(Service.ANILIST, 2, "Blue Period", altTitles = listOf("ブルーピリオド")),
        )
        assertEquals(2L, TrackLogic.exactMatch("blue period", works)!!.id)
        assertNull(TrackLogic.exactMatch("Blue", works))
    }

    @Test
    fun sameTitleBooksPickedByAuthor() {
        val works = listOf(
            Work(Service.HARDCOVER, 1, "Dune", authors = listOf("Someone Else")),
            Work(Service.HARDCOVER, 2, "Dune", authors = listOf("Frank Herbert")),
        )
        assertEquals(2L, TrackLogic.exactMatch("Dune", works, "Frank Herbert")!!.id)
    }

    @Test
    fun parsesAniList() {
        val json = """{"data":{"Media":{"id":105228,"idMal":114745,"title":{"romaji":"Blue Period","english":"Blue Period","native":"ブルーピリオド"},
            "synonyms":[],"chapters":null,"volumes":null,"startDate":{"year":2017},
            "mediaListEntry":{"status":"CURRENT","progress":47,"progressVolumes":0}}}}"""
        val (w, e) = TrackLogic.parseAniEntry(json)!!
        assertEquals(114745L, w.malId)
        assertNull(w.chapters)
        assertEquals(Entry(ListStatus.READING, 47, 0), e)
    }

    @Test
    fun parsesMyAnimeList() {
        val json = """{"id":114745,"title":"Blue Period","alternative_titles":{"synonyms":[],"en":"Blue Period","ja":"ブルーピリオド"},
            "num_volumes":0,"num_chapters":0,"my_list_status":{"status":"reading","is_rereading":false,"num_volumes_read":3,"num_chapters_read":12}}"""
        val (w, e) = TrackLogic.parseMalManga(json)
        assertNull(w.volumes) // 0 = unknown on MyAnimeList
        assertEquals(Entry(ListStatus.READING, 12, 3), e)
    }

    @Test
    fun parsesHardcoverSearch() {
        val json = """{"data":{"search":{"results":{"hits":[{"document":{"id":"312460","title":"Dune","author_names":["Frank Herbert"],
            "pages":658,"release_year":1965,"alternative_titles":["Dune (Dune #1)"]}}]}}}}"""
        val w = TrackLogic.parseHardcoverSearch(json).single()
        assertEquals(312460L, w.id)
        assertEquals(658, w.pages)
        assertEquals(listOf("Frank Herbert"), w.authors)
    }
}
