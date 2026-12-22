package dev.thorreader.app

import android.content.SharedPreferences
import dev.thorreader.app.data.Book
import dev.thorreader.app.ui.LibraryLogic
import org.junit.Assert.assertEquals
import org.junit.Test

/** Settings → General → Reading mode for new books: by type, first open only. */
class TypeModeTest {
    /** A bare in-memory SharedPreferences (plain JVM tests have no Android one). */
    internal class Prefs : SharedPreferences {
        val m = HashMap<String, Any?>()
        override fun getAll() = m
        override fun getString(k: String, d: String?) = m[k] as String? ?: d
        override fun getStringSet(k: String, d: MutableSet<String>?) = @Suppress("UNCHECKED_CAST") (m[k] as MutableSet<String>? ?: d)
        override fun getInt(k: String, d: Int) = m[k] as Int? ?: d
        override fun getLong(k: String, d: Long) = m[k] as Long? ?: d
        override fun getFloat(k: String, d: Float) = m[k] as Float? ?: d
        override fun getBoolean(k: String, d: Boolean) = m[k] as Boolean? ?: d
        override fun contains(k: String) = k in m
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(k: String, v: String?) = apply { m[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { m[k] = v }
            override fun putInt(k: String, v: Int) = apply { m[k] = v }
            override fun putLong(k: String, v: Long) = apply { m[k] = v }
            override fun putFloat(k: String, v: Float) = apply { m[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { m[k] = v }
            override fun remove(k: String) = apply { m.remove(k) }
            override fun clear() = apply { m.clear() }
            override fun commit() = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private val manga = Book(id = 1, uri = "u1", fileName = "A v01.cbz", format = "CBZ", sizeBytes = 1, title = "A", isManga = true, mode = "TOP")
    private val novel = Book(id = 2, uri = "u2", fileName = "B.epub", format = "EPUB", sizeBytes = 1, title = "B", mode = "TOP")

    @Test
    fun newBooksStartInTheirTypesMode() {
        val s = Settings(Prefs())
        s.updateLastBookMode(ReadingMode.TOP)
        // Nothing chosen: the last mode used.
        assertEquals(ReadingMode.TOP, s.modeFor(manga))
        s.updateTypeMode(LibraryLogic.MANGA, ReadingMode.BOOK_REVERSED)
        s.updateTypeMode(LibraryLogic.BOOKS, ReadingMode.BOOK)
        assertEquals(ReadingMode.BOOK_REVERSED, s.modeFor(manga))
        assertEquals(ReadingMode.BOOK, s.modeFor(novel))
        // Opened before, but its mode never changed by hand: it follows its type.
        assertEquals(ReadingMode.BOOK_REVERSED, s.modeFor(manga.copy(lastOpenedAt = 5L)))
        // Changed by hand while reading: it keeps its own.
        s.markModeChosen(manga.id)
        assertEquals(ReadingMode.TOP, s.modeFor(manga.copy(lastOpenedAt = 5L)))
        s.updateTypeMode(LibraryLogic.MANGA, ReadingMode.BOOK_REVERSED)
        assertEquals(ReadingMode.TOP, s.modeFor(manga))
        // Back to "Last used": the book's own mode.
        s.updateTypeMode(LibraryLogic.BOOKS, null)
        assertEquals(ReadingMode.TOP, s.modeFor(novel))
    }
}
