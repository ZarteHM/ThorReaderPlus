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
        assertEquals(2L, TrackLogic.bestMatch("blue period", works)!!.id)
        assertNull(TrackLogic.bestMatch("Blue", works))
    }

    // AniList's real titles (Cardcaptor Sakura: Clear Card is id 87296).
    private val sakura = listOf(
        Work(Service.ANILIST, 1, "Cardcaptor Sakura", altTitles = listOf("Card Captor Sakura")),
        Work(Service.ANILIST, 87296, "Cardcaptor Sakura: Clear Card-hen",
            altTitles = listOf("Cardcaptor Sakura: Clear Card", "カードキャプターさくら クリアカード編")),
    )

    @Test
    fun punctuationSpacingAndArcWordsDontMatter() {
        assertEquals(87296L, TrackLogic.bestMatch("Cardcaptor Sakura - Clear Card Arc", sakura)!!.id)
        assertEquals(87296L, TrackLogic.bestMatch("Card Captor Sakura – Clear Card", sakura)!!.id)
        assertEquals(87296L, TrackLogic.bestMatch("cardcaptor sakura clear card hen", sakura)!!.id)
        assertEquals(1L, TrackLogic.bestMatch("Cardcaptor Sakura", sakura)!!.id) // not the sequel
    }

    @Test
    fun editionWordsAndAccentsDontMatter() {
        val works = listOf(Work(Service.ANILIST, 5, "Berserk"), Work(Service.ANILIST, 6, "Pokémon Adventures"))
        assertEquals(5L, TrackLogic.bestMatch("Berserk - Édition Deluxe", works)!!.id)
        assertEquals(5L, TrackLogic.bestMatch("Berserk (Kanzenban)", works)!!.id)
        assertEquals(6L, TrackLogic.bestMatch("Pokemon Adventures", works)!!.id)
    }

    @Test
    fun numbersMustBeTheSame() {
        val gits = listOf(
            Work(Service.ANILIST, 10, "Koukaku Kidoutai", altTitles = listOf("Ghost in the Shell")),
            Work(Service.ANILIST, 11, "Koukaku Kidoutai 1.5: Human-Error Processer", altTitles = listOf("Ghost in the Shell 1.5: Human-Error Processer")),
            Work(Service.ANILIST, 12, "Koukaku Kidoutai 2: Man-Machine Interface", altTitles = listOf("Ghost in the Shell 2: Man-Machine Interface")),
        )
        assertEquals(10L, TrackLogic.bestMatch("Ghost in the Shell", gits)!!.id)
        assertEquals(11L, TrackLogic.bestMatch("Ghost in the Shell 1.5 - Human Error Processer", gits)!!.id)
        assertEquals(12L, TrackLogic.bestMatch("Ghost in the Shell 2 - Man Machine Interface", gits)!!.id)
        assertNull(TrackLogic.bestMatch("Ghost in the Shell 3", gits)) // no such work: never the 2
    }

    @Test
    fun aTypoIsFoundButNotAGuess() {
        val works = listOf(Work(Service.ANILIST, 20, "Jigokuraku", altTitles = listOf("Hell's Paradise: Jigokuraku")))
        assertEquals(20L, TrackLogic.bestMatch("Hells Paradise: Jigokurako", works)!!.id) // one letter off
        assertNull(TrackLogic.bestMatch("Hell's Kitchen", works))
    }

    @Test
    fun twoCloseWorksAreLeftToTheUser() {
        val works = listOf(Work(Service.ANILIST, 30, "Sun-Ken Rock"), Work(Service.ANILIST, 31, "Sun-Ken Rack"))
        assertNull(TrackLogic.bestMatch("Sun Ken Ruck", works))
        assertEquals(30L, TrackLogic.bestMatch("Sun Ken Rock", works)!!.id) // the same words wins
    }

    @Test
    fun searchTermsGetShorter() {
        assertEquals(
            listOf("Cardcaptor Sakura - Clear Card Arc", "Cardcaptor Sakura - Clear Card", "Cardcaptor Sakura"),
            TrackLogic.searchTerms("Cardcaptor Sakura - Clear Card Arc"),
        )
        assertEquals(listOf("Berserk (Kanzenban)", "Berserk"), TrackLogic.searchTerms("Berserk (Kanzenban)"))
        assertEquals(listOf("Blue Period"), TrackLogic.searchTerms("Blue Period"))
        assertEquals(listOf("Kitchen Princess"), TrackLogic.searchTerms("Kitchen Princess")) // "hen" inside a word stays
        assertEquals(listOf("Saga"), TrackLogic.searchTerms("Saga")) // a title that is only a qualifier stays
    }

    @Test
    fun sameTitleBooksPickedByAuthor() {
        val works = listOf(
            Work(Service.HARDCOVER, 1, "Dune", authors = listOf("Someone Else")),
            Work(Service.HARDCOVER, 2, "Dune", authors = listOf("Frank Herbert")),
        )
        assertEquals(2L, TrackLogic.bestMatch("Dune", works, "Frank Herbert")!!.id)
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
