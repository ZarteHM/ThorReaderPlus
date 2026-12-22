package dev.thorreader.app

import dev.thorreader.app.engine.Opds
import dev.thorreader.app.opds.DigestAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T15 / T16: Calibre's series lines and its Digest sign-in. */
class CalibreTest {
    private fun entry(content: String) = Opds.parse(
        """<feed xmlns="http://www.w3.org/2005/Atom"><title>c</title><entry><title>Dune Messiah</title><id>1</id>
           <content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">$content</div></content></entry></feed>""".toByteArray(),
        "http://192.168.1.2:8080/opds",
    ).entries.single()

    @Test
    fun theSeriesLineIsRead() {
        val e = entry("TAGS: SF<br/>SERIES: Dune [2]<br/><p>Notes: see [3]</p>")
        assertEquals("Dune", e.series)
        assertEquals(2f, e.seriesNumber)
        // The server's language.
        assertEquals("Fondation", entry("SÉRIE : Fondation [1.5]<br/>").series)
    }

    @Test
    fun aDescriptionIsNotASeries() {
        assertNull(entry("TAGS: SF<br/><p>Winner: Hugo [1966]</p>").series)
    }

    @Test
    fun digestAnswersTheRfcExample() {
        val d = DigestAuth.of(
            "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", " +
                "nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"",
        )!!
        val header = d.header("Mufasa", "Circle Of Life", "/dir/index.html", cnonce = "0a4f113b")
        assertTrue(header, "response=\"6629fae49393a05397450978507c4ef1\"" in header)
        assertTrue("nc=00000001" in header)
        assertNull(DigestAuth.of("Basic realm=\"x\""))
    }
}
