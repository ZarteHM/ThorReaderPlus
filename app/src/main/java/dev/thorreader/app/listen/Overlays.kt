package dev.thorreader.app.listen

import dev.thorreader.app.engine.resolveEpubPath
import dev.thorreader.app.io.SafeXml
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

/** One sentence (or word, or paragraph) read aloud: a piece of text and its piece of an audio file. */
data class Clip(
    /** Zip path of the chapter, and the id of the element in it (null: the whole chapter). */
    val chapter: String,
    val id: String?,
    /** Zip path of the audio file. */
    val audio: String,
    val beginMs: Long,
    /** -1: until the end of the file. */
    val endMs: Long,
) {
    /** What is saved as the place reached: it doesn't depend on the order of the clips. */
    val key: String get() = "$chapter#${id.orEmpty()}"
}

/** EPUB Media Overlays ("read-aloud" books): the package file and its SMIL files. Pure, unit-tested. */
object Overlays {
    /** The package file named by META-INF/container.xml. */
    fun packagePath(container: ByteArray): String? {
        var path: String? = null
        parse(container) { name, a -> if (name == "rootfile" && path == null) path = a.getValue("full-path") }
        return path
    }

    /**
     * Zip paths of the SMIL files of the chapters in reading order, each once. Empty: not a
     * read-aloud book.
     */
    fun smilPaths(opf: ByteArray, opfPath: String): List<String> {
        val hrefs = HashMap<String, String>()
        val overlayOf = HashMap<String, String>()
        val spine = ArrayList<String>()
        parse(opf) { name, a ->
            when (name) {
                "item" -> {
                    val id = a.getValue("id")
                    val href = a.getValue("href")
                    if (id != null && href != null) hrefs[id] = href
                    val overlay = a.getValue("media-overlay")
                    if (id != null && !overlay.isNullOrBlank()) overlayOf[id] = overlay.trim()
                }
                "itemref" -> a.getValue("idref")?.let { spine += it }
            }
        }
        val dir = opfPath.substringBeforeLast('/', "")
        return spine.mapNotNull { overlayOf[it]?.let(hrefs::get) }.distinct().map { resolveEpubPath(dir, it) }
    }

    /** Does the package list an audio file? (Some books only have texts to be spoken by the reading app.) */
    fun hasAudio(opf: ByteArray): Boolean {
        var found = false
        parse(opf) { name, a ->
            if (name == "item") {
                val type = a.getValue("media-type").orEmpty().trim().lowercase()
                if (type.startsWith("audio/") || type.startsWith("video/") || type == "application/ogg") found = true
            }
        }
        return found
    }

    /** The clips of one SMIL file, in order. A `par` without audio, or with a broken time, is left out. */
    fun clips(smil: ByteArray, smilPath: String): List<Clip> {
        val dir = smilPath.substringBeforeLast('/', "")
        val out = ArrayList<Clip>()
        var text: String? = null
        var audio: Triple<String, String?, String?>? = null
        parse(smil, end = { name ->
            val t = text
            val a = audio
            if (name == "par" && t != null && a != null) {
                val begin = if (a.second == null) 0L else SmilTime.parse(a.second)
                val end = if (a.third == null) -1L else SmilTime.parse(a.third)
                if (begin != null && end != null && (end < 0 || end > begin)) {
                    out += Clip(
                        resolveEpubPath(dir, t), decode(t.substringAfter('#', "")).ifEmpty { null }, resolveEpubPath(dir, a.first), begin, end,
                    )
                }
            }
        }) { name, a ->
            when (name) {
                "par" -> { text = null; audio = null }
                "text" -> text = a.getValue("src")
                "audio" -> a.getValue("src")?.let { audio = Triple(it, a.getValue("clipBegin"), a.getValue("clipEnd")) }
            }
        }
        return out
    }

    private fun decode(s: String) = runCatching { java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun parse(xml: ByteArray, end: (String) -> Unit = {}, start: (String, Attributes) -> Unit) {
        val handler = object : DefaultHandler() {
            private fun name(local: String?, q: String?) = (q?.ifEmpty { null } ?: local.orEmpty()).substringAfter(':')
            override fun startElement(uri: String?, localName: String?, qName: String?, a: Attributes) = start(name(localName, qName), a)
            override fun endElement(uri: String?, localName: String?, qName: String?) = end(name(localName, qName))
        }
        // The DOCTYPE is removed first: no external or expanding entities.
        SAXParserFactory.newInstance().newSAXParser().parse(ByteArrayInputStream(SafeXml.strip(xml)), handler)
    }
}
