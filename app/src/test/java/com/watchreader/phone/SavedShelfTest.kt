package com.watchreader.phone

import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import org.junit.Assert.*
import org.junit.Test

class SavedShelfTest {
    private val key = fanqieScopeKey("synthetic account A")
    private val book = CachedBook("1", "书名\t与\n换行", "作者", "https://cover.example/1")
    private val first = SavedShelf.DefaultGroup
    private val second = CachedGroup("cloud-group", "云端分组名", 25)

    @Test fun repeatedAndDuplicateAssignmentsAreIdempotent() {
        var shelf = SavedShelf.empty(key).assign(book, listOf(first, first))
        shelf = shelf.assign(book.copy(title = "更新书名"), listOf(first))
        assertEquals(setOf(first.id), shelf.memberships(book.id))
        assertEquals(1, shelf.snapshot.groupBooks.getValue(first.id).size)
        assertEquals("更新书名", shelf.books(first.id).single().title)
    }

    @Test fun movingAndRemovingOnlyAffectsTheSelectedBook() {
        val other = book.copy(id = "2")
        var shelf = SavedShelf.empty(key).assign(book, listOf(first, second)).assign(other, listOf(first))
        shelf = shelf.assign(book, listOf(second))
        assertEquals(listOf("2"), shelf.books(first.id).map { it.id })
        assertEquals(setOf(second.id), shelf.memberships(book.id))
        shelf = shelf.assign(book, emptyList())
        assertTrue(shelf.memberships(book.id).isEmpty())
        assertEquals(listOf(first.id), shelf.snapshot.groups.map { it.id })
    }

    @Test fun serializationPreservesGroupsMembershipsAndCoverAfterRestart() {
        val shelf = SavedShelf.empty(key).assign(book, listOf(first, second))
        val restored = SavedShelf(ShelfSnapshotCodec.decode(ShelfSnapshotCodec.encode(shelf.snapshot))!!)
        assertEquals(shelf, restored)
        assertEquals(setOf(first.id, second.id), restored.memberships(book.id))
        assertEquals(book.coverUrl, restored.snapshot.groupBooks.getValue(first.id).single().coverUrl)
    }

    @Test fun cloudMergesDoNotDuplicateBooksOrClaimExactCombinedCounts() {
        val shelf = SavedShelf.empty(key).assign(book, listOf(second))
        val cloudBook = BookInfo(book.id, "云端书名", "作者")
        assertSame(cloudBook, shelf.mergeBooks(second.id, listOf(cloudBook)).single())
        val cloudGroup = ShelfGroup(second.id, second.name, 25)
        assertEquals(-1, shelf.groups(listOf(cloudGroup)).single().count)
        // Refreshing/removing the cloud group still leaves its locally added books accessible.
        assertEquals(1, shelf.groups(emptyList()).single().count)
        assertEquals(book.id, shelf.books(second.id).single().id)
    }

    @Test fun accountsRemainIndependent() {
        val a = SavedShelf.empty(key).assign(book, listOf(first))
        val b = SavedShelf.empty(fanqieScopeKey("synthetic account B"))
        assertNotEquals(a.snapshot.scopeKey, b.snapshot.scopeKey)
        assertTrue(b.memberships(book.id).isEmpty())
        assertTrue(b.groups(emptyList()).isEmpty())
    }

    @Test fun previewFillsFourSlotsWithDistinctBooksInShelfOrder() {
        val stored = (1..10).map { book.copy(id = it.toString()) }
        val shelf = SavedShelf(SavedShelf.empty(key).snapshot.copy(groupBooks = mapOf(first.id to stored)))
        val cloud = listOf(BookInfo("5", "云端", ""), BookInfo("1", "云端", ""))
        assertEquals(listOf("5", "1", "2", "3"), shelf.preview(first.id, cloud).map { it.id })
    }
}
