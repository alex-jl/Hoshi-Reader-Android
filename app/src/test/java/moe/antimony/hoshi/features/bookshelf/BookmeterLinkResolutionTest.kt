package moe.antimony.hoshi.features.bookshelf

import java.io.File
import moe.antimony.hoshi.epub.BookEntry
import moe.antimony.hoshi.epub.BookMetadata
import org.junit.Assert.assertEquals
import org.junit.Test

class BookmeterLinkResolutionTest {
    private fun book(id: String, bookmeterId: String? = null) =
        BookEntry(File(id), BookMetadata(id = id, lastAccess = 0.0, bookmeterId = bookmeterId))

    @Test
    fun opensFirstLinkedBookInRecentOrder() {
        val entries = listOf(book("a"), book("recent", "42"), book("older", "42"))
        assertEquals(BookmeterLinkResolution.Open("recent"), resolveBookmeterLink("42", entries))
    }

    @Test
    fun offersOnlyUnlinkedBooksForUnknownId() {
        val unlinked = book("b")
        val entries = listOf(book("a", "7"), unlinked)
        assertEquals(
            BookmeterLinkResolution.Unlinked("42", listOf(unlinked)),
            resolveBookmeterLink("42", entries),
        )
    }

    @Test
    fun noCandidatesWhenEveryBookIsLinked() {
        assertEquals(
            BookmeterLinkResolution.Unlinked("42", emptyList()),
            resolveBookmeterLink("42", listOf(book("a", "7"))),
        )
    }
}
