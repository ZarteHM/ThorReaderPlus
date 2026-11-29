package dev.thorreader.app

import dev.thorreader.app.metadata.OpenLibraryVolumes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Finding one manga volume on Open Library (fixtures: real answers, trimmed). */
class VolumeLookupTest {
    private val gits15 = """{"docs": [{"cover_i": 1983281, "first_publish_year": 2007, "isbn": ["1935429965"], "key": "/works/OL8992752W", "subtitle": "Human-Error Processer", "title": "Koukaku Kidoutai 1.5"}, {"cover_i": 13957289, "first_publish_year": 2019, "isbn": ["9788491736752"], "key": "/works/OL34999465W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 13957290, "first_publish_year": 2019, "isbn": ["9788491736752"], "key": "/works/OL34999466W", "title": "Ghost in the Shell 1.5"}, {"first_publish_year": 2007, "isbn": ["1845766911"], "key": "/works/OL37817395W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278110, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248651W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278109, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248652W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278111, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248653W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278112, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248654W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 8847663, "first_publish_year": 2017, "isbn": ["1632364220"], "key": "/works/OL20197837W", "title": "The Ghost in the Shell 1.5 Deluxe Edition"}, {"cover_i": 8792905, "first_publish_year": 2015, "isbn": ["9781626928541"], "key": "/works/OL20148705W", "title": "Pandora in the Crimson Shell"}]}"""
    private val gits1 = """{"docs": [{"cover_i": 901480, "first_publish_year": 1997, "isbn": ["9781852868895"], "key": "/works/OL8860062W", "title": "Ghost in the Shell (Ghost in the Shell 1)"}, {"cover_i": 1983281, "first_publish_year": 2007, "isbn": ["1935429965"], "key": "/works/OL8992752W", "subtitle": "Human-Error Processer", "title": "Koukaku Kidoutai 1.5"}, {"cover_i": 869285, "first_publish_year": 2004, "isbn": ["1593072287"], "key": "/works/OL8860064W", "title": "Ghost In The Shell Volume 1"}, {"cover_i": 8847670, "first_publish_year": 2017, "isbn": ["1632364212"], "key": "/works/OL20197843W", "title": "The Ghost in the Shell 1 Deluxe Edition"}, {"cover_i": 13957289, "first_publish_year": 2019, "isbn": ["9788491736752"], "key": "/works/OL34999465W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 13957290, "first_publish_year": 2019, "isbn": ["9788491736752"], "key": "/works/OL34999466W", "title": "Ghost in the Shell 1.5"}, {"first_publish_year": 2007, "isbn": ["1845766911"], "key": "/works/OL37817395W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278110, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248651W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278109, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248652W", "title": "Ghost in the Shell 1.5"}, {"cover_i": 14278111, "first_publish_year": 2006, "isbn": ["8467411880"], "key": "/works/OL35248653W", "title": "Ghost in the Shell 1.5"}]}"""
    private val chainsaw5 = """{"docs": [{"cover_i": 11177825, "first_publish_year": 2021, "isbn": ["1974719227"], "key": "/works/OL24539340W", "series_name": ["Chainsaw Man"], "series_position": ["5"], "title": "Chainsaw Man, Vol. 5"}, {"first_publish_year": 2021, "isbn": ["9798777238108"], "key": "/works/OL27156107W", "title": "Chainsaw Man Calendar 2022-2023 : Hepburn"}, {"first_publish_year": 2022, "isbn": ["9798807796349"], "key": "/works/OL28070877W", "title": "Sketch Book"}, {"cover_i": 6706516, "first_publish_year": 2009, "isbn": ["RUO"], "key": "/works/OL15682748W", "title": "ROHAN IDEA OF POLUTION."}]}"""

    @Test
    fun exactNumberOnly() {
        assertTrue(OpenLibraryVolumes.hasNumber("Ghost in the Shell 1.5", 1.5f))
        assertFalse(OpenLibraryVolumes.hasNumber("Ghost in the Shell 1.5", 1f))
        assertTrue(OpenLibraryVolumes.hasNumber("Ghost In The Shell Volume 1", 1f))
        assertTrue(OpenLibraryVolumes.hasNumber("Blue Period, Vol. 03", 3f))
        assertFalse(OpenLibraryVolumes.hasNumber("Chainsaw Man Calendar 2022-2023", 2f))
        assertFalse(OpenLibraryVolumes.hasNumber("One Piece 145", 45f))
    }

    @Test
    fun ghostInTheShell15() {
        val hit = OpenLibraryVolumes.pick(gits15, listOf("Ghost in the Shell"), 1.5f)!!
        assertEquals("Ghost in the Shell 1.5", hit.title)
        assertTrue(hit.coverUrl != null)
        // With its Japanese name too, the edition with the subtitle can be found.
        val jp = OpenLibraryVolumes.pick(gits15, listOf("Koukaku Kidoutai"), 1.5f)!!
        assertEquals("Human-Error Processer", jp.subtitle)
        assertEquals(2007, jp.year)
    }

    @Test
    fun volumeOneIsNotOnePointFive() {
        val hit = OpenLibraryVolumes.pick(gits1, listOf("Ghost in the Shell"), 1f)!!
        assertFalse(hit.title.contains("1.5"))
    }

    @Test
    fun chainsawManFiveNotTheCalendar() {
        val hit = OpenLibraryVolumes.pick(chainsaw5, listOf("Chainsaw Man"), 5f)!!
        assertEquals("Chainsaw Man, Vol. 5", hit.title)
        assertEquals(2021, hit.year)
        assertNull(OpenLibraryVolumes.pick(chainsaw5, listOf("Chainsaw Man"), 9f))
        assertNull(OpenLibraryVolumes.pick(chainsaw5, listOf("Blue Period"), 5f))
    }
}
