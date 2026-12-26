package com.watchreader.phone

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

class CacheEditionTest {
    @get:Rule val dir = TemporaryFolder()
    private val file get() = File(dir.root, "fanqie-777888999.txt")
    private fun block(i: Int) = "第" + i + "章\n\n" + "正文".repeat(100)
    private fun add(e: CacheEdition, i: Int) = e.add(i.toString(), i.toLong(), i, block(i).toByteArray())
    private fun encode(): PreparedZeppBook {
        LocalBookAssets.registerCache(file, "测试", "777888999")
        return ZeppBookTransfer.encodeBook(PhoneBook(file, "测试", "", file.length(), 0f))
    }

    @Test fun appendPreservesZeppIdAndOldBytesAndSkipsKnownFiles() {
        CacheEdition(file).use {
            add(it, 2); add(it, 1); it.commit()
        }
        val old = encode()
        val store = ZeppSentStore(dir.root)
        store.recordSent(old.book, old.toSentMeta())
        CacheEdition(file).use {
            assertTrue(it.imported("1"))
            assertTrue(it.hasChapter(2))
            it.add("other", 2, 2, byteArrayOf(7))
            add(it, 3)
            assertEquals(1, it.added())
            it.commit()
        }
        val updated = encode()
        assertEquals("fanqie-777888999", updated.bookId)
        assertEquals(old.bookId, updated.bookId)
        assertNotEquals(old.id, updated.id)
        assertArrayEquals(old.bytes, updated.bytes.copyOf(old.bytes.size))
        assertTrue(store.hasLocalUpdate(store.records().single(), updated.book))
        store.recordSent(updated.book, updated.toSentMeta())
        assertEquals(updated.id, store.records().single().transferId)
        val stamp = file.lastModified()
        CacheEdition(file).use {
            for (i in 1..3) if (!it.imported(i.toString())) fail("unchanged chapter reopened")
            assertEquals(0, it.added())
            it.commit()
        }
        assertEquals(stamp, file.lastModified())
        assertEquals(updated.id, encode().id)
    }

    @Test fun fillGapKeepsEvictedChaptersAndCanRetryDiscardedWork() {
        CacheEdition(file).use { add(it, 3); add(it, 1); it.commit() }
        val original = file.readBytes()
        CacheEdition(file).use { add(it, 2) }
        assertArrayEquals(original, file.readBytes())
        CacheEdition(file).use {
            assertFalse(it.imported("2"))
            add(it, 2)
            it.commit()
        }
        assertEquals((1..3).joinToString("\n\n") { block(it) }, file.readText())
        assertTrue(dir.root.listFiles()!!.none { it.name.endsWith(".part") })
    }

    @Test fun cancellationAndModifiedTextCannotReplaceOriginal() {
        CacheEdition(file).use { add(it, 1); it.commit() }
        CacheEdition(file).use {
            add(it, 2)
            Thread.currentThread().interrupt()
            try {
                assertThrows(CancellationException::class.java) { it.commit() }
            } finally { Thread.interrupted() }
        }
        assertEquals(block(1), file.readText())
        file.writeText(block(3))
        assertThrows(IOException::class.java) { CacheEdition(file) }
        assertEquals(block(3), file.readText())
    }

    @Test fun recoverInterruptedIndexPublication() {
        CacheEdition(file).use { add(it, 1); it.commit() }
        assertTrue(File(file.path + ".chapters").renameTo(File(file.path + ".chapters.next")))
        CacheEdition(file).use { assertEquals(1, it.count()); assertTrue(it.imported("1")) }
    }
}
