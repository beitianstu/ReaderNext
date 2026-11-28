package com.watchreader.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ZeppBookTransferTest {
    @Test
    fun buildChapterIndexMatchesPackedBinaryFormat() {
        val text = "引子前文\n第一章　起点\n正文内容\nChapter 2 Second\n更多正文\n尾声"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val hash = ZeppBookTransfer.fnv1a(bytes)
        val (indexBytes, indexHash) = ZeppBookTransfer.buildChapterIndex(bytes, hash)

        assertEquals(ZeppBookTransfer.fnv1a(indexBytes), indexHash)
        // Expected chapters: 引子前文 (at 0), 第一章　起点, Chapter 2 Second, 尾声
        assertEquals(16 + 4 * 4 + 4, indexBytes.size)
        val words = ByteBuffer.wrap(indexBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x524e4304, words.int)
        assertEquals(hash.toInt(), words.int)
        assertEquals(bytes.size, words.int)
        assertEquals(4, words.int)

        val titles = listOf("引子前文", "第一章　起点", "Chapter 2 Second", "尾声")
        var cursor = 0
        for (expectedTitle in titles) {
            val record = words.int
            val start = record ushr 9
            val body = start + (record and 511)
            assertTrue("start should advance monotonically", start >= cursor)
            cursor = body
            val extracted = String(bytes, start, body - start, Charsets.UTF_8).trim()
            assertEquals(expectedTitle, extracted)
        }
        assertEquals(0x524e4305, words.int)
    }

    @Test
    fun buildChapterIndexPrependsIntroAndHandlesNoHeadings() {
        val withPreamble = "开篇之前的一段话\n第一章 正文\n内容".toByteArray(Charsets.UTF_8)
        val (idx1, _) = ZeppBookTransfer.buildChapterIndex(withPreamble, ZeppBookTransfer.fnv1a(withPreamble))
        val buf1 = ByteBuffer.wrap(idx1).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x524e4304, buf1.int)
        buf1.int; buf1.int
        assertEquals(2, buf1.int)
        assertEquals(0, buf1.int) // { start: 0, body: 0 }

        val plain = "没有任何章节标题的纯文本".toByteArray(Charsets.UTF_8)
        val (idx2, _) = ZeppBookTransfer.buildChapterIndex(plain, ZeppBookTransfer.fnv1a(plain))
        val buf2 = ByteBuffer.wrap(idx2).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x524e4304, buf2.int)
        buf2.int; buf2.int
        assertEquals(1, buf2.int)
        assertEquals(0, buf2.int)
        assertEquals(0x524e4305, buf2.int)
    }

    @Test
    fun httpServerServesMetaChunksAndPrecomputedIndex() {
        val dir = Files.createTempDirectory("zepp-transfer-test").toFile()
        try {
            val file = File(dir, "测试小说.txt")
            val body = "第一章 开篇\n" + "正文内容。".repeat(400) + "\n第二章 终章\n完"
            file.writeText(body, Charsets.UTF_8)
            val book = PhoneBook(file = file, title = "测试小说", author = "", size = file.length(), percent = 0f)
            val finished = CountDownLatch(1)
            var succeeded = false
            val transfer = ZeppBookTransfer.prepare(book, onProgress = {}, onFinished = {
                succeeded = it
                finished.countDown()
            })
            val thread = Thread { transfer.run() }
            thread.start()
            try {
                val metaText = getText("${transfer.address}/meta")
                val id = extractString(metaText, "id")
                val size = extractInt(metaText, "size")
                val batchSize = extractInt(metaText, "batchSize")
                val indexSize = extractInt(metaText, "indexSize")
                val indexHash = extractLong(metaText, "indexHash")
                assertTrue(size > 1536)
                assertEquals(65536, batchSize)
                assertEquals(16 + 2 * 4 + 4, indexSize)

                val batchReply = getText("${transfer.address}/batch/$id/0")
                val receivedTxt = Base64.getDecoder().decode(extractString(batchReply, "b64"))
                assertEquals(size, receivedTxt.size)
                assertEquals(body, String(receivedTxt, Charsets.UTF_8))

                val indexBatchReply = getText("${transfer.address}/indexbatch/$id/0")
                val receivedIndex = Base64.getDecoder().decode(extractString(indexBatchReply, "b64"))
                assertEquals(indexSize, receivedIndex.size)
                assertEquals(indexHash, ZeppBookTransfer.fnv1a(receivedIndex))
                val (expectedIndex, _) = ZeppBookTransfer.buildChapterIndex(
                    receivedTxt,
                    ZeppBookTransfer.fnv1a(receivedTxt),
                )
                assertArrayEquals(expectedIndex, receivedIndex)

                val doneReply = getText("${transfer.address}/done/$id")
                assertTrue(doneReply.contains("\"ok\":true"))
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertTrue(succeeded)
            } finally {
                transfer.close()
                thread.join(2000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun httpServerSupportsIndexOnlyBackfillThenAlready() {
        val dir = Files.createTempDirectory("zepp-transfer-backfill").toFile()
        try {
            val file = File(dir, "旧书补目录.txt")
            file.writeText("第一章 补目录\n内容", Charsets.UTF_8)
            val book = PhoneBook(file = file, title = "旧书补目录", author = "", size = file.length(), percent = 0f)
            val finished = CountDownLatch(1)
            var succeeded = false
            val transfer = ZeppBookTransfer.prepare(book, onProgress = {}, onFinished = {
                succeeded = it
                finished.countDown()
            })
            val thread = Thread { transfer.run() }
            thread.start()
            try {
                val metaText = getText("${transfer.address}/meta")
                val id = extractString(metaText, "id")
                val indexReply = getText("${transfer.address}/index2/$id/0")
                assertTrue(indexReply.contains("\"hex\""))
                val alreadyReply = getText("${transfer.address}/already/$id")
                assertTrue(alreadyReply.contains("\"ok\":true"))
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertTrue(succeeded)
            } finally {
                transfer.close()
                thread.join(2000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bookIdFollowsSourcePriorityAndSurvivesAppend() {
        val dir = Files.createTempDirectory("zepp-id").toFile()
        try {
            val file = File(dir, "Novel_123456.txt").apply { writeText("one") }
            fun resolve() = LocalBookAssets.resolveBookId(file, "Novel", "Author")
            assertEquals("fanqie-123456", resolve())
            File(dir, file.name + ".fanqie.json").writeText("""{"book":{"id":987654}}""")
            assertEquals("fanqie-987654", resolve())
            File(dir, file.name + ".reader.json").writeText(
                """{"schema":1,"title":"Novel","author":"Author","bookId":"existing:1"}""")
            assertEquals("existing:1", resolve())

            val local = File(dir, "local.txt").apply { writeText("one") }
            val id = LocalBookAssets.resolveBookId(local, "Novel", "Author")
            assertTrue(id.matches(Regex("local-[0-9a-f]{16}")))
            assertEquals(LocalBookAssets.Info("Novel", "Author", id), LocalBookAssets.info(local))
            local.appendText("two")
            assertEquals(id, LocalBookAssets.resolveBookId(local, "Novel", "Author"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun matchingPrefixServesOnlyAppendedChapterAcrossBatchBoundary() {
        val dir = Files.createTempDirectory("zepp-delta").toFile()
        try {
            val prefix = "第一章\n旧正文".toByteArray()
            val delta = ("\n第二章\n" + "新正文".repeat(8000)).toByteArray()
            val file = File(dir, "Novel_123456.txt").apply { writeBytes(prefix + delta) }
            val transfer = ZeppBookTransfer.prepare(PhoneBook(file, "Novel", "", file.length(), 0f), {}, {})
            val thread = Thread { transfer.run() }.apply { start() }
            try {
                val meta = getText("${transfer.address}/meta")
                assertEquals("fanqie-123456", extractString(meta, "bookId"))
                val id = extractString(meta, "id")
                val hash = ZeppBookTransfer.fnv1a(prefix)
                val probe = "${transfer.address}/prefix/$id/${prefix.size}"
                assertEquals("""{"match":false}""", getText("$probe/${hash xor 1L}"))
                getText("${transfer.address}/batch/$id/${prefix.size}", 404)
                assertEquals("""{"match":true,"offset":${prefix.size}}""", getText("$probe/$hash"))
                getText("${transfer.address}/batch/$id/0", 404)
                val received = java.io.ByteArrayOutputStream()
                while (received.size() < delta.size) {
                    val offset = prefix.size + received.size()
                    val part = getText("${transfer.address}/batch/$id/$offset")
                    assertEquals(offset, extractInt(part, "offset"))
                    val bytes = Base64.getDecoder().decode(extractString(part, "b64"))
                    assertTrue(bytes.isNotEmpty())
                    received.write(bytes)
                }
                assertArrayEquals(delta, received.toByteArray())
                assertEquals("""{"ok":true}""", getText("${transfer.address}/done/$id"))
            } finally {
                transfer.close()
                thread.join(2000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun getText(url: String, status: Int = 200): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 2000
        connection.readTimeout = 2000
        try {
            assertEquals(status, connection.responseCode)
            val body = if (status == 200) connection.inputStream else connection.errorStream
            return body.bufferedReader(Charsets.UTF_8).readText()
        } finally {
            connection.disconnect()
        }
    }

    private fun extractString(json: String, key: String): String =
        Regex("\"$key\":\"([^\"]+)\"").find(json)?.groupValues?.get(1)
            ?: error("Missing string key $key in $json")

    private fun extractInt(json: String, key: String): Int =
        Regex("\"$key\":(\\d+)").find(json)?.groupValues?.get(1)?.toInt()
            ?: error("Missing int key $key in $json")

    private fun extractLong(json: String, key: String): Long =
        Regex("\"$key\":(\\d+)").find(json)?.groupValues?.get(1)?.toLong()
            ?: error("Missing long key $key in $json")

    private fun decodeHex(hex: String): ByteArray = ByteArray(hex.length / 2) { i ->
        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
