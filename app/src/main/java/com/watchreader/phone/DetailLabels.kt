package com.watchreader.phone

/** Pure labels used by the book detail page. */
internal object DetailLabels {
    fun latestChapter(titles: List<String>): String? =
        titles.lastOrNull { it.isNotBlank() }?.trim()

    fun progress(status: String, chapterTitle: String?, hasKnownProgress: Boolean): String {
        val base = status.trim().ifEmpty { "进度未知" }
        val title = chapterTitle?.trim()?.takeIf { it.isNotEmpty() }
        return if (hasKnownProgress && title != null) "$base，阅读到$title" else base
    }
}
