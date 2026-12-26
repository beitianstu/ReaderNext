package com.watchreader.phone

/** Pure labels used by the book detail page. */
internal object DetailLabels {
    fun readingPosition(status: String, chapterTitle: String?, known: Boolean): String = when {
        known && !chapterTitle.isNullOrBlank() -> "阅读到${chapterTitle.trim()}"
        known -> "阅读位置已保存"
        status.startsWith("正在") -> "正在读取阅读位置…"
        status == "暂无云端进度" -> "暂无阅读记录"
        else -> "阅读位置尚未确认"
    }

    fun latestChapter(titles: List<String>): String? =
        titles.lastOrNull { it.isNotBlank() }?.trim()

    fun progress(status: String, chapterTitle: String?, hasKnownProgress: Boolean): String {
        val base = status.trim().ifEmpty { "进度未知" }
        val title = chapterTitle?.trim()?.takeIf { it.isNotEmpty() }
        return if (hasKnownProgress && title != null) "$base，阅读到$title" else base
    }
}
