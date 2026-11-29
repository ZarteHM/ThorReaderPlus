package dev.thorreader.app

import dev.thorreader.app.metadata.Genres
import org.junit.Assert.assertEquals
import org.junit.Test

/** French and English names of a genre are one genre ("Drame" = "Drama"). */
class GenreMergeTest {
    @Test
    fun frenchNamesBecomeTheListsNames() {
        assertEquals("Drama", Genres.canonical("Drame"))
        assertEquals("Comedy", Genres.canonical("Comédie"))
        assertEquals("Fantasy", Genres.canonical("Fantastique"))
        assertEquals("Supernatural", Genres.canonical("Surnaturel"))
        assertEquals("Historical", Genres.canonical("Historique"))
        assertEquals("Psychological", Genres.canonical("Psychologique"))
        assertEquals("Slice of Life", Genres.canonical("Tranche de vie"))
        assertEquals("Shoujo", Genres.canonical("Shôjo"))
        // Others stay as they are.
        assertEquals("Seinen", Genres.canonical("Seinen"))
        assertEquals("Japonais", Genres.canonical("Japonais"))
    }

    @Test
    fun storedGenresAreMerged() {
        assertEquals(listOf("Drama", "Fantasy", "Action"), Genres.of("Drama; Drame; Fantastique; Fantasy; Action"))
        // New imports get one name too.
        assertEquals(listOf("Drama", "Comedy"), Genres.normalize(listOf("Drame", "Comédie", "Drama"), trusted = true))
    }
}
