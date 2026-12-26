package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FanqieWebTest {
    @Test fun linksKeepLargeIdsAndUseSeparateRoutes() {
        assertEquals("https://fanqienovel.com/page/7475670062314032152", FanqieWeb.book("7475670062314032152"))
        assertEquals("https://fanqienovel.com/reader/9876543210987654321", FanqieWeb.chapter("9876543210987654321"))
    }

    @Test fun rejectUntrustedOrMissingIds() {
        for (id in listOf("", "0", "-1", "../1", "1?x=a", "1#fragment", "１", "1\n", "https://example.org", "1".repeat(21))) {
            assertNull(FanqieWeb.book(id))
            assertNull(FanqieWeb.chapter(id))
        }
    }
}
