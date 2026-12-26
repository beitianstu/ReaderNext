package com.watchreader.phone

import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ShelfPagesTest {
    private val books = List(20) { BookInfo("$it", "第 $it 本", "") }
    private val first = Page(books, "20", true)

    @Test fun openingAfterPreviewSharesOneRequestAndPreservesTheNextCursor() {
        val requests = mutableListOf<Pair<String, String>>()
        val pages = ShelfPages({ group, cursor -> requests.add(group to cursor); first }, { 0L })
        assertEquals(books.take(4), pages.preview("追更"))
        assertSame(first, pages.open("追更", ""))
        assertEquals(listOf("追更" to ""), requests)
        pages.open("追更", first.next)
        assertEquals("追更" to "20", requests.last())
    }

    @Test fun expiredAndInvalidatedPreviewsFetchFreshData() {
        var calls = 0
        var time = 0L
        val pages = ShelfPages({ _, _ -> calls++; first }, { time })
        pages.preview("A")
        time += 60_000
        pages.open("A", "")
        pages.preview("B")
        pages.clear()
        pages.open("B", "")
        assertEquals(4, calls)
    }
}
