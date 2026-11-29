package com.watchreader.phone

import com.watchreader.fanqie.ProgressSync
import com.watchreader.fanqie.ReaderPlugin.ReadingProgress
import org.junit.Assert.*
import org.junit.Test

class ProgressSyncExitTest {
    private val book = "42"

    private fun position(time: Long, offset: Int = 0) =
        ReadingProgress(book, "7", 0, 0, offset, offset, time, 0.0, 0.0, "1", true)

    private class Store(var row: ReadingProgress? = null) : ProgressSync.Store {
        override fun get(book: String) = row?.takeIf { it.bookId == book }
        override fun put(progress: ReadingProgress) { row = progress }
        override fun pending() = listOfNotNull(row?.takeIf { it.dirty }?.bookId)

        override fun replace(expected: ReadingProgress?, next: ReadingProgress): Boolean {
            if (expected == null && row != null) return false
            if (expected != null && !expected.same(row)) return false
            put(next)
            return true
        }
    }

    private class Client(var remote: ReadingProgress? = null) : ProgressSync.Client {
        var reads = 0
        val uploads = mutableListOf<ReadingProgress>()
        var duringUpload: () -> Unit = {}

        override fun read(book: String): ReadingProgress? {
            reads++
            return remote
        }

        override fun upload(progress: ReadingProgress) {
            uploads.add(progress)
            duringUpload()
            remote = progress.clean()
        }
    }

    @Test
    fun absentOrCleanProgressMakesNoNetworkRequests() {
        val store = Store()
        val client = Client()
        val sync = ProgressSync(client, store)
        assertEquals(ProgressSync.Result.NONE, sync.flush(book))
        store.put(position(10).clean())
        assertEquals(ProgressSync.Result.NONE, sync.flush(book))
        assertEquals(0, client.reads)
        assertTrue(client.uploads.isEmpty())
    }

    @Test
    fun exitFlushUploadsDirtyProgressOnlyOnce() {
        val local = position(20, 12)
        val store = Store(local)
        val client = Client(position(10).clean())
        val sync = ProgressSync(client, store)
        assertEquals(ProgressSync.Result.SENT, sync.flush(book))
        assertTrue(local.same(store.row))
        assertFalse(store.row!!.dirty)
        assertEquals(ProgressSync.Result.NONE, sync.flush(book))
        assertEquals(listOf(local), client.uploads)
        assertEquals(1, client.reads)
    }

    @Test
    fun newerRemoteWinsEvenWhenItsOffsetIsEarlier() {
        val remote = position(30, 2).clean()
        val client = Client(remote)
        val store = Store(position(20, 100))
        assertEquals(ProgressSync.Result.REMOTE_NEWER, ProgressSync(client, store).flush(book))
        assertTrue(remote.same(store.row))
        assertFalse(store.row!!.dirty)
        assertSame(remote, client.remote)
        assertTrue(client.uploads.isEmpty())
    }

    @Test
    fun pageTurnDuringUploadLeavesNewPositionDirty() {
        val old = position(10, 2)
        val newer = position(20, 12)
        val store = Store(old)
        val client = Client().apply { duringUpload = { store.put(newer) } }
        assertEquals(ProgressSync.Result.DEFERRED, ProgressSync(client, store).flush(book))
        assertEquals(listOf(old), client.uploads)
        assertSame(newer, store.row)
        assertTrue(store.row!!.dirty)
    }
}
