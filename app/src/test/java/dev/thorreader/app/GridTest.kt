package dev.thorreader.app

import dev.thorreader.app.ui.LibraryFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Library grid view: column count and the shared filling grid. */
class GridTest {
    @Test
    fun onlineHasTheLibrarysColumns() {
        val shelf = src("OnlineShelf.kt")
        assertTrue("the shared grid", "FillGrid(" in shelf)
        assertTrue("its columns", "frame.columns" in shelf && "gridColumns" !in shelf)
        // Top screen 1920 px at density 2.30625 = 832 dp.
        assertEquals(7, LibraryFrame(832f, 468f).columns)
        assertTrue(LibraryFrame(300f, 500f).columns >= 3)
    }

    private fun src(n: String): String {
        val rel = "src/main/java/dev/thorreader/app/ui/"
        return listOf(File(rel + n), File("app/$rel$n")).first { it.exists() }.readText().replace("\r", "")
    }

    @Test
    fun bothBookViewsFillTheSpace() {
        val bookList = src("Library.kt").substringAfter("private fun BookList(").substringBefore("\n}\n")
        assertTrue("list view", "FillList(" in bookList)
        assertTrue("grid view", "BookGrid(" in bookList)
        assertTrue("the grid is the shared FillGrid", "FillGrid(" in src("LibraryGrid.kt"))
    }
}
