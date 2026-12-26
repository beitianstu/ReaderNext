package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ReadingPositionStatusTest {
    @Test fun unavailableProgressDoesNotBecomeAnUnreadClaim() {
        val unread = DetailLabels.readingPosition("暂无云端进度", null, false)
        assertEquals("暂无阅读记录", unread)
        assertNotEquals(unread, DetailLabels.readingPosition("正在读取进度…", null, false))
        assertNotEquals(unread, DetailLabels.readingPosition("云端暂不可用，使用本地进度", null, false))
        assertEquals("阅读到第十章", DetailLabels.readingPosition("同步失败，本地进度待上传", "第十章", true))
    }
}
