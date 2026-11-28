package com.watchreader.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class BookDescriptionTest {
    @Test fun emptyOrNoRoomLeavesOnlySuffix() {
        assertEquals(0, findCollapsedPrefixLength("", 4) { true })
        assertEquals(0, findCollapsedPrefixLength("简介", 2) { false })
    }

    @Test fun respectsMeasuredLimitAndStringBounds() {
        val text = "甲乙丙丁"
        assertEquals(3, findCollapsedPrefixLength(text, 3) { true })
        assertEquals(4, findCollapsedPrefixLength(text, 19) { true })
        assertEquals(0, findCollapsedPrefixLength(text, -1) { true })
    }

    @Test fun selectsLongestFitEvenWhenWordWrappingIsNonMonotonic() {
        val text = "第一行\nsecond line"
        assertEquals(8, findCollapsedPrefixLength(text, text.length) { it == 8 || it < 5 })
    }

    @Test fun neverMeasuresBetweenSurrogates() {
        val text = "📖😀甲"
        for (limit in 0..text.length) {
            val end = findCollapsedPrefixLength(text, limit) {
                check(it != 1 && it != 3)
                true
            }
            assertEquals(listOf(0, 0, 2, 2, 4, 5)[limit], end)
        }
        assertEquals(2, findCollapsedPrefixLength(text, text.length) {
            check(it != 1 && it != 3)
            it <= 2
        })
    }
}
