package com.watchreader.phone

import java.io.File

internal data class ZeppSentMeta(
    val bookId: String, val size: Int, val hash: Long, val chapterCount: Int,
    val sourceSize: Long, val sourceModified: Long, val transferId: String,
)

internal data class ZeppWatchBook(val bookId: String, val title: String, val size: Long, val transferId: String)

internal data class ZeppSentBook(
    val bookId: String, val title: String, val filePath: String = "",
    val size: Long = 0, val hash: Long = 0, val chapterCount: Int = 0, val lastSentAt: Long = 0,
    val onWatch: Boolean = true, val pendingWatchDelete: Boolean = false,
    val sourceSize: Long = -1, val sourceModified: Long = 0,
    val transferId: String = "", val watchTransferId: String = "",
) {
    internal fun json() = mapOf("bookId" to bookId, "title" to title, "filePath" to filePath,
        "size" to size, "hash" to hash, "chapterCount" to chapterCount, "lastSentAt" to lastSentAt,
        "onWatch" to onWatch, "pendingWatchDelete" to pendingWatchDelete, "sourceSize" to sourceSize,
        "sourceModified" to sourceModified, "transferId" to transferId, "watchTransferId" to watchTransferId)

    companion object {
        fun read(row: Map<*, *>): ZeppSentBook {
            fun number(key: String, fallback: Long = 0) = row[key] as? Long ?: fallback
            fun string(key: String) = row[key] as? String ?: ""
            return ZeppSentBook(row["bookId"] as String, row["title"] as String, string("filePath"),
                number("size"), number("hash"), number("chapterCount").toInt(), number("lastSentAt"),
                row["onWatch"] == true, row["pendingWatchDelete"] == true, number("sourceSize", -1),
                number("sourceModified"), string("transferId"), string("watchTransferId"))
        }
    }
}

internal class ZeppSentStore(filesDir: File) {
    private val file = File(filesDir, "zepp_sent_books.json")
    fun records(): List<ZeppSentBook> = synchronized(lock) {
        if (!file.exists()) return@synchronized emptyList()
        (ZeppJson.objectOf(file.readText())["books"] as List<*>).map { ZeppSentBook.read(it as Map<*, *>) }
            .sortedWith(compareByDescending<ZeppSentBook> { it.lastSentAt }.thenByDescending { it.onWatch }.thenBy { it.title })
    }

    private fun <T> change(block: (MutableMap<String, ZeppSentBook>) -> T): T = synchronized(lock) {
        val original = records().associateBy { it.bookId }
        val next = original.toMutableMap()
        val result = block(next)
        if (original != next) file.writeZeppJson(ZeppJson.encode(mapOf("books" to next.values.map { it.json() })))
        result
    }

    fun recordSent(book: PhoneBook, meta: ZeppSentMeta) = change { rows ->
        rows[meta.bookId] = ZeppSentBook(meta.bookId, book.title, book.file.absolutePath, meta.size.toLong(),
            meta.hash, meta.chapterCount, System.currentTimeMillis(), sourceSize = meta.sourceSize,
            sourceModified = meta.sourceModified, transferId = meta.transferId, watchTransferId = meta.transferId)
    }

    fun hasLocalUpdate(record: ZeppSentBook, localBooks: List<PhoneBook>): Boolean {
        val book = localBooks.firstOrNull { it.file.absolutePath == record.filePath } ?: return false
        return hasLocalUpdate(record, book)
    }

    fun hasLocalUpdate(record: ZeppSentBook, book: PhoneBook): Boolean = book.file.isFile &&
        (book.file.length() != record.sourceSize || book.file.lastModified() != record.sourceModified ||
            record.onWatch && record.watchTransferId.isNotEmpty() && record.transferId != record.watchTransferId)

    fun markWatchDelete(bookId: String) = change { rows ->
        rows[bookId]?.takeIf { it.onWatch }?.let { rows[bookId] = it.copy(pendingWatchDelete = true) }
    }
    fun cancelWatchDelete(bookId: String) = change { rows ->
        rows[bookId]?.let { rows[bookId] = it.copy(pendingWatchDelete = false) }
    }
    fun removeRecord(bookId: String) = change { it.remove(bookId) }

    fun reconcileWatchBooks(watchBooks: List<ZeppWatchBook>): List<String> = change { rows ->
        val present = watchBooks.mapTo(HashSet()) { it.bookId }
        rows.replaceAll { id, row ->
            if (id in present) row else row.copy(onWatch = false, pendingWatchDelete = false, watchTransferId = "")
        }
        for (book in watchBooks) {
            val record = rows[book.bookId] ?: ZeppSentBook(book.bookId, book.title, size = book.size)
            rows[book.bookId] = record.copy(onWatch = true, watchTransferId = book.transferId)
        }
        rows.values.filter { it.pendingWatchDelete }.map { it.bookId }
    }

    private companion object { val lock = Any() }
}
