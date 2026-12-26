package dev.thorreader.app

import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** The texts of a res/values folder, as Android reads them: for the unit tests, which have no resources. */
class ResFile(folder: File) {
    val strings = LinkedHashMap<String, String>()
    val plurals = LinkedHashMap<String, Map<String, String>>()

    /** Names of those that are the same in every language. */
    val fixed = HashSet<String>()

    /** Names given twice, in one file or two. */
    val twice = ArrayList<String>()

    init {
        val files = folder.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }
        for (f in files) {
            val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement
            for (e in root.elements()) {
                val name = e.getAttribute("name")
                if (e.getAttribute("translatable") == "false") fixed += name
                val old: Any? = if (e.tagName == "plurals") plurals.put(name, e.elements().associate { it.getAttribute("quantity") to unescaped(it.textContent) })
                else strings.put(name, unescaped(e.textContent))
                if (old != null) twice += name
            }
        }
    }

    private fun Element.elements() = (0 until childNodes.length).map { childNodes.item(it) }.filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }

    companion object {
        val FOLDER: File = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

        /** As aapt does: spaces in one, then \n, \', \" and \\. */
        fun unescaped(raw: String): String {
            val s = raw.trim().replace(Regex("\\s+"), " ")
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                if (s[i] != '\\' || i == s.lastIndex) { out.append(s[i++]); continue }
                when (val c = s[i + 1]) {
                    'n' -> out.append('\n')
                    'u' -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 4 }
                    else -> out.append(c)
                }
                i += 2
            }
            return out.toString()
        }
    }
}

/** The app in English, on a console with a 24-hour clock. */
object EnglishWords : Words {
    private val res = ResFile(File(ResFile.FOLDER, "values"))
    private val strings = names(R.string::class.java)
    private val plurals = names(R.plurals::class.java)
    private fun names(c: Class<*>) = c.fields.associate { it.getInt(null) to it.name }

    override val locale: Locale = Locale.UK
    override val hours24 = true
    override fun text(id: Int): String = res.strings.getValue(strings.getValue(id))
    override fun count(id: Int, n: Int): String = res.plurals.getValue(plurals.getValue(id)).let { if (n == 1) it.getValue("one") else it.getValue("other") }
    override fun datePattern(skeleton: String): String = when (skeleton) {
        "Hm" -> "HH:mm"
        "MMMd" -> "d MMM"
        "yMMMd" -> "d MMM yyyy"
        "yMMMdHm" -> "d MMM yyyy, HH:mm"
        else -> skeleton
    }
}

/** What this says in English. */
val UiText.en: String get() = read(EnglishWords)

/** The English text of a resource. */
fun en(id: Int): String = EnglishWords.text(id)

// (Imported by name next to JUnit's own, whose assertEquals would take these too, and never find them equal.)

fun assertEquals(expected: String?, actual: UiText?) = org.junit.Assert.assertEquals(expected, actual?.en)

/** [actual]: the id of a text. */
fun assertEquals(expected: String, actual: Int) = org.junit.Assert.assertEquals(expected, en(actual))

/** [said] with each text in it in English, to compare a whole list. */
fun enOf(vararg said: Any?): List<Any?> = said.map { if (it is UiText) it.en else it }
