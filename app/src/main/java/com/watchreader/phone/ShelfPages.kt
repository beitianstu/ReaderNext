package com.watchreader.phone

import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.Page

/** 调用方串行读取插件。预览只显示四本，但保存完整首页供随后的点击使用。 */
internal class ShelfPages(
    private val fetch: (String, String) -> Page<BookInfo>,
    private val now: () -> Long,
) {
    private data class Entry(val page: Page<BookInfo>, val time: Long)
    private val pages = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShelfPages.Entry>?): Boolean = size > 16
    }
    private var generation = 0L

    fun preview(group: String): List<BookInfo> {
        val start = synchronized(pages) {
            pages[group]?.takeIf { now() - it.time < MaxAgeMs }?.let { return ShelfRules.previewOf(it.page.items) }
            generation
        }
        val page = fetch(group, "")
        synchronized(pages) {
            if (start == generation) pages[group] = Entry(page, now())
        }
        return ShelfRules.previewOf(page.items)
    }

    fun open(group: String, cursor: String): Page<BookInfo> {
        if (cursor.isEmpty()) {
            val entry = synchronized(pages) { pages.remove(group) }
            if (entry != null && now() - entry.time < MaxAgeMs) return entry.page
        }
        return fetch(group, cursor)
    }

    fun clear() {
        synchronized(pages) {
            generation++
            pages.clear()
        }
    }

    private companion object {
        const val MaxAgeMs = 60_000L
    }
}
