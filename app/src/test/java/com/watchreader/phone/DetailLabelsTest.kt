package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailLabelsTest {
    @Test
    fun latestChapterUsesLastNonBlankDirectoryTitle() {
        assertEquals("第三章", DetailLabels.latestChapter(listOf("第一章", "第二章", "第三章")))
        assertEquals("第二章", DetailLabels.latestChapter(listOf("第一章", "第二章", " ")))
        assertNull(DetailLabels.latestChapter(emptyList()))
    }

    @Test
    fun progressLabelOnlyAddsChapterForKnownProgress() {
        assertEquals("暂无云端进度", DetailLabels.progress("暂无云端进度", "第一章", false))
        assertEquals("已读取云端进度，阅读到第二章", DetailLabels.progress("已读取云端进度", "第二章", true))
        assertEquals("进度未知", DetailLabels.progress(" ", null, true))
        assertEquals("进度未知", DetailLabels.progress(" ", "第二章", false))
    }
}
