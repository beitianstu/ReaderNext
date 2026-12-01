package com.watchreader.phone

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZeppQrAndManageTest {

    @Test
    fun qrDecoderRoundTripsMatrixRotatedAndCameraLumaFrame() {
        val payload = "RN:45821:A1B2C3D4E5F"
        val matrix = ZeppQrDecoder.encodeQrV1M(payload)
        assertEquals(payload, ZeppQrDecoder.decodeMatrix(matrix))

        // Corrupt 3 data modules (well within V1-M 5-codeword RS tolerance)
        val noisy = Array(21) { r -> matrix[r].clone() }
        noisy[10][10] = !noisy[10][10]
        noisy[11][12] = !noisy[11][12]
        noisy[12][14] = !noisy[12][14]
        assertEquals(payload, ZeppQrDecoder.decodeMatrix(noisy))

        // Render synthetic 320x320 camera grayscale Y-plane with quiet zone and dark bezel
        val width = 320
        val height = 320
        val scale = 8
        val qrPx = 21 * scale
        val ox = (width - qrPx) / 2
        val oy = (height - qrPx) / 2
        val luma = ByteArray(width * height) { 30.toByte() } // dark watch bezel
        // White quiet zone background
        for (y in (oy - 24) until (oy + qrPx + 24)) {
            for (x in (ox - 24) until (ox + qrPx + 24)) {
                luma[y * width + x] = 240.toByte()
            }
        }
        // Dark QR modules
        for (r in 0 until 21) {
            for (c in 0 until 21) {
                if (!matrix[r][c]) continue
                for (dy in 0 until scale) {
                    for (dx in 0 until scale) {
                        luma[(oy + r * scale + dy) * width + (ox + c * scale + dx)] = 15.toByte()
                    }
                }
            }
        }
        val decoded = ZeppQrDecoder.decodeLuma(luma, width, height)
        assertEquals(payload, decoded)
        val parsed = parsePairInput(decoded!!)
        assertNotNull(parsed)
        assertEquals(45821, parsed!!.port)
        assertEquals("A1B2C3D4E5F", parsed.key)
    }

    @Test
    fun pairStoreAndParsePairInputHandleAllFormats() {
        val dir = Files.createTempDirectory("zepp-pair-test").toFile()
        try {
            val store = ZeppPairStore(dir)
            val initial = store.current()
            assertEquals(initial, store.current())
            assertFalse(initial.pairedByQr)

            val fromQr = parsePairInput("RN:45821:1A2B3C4D5E6")
            assertEquals(ZeppPair(45821, "1A2B3C4D5E6"), fromQr)
            assertEquals(ZeppPair(45821, "1A2B3C4D5E6"), parsePairInput("45821-1A2B3C4D5E6"))
            assertEquals(
                ZeppPair(45821, "1A2B3C4D5E6"),
                parsePairInput("http://192.168.3.12:45821/rn-zepp/1A2B3C4D5E6"),
            )
            assertNull(parsePairInput("invalid-code"))

            val saved = fromQr!!.copy(pairedByQr = true)
            store.save(saved)
            assertEquals(saved, ZeppPairStore(dir).current())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sentStoreTracksUpdatesAndReconcilesWatchDeletions() {
        val dir = Files.createTempDirectory("zepp-sent-test").toFile()
        try {
            val txt = File(dir, "book.txt").apply { writeText("第一章 开始\n正文内容。") }
            val book = PhoneBook(file = txt, title = "测试小说", author = "作者", size = txt.length(), percent = 0f)
            val store = ZeppSentStore(dir)
            val prepared = ZeppBookTransfer.encodeBook(book)
            store.recordSent(book, prepared.toSentMeta())

            val rec = store.records().single()
            assertEquals("测试小说", rec.title)
            assertTrue(rec.onWatch)
            assertFalse(store.hasLocalUpdate(rec, listOf(book)))

            // Appending new chapter marks local update available
            txt.appendText("\n第二章 续篇\n更多正文。")
            assertTrue(store.hasLocalUpdate(rec, listOf(book)))

            // Mark for watch deletion -> returned by reconcileWatchBooks
            store.markWatchDelete(rec.bookId)
            val deletes = store.reconcileWatchBooks(
                listOf(
                    ZeppWatchBook(rec.bookId, rec.title, rec.size, rec.transferId),
                    ZeppWatchBook("watch-only-1", "手表已有书", 2048, "tid-2"),
                )
            )
            assertEquals(listOf(rec.bookId), deletes)
            assertEquals(2, store.records().size)

            // Next sync after watch deleted it clears onWatch & pendingWatchDelete
            val afterDelete = store.reconcileWatchBooks(
                listOf(ZeppWatchBook("watch-only-1", "手表已有书", 2048, "tid-2"))
            )
            assertTrue(afterDelete.isEmpty())
            val updatedRec = store.records().first { it.bookId == rec.bookId }
            assertFalse(updatedRec.onWatch)
            assertFalse(updatedRec.pendingWatchDelete)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionServerSupportsWatchBooksSyncAndHotBookSwitch() {
        val dir = Files.createTempDirectory("zepp-session-test").toFile()
        try {
            val txt = File(dir, "novel.txt").apply { writeText("第一章 初遇\n你好手表。") }
            val book = PhoneBook(file = txt, title = "会话测试", author = "", size = txt.length(), percent = 0f)
            val sentStore = ZeppSentStore(dir)
            val pair = ZeppPair(45891, "AABBCCDDEEF", pairedByQr = true)
            val syncedLatch = CountDownLatch(1)
            val session = ZeppBookTransfer.startSession(
                pair = pair,
                wifiHost = null,
                onWatchBooksSync = { watchBooks ->
                    syncedLatch.countDown()
                    sentStore.reconcileWatchBooks(watchBooks)
                },
                onProgress = {},
                onBookTransferred = {},
            )
            val thread = Thread { session.run() }.apply { start() }
            try {
                // 1. Idle /meta returns idle=true
                val metaIdle = httpGet("${session.loopbackUrl}/meta")
                assertTrue(metaIdle.contains("\"idle\":true"))

                // 2. POST /watch-books syncs books and reports hasBook=false
                val syncResp = httpPost(
                    "${session.loopbackUrl}/watch-books",
                    """{"books":[{"bookId":"b1","title":"旧书","size":100,"transferId":"t1"}]}""",
                )
                assertTrue(syncedLatch.await(3, TimeUnit.SECONDS))
                assertTrue(syncResp.contains("\"ok\":true"))
                assertTrue(syncResp.contains("\"hasBook\":false"))
                assertEquals(1, sentStore.records().size)

                // 3. Hot-switch a book without restarting server
                session.setBook(ZeppBookTransfer.encodeBook(book))
                val metaLive = httpGet("${session.loopbackUrl}/meta")
                assertTrue(metaLive.contains("会话测试"))
            } finally {
                session.close()
                thread.join(3000)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun httpPost(url: String, body: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 3000
        conn.readTimeout = 3000
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}
