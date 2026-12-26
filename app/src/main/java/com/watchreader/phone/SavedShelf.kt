package com.watchreader.phone

import android.content.Context
import android.util.AtomicFile
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import java.io.File
import java.io.IOException

/** Durable user additions, separate from the evictable cloud snapshot. No account identifiers or credentials. */
internal data class SavedShelf(val snapshot: ShelfSnapshot) {
    private val membershipsByBook: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        snapshot.groupBooks.forEach { (groupId, books) ->
            books.forEach { book -> getOrPut(book.id) { linkedSetOf() }.add(groupId) }
        }
    }
    fun memberships(bookId: String): Set<String> = membershipsByBook[bookId].orEmpty()

    fun books(groupId: String): List<BookInfo> = snapshot.groupBooks[groupId].orEmpty().map {
        BookInfo(it.id, it.title, it.author)
    }

    fun mergeBooks(groupId: String, cloud: List<BookInfo>): List<BookInfo> =
        ShelfMerge.appendBooks(cloud, books(groupId))

    fun preview(groupId: String, cloud: List<BookInfo>): List<BookInfo> {
        val local = snapshot.groupBooks[groupId].orEmpty().asSequence().map { BookInfo(it.id, it.title, it.author) }
        return (cloud.asSequence() + local).distinctBy { it.id }.take(4).toList()
    }

    fun groups(cloud: List<ShelfGroup>): List<ShelfGroup> {
        val visible = cloud.filter { it.id.isNotBlank() }
        val ids = visible.map { it.id }.toSet()
        return visible.map { group ->
            // Cloud counts exclude local additions. Do not invent a combined count before all pages arrive.
            if (snapshot.groupBooks[group.id].isNullOrEmpty()) group else ShelfGroup(group.id, group.name, -1)
        } + snapshot.groups.filter { it.id !in ids }.map {
            ShelfGroup(it.id, it.name, snapshot.groupBooks[it.id].orEmpty().size)
        }
    }

    /** One transaction replaces this book's memberships; repeated assignments never add duplicates. */
    fun assign(book: CachedBook, chosen: List<CachedGroup>): SavedShelf {
        require(book.id.isNotBlank() && chosen.all { it.id.isNotBlank() && it.name.isNotBlank() })
        val unique = chosen.distinctBy { it.id }
        val nextBooks = snapshot.groupBooks.mapValues { (_, books) -> books.filterNot { it.id == book.id } }.toMutableMap()
        unique.forEach { group -> nextBooks[group.id] = nextBooks[group.id].orEmpty() + book }
        nextBooks.entries.removeAll { it.value.isEmpty() }
        val names = (snapshot.groups + unique).associateBy { it.id }
        val nextGroups = nextBooks.map { (id, books) ->
            val name = names.getValue(id)
            name.copy(count = books.size)
        }
        return SavedShelf(snapshot.copy(groups = nextGroups, groupBooks = nextBooks,
            savedAt = System.currentTimeMillis()))
    }

    companion object {
        const val DefaultId = "reader-next-local:default"
        val DefaultGroup = CachedGroup(DefaultId, "本机收藏", 0)
        fun empty(scopeKey: String) = SavedShelf(ShelfSnapshot(scopeKey, 0, emptyList(), emptyMap(),
            emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap()))
    }
}

/** Call on IO. AtomicFile preserves the previous collection on failed writes; errors reach the caller. */
internal class SavedShelfStore(context: Context) {
    private val root = File(context.filesDir, "fanqie-saved-shelf")
    private fun file(key: String): File {
        require(key.matches(Regex("[0-9a-f]{64}")))
        return File(root, "$key.snap")
    }

    fun load(key: String): SavedShelf = synchronized(lock) {
        val base = file(key)
        if (!base.exists() && !File(base.path + ".bak").exists()) return@synchronized SavedShelf.empty(key)
        val bytes = AtomicFile(base).openRead().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > MaxBytes) throw IOException("本机书架文件过大")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val snapshot = ShelfSnapshotCodec.decode(String(bytes, Charsets.UTF_8))
            ?.takeIf { it.scopeKey == key } ?: throw IOException("本机书架读取失败，原文件已保留")
        SavedShelf(snapshot)
    }

    fun save(shelf: SavedShelf) = synchronized(lock) {
        val base = file(shelf.snapshot.scopeKey)
        val bytes = ShelfSnapshotCodec.encode(shelf.snapshot).toByteArray(Charsets.UTF_8)
        if (bytes.size > MaxBytes) throw IOException("本机书架已达容量上限")
        if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建本机书架目录")
        val atomic = AtomicFile(base)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (t: Throwable) {
            atomic.failWrite(output)
            throw t
        }
    }

    companion object {
        private val lock = Any()
        private const val MaxBytes = 4 * 1024 * 1024
    }
}
