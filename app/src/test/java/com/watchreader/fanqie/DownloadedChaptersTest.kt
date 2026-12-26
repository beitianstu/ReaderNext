package com.watchreader.fanqie

import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ChapterInfo
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.io.RandomAccessFile

class DownloadedChaptersTest {
    @get:Rule val tmp = TemporaryFolder()
    private val book = BookInfo("1234567", "同名", "作者")
    private fun chapter(i: Int) = ChapterInfo(i.toString(), "标题", "v1")
    private fun body(i: Int) = "　　合成段落 $i\n　　第二段\n"
    private val saved = listOf(chapter(1), chapter(3))

    @Test fun onlyNewIdsRequireRequestsAndIdenticalEditionsAreNoOps() {
        val file = tmp.newFile()
        val same = DownloadedChapters(file, book, saved, saved)
        assertEquals(saved.size, same.prefix)
        val latest = listOf(ChapterInfo("1", "标题改动", "v2"), chapter(3), chapter(4))
        val append = DownloadedChapters(file, book, saved, latest)
        assertTrue(append.appendOnly())
        assertEquals(2, append.prefix)
        assertEquals("v1", append.retained(latest[0]).version)
        assertEquals(listOf("4"), latest.filterNot { append.contains(it.id) }.map { it.id })
    }

    @Test fun aGapOrReorderReusesTheCorrectByteRangesById() {
        val file = tmp.newFile()
        file.writeText("同名\n作者\n标题\n\n" + body(1) + "\n标题\n\n" + body(3))
        val latest = listOf(chapter(3), chapter(2), chapter(1))
        val plan = DownloadedChapters(file, book, saved, latest)
        assertFalse(plan.appendOnly())
        val result = tmp.newFile()
        val needed = mutableListOf<String>()
        RandomAccessFile(file, "r").use { input ->
            RandomAccessFile(result, "rw").use { output ->
                for (c in latest) {
                    if (plan.contains(c.id)) plan.copyBody(input, output, c.id, ByteArray(5))
                    else needed.add(c.id)
                }
            }
        }
        assertEquals(listOf("2"), needed)
        assertEquals(body(3) + body(1), result.readText())
    }

    @Test fun rejectIncompleteOrDuplicateDirectoryAndBrokenSource() {
        val file = tmp.newFile()
        assertThrows(IOException::class.java) { DownloadedChapters(file, book, saved, listOf(chapter(1))) }
        assertThrows(IOException::class.java) { DownloadedChapters(file, book, saved, saved + chapter(1)) }
        assertThrows(IOException::class.java) { DownloadedChapters(file, book, saved, saved.reversed()) }
    }
}
