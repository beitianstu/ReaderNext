package com.watchreader.phone

/** Public links only. Never forward a server-provided URL or the plugin session. */
internal object FanqieWeb {
    private val id = Regex("[1-9][0-9]{0,19}")
    fun book(bookId: String) = bookId.takeIf(id::matches)?.let { "https://fanqienovel.com/page/$it" }
    fun chapter(itemId: String) = itemId.takeIf(id::matches)?.let { "https://fanqienovel.com/reader/$it" }
}
