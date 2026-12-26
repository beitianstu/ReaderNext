package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class BookStatusTest {
    @Test fun syncIconsKeepFailurePendingAndUnknownDistinctFromSuccess() {
        assertEquals(BookStatus.Error, BookStatus.sync("同步失败，本地进度待上传"))
        assertEquals(BookStatus.Error, BookStatus.sync("云端暂不可用，使用本地进度"))
        assertEquals(BookStatus.Pending, BookStatus.sync("有本地待同步进度"))
        assertEquals(BookStatus.Syncing, BookStatus.sync("正在同步…"))
        assertEquals(BookStatus.Synced, BookStatus.sync("已读取云端进度"))
        assertEquals(BookStatus.Unknown, BookStatus.sync("暂无云端进度"))
        assertEquals(BookStatus.Unknown, BookStatus.sync("future unknown status"))
    }

    @Test fun checkingDiskCannotEraseActiveOrPausedJobs() {
        assertEquals(BookStatus.Downloading, BookStatus.afterDownloadCheck(BookStatus.Downloading, true))
        assertEquals(BookStatus.Paused, BookStatus.afterDownloadCheck(BookStatus.Paused, false))
        assertEquals(BookStatus.Paused, BookStatus.afterDownloadCheck(BookStatus.Paused, true))
        assertEquals(BookStatus.Error, BookStatus.afterDownloadCheck(BookStatus.Error, false))
        assertEquals(BookStatus.Downloaded, BookStatus.afterDownloadCheck(null, true))
        assertEquals(BookStatus.Unknown, BookStatus.afterDownloadCheck(BookStatus.Downloaded, false))
    }
}
