package moe.antimony.hoshi.features.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookmeterLinkTest {
    @Test
    fun parsesBookUrlsAndBareIds() {
        val id = BookmeterLink.Parsed.Id("22933300")
        listOf(
            "https://bookmeter.com/books/22933300",
            "  http://www.bookmeter.com/books/22933300/  ",
            "bookmeter.com/books/22933300?utm=x",
            "HTTPS://BOOKMETER.COM/books/22933300#reviews",
            "22933300",
            "https://book meter.com/books/22933300",
        ).forEach { assertEquals(it, id, BookmeterLink.parse(it)) }
    }

    @Test
    fun blankInputClearsLink() {
        assertEquals(BookmeterLink.Parsed.Cleared, BookmeterLink.parse("   "))
    }

    @Test
    fun rejectsOtherInput() {
        listOf(
            "https://bookmeter.com/users/123",
            "https://example.com/books/22933300",
            "https://bookmeter.com.evil/books/1",
            "abc",
        ).forEach { assertEquals(it, BookmeterLink.Parsed.Invalid, BookmeterLink.parse(it)) }
    }

    @Test
    fun buildsBookUrl() {
        assertEquals("https://bookmeter.com/books/22933300", BookmeterLink.url("22933300"))
    }

    @Test
    fun parsesDeepLinkIds() {
        listOf(
            "hoshi://bookmeter/books/22933300",
            "hoshi://bookmeter/books/22933300/",
            "hoshi://bookmeter/books/22933300?from=x",
        ).forEach { assertEquals(it, "22933300", BookmeterLink.idFromDeepLink(it)) }
    }

    @Test
    fun rejectsOtherDeepLinks() {
        listOf(
            null,
            "hoshi://bookmeter/books/",
            "hoshi://bookmeter/books/abc",
            "hoshi://bookmeter/books/1/reviews",
            "hoshi://bookmeter/22933300",
            "hoshi://search?text=abc",
            "https://bookmeter.com/books/22933300",
            "content://hoshi/bookmeter/books/1",
        ).forEach { assertNull(it, BookmeterLink.idFromDeepLink(it)) }
    }

    @Test
    fun editTextShowsOnlyTheId() {
        assertEquals("22933300", BookmeterLink.editTextId("https://bookmeter.com/books/22933300"))
        assertEquals("22933300", BookmeterLink.editTextId(" 22933300 "))
        listOf("22933300", "", "https://bookmeter.com/bo", "abc").forEach {
            assertNull(it, BookmeterLink.editTextId(it))
        }
    }
}
