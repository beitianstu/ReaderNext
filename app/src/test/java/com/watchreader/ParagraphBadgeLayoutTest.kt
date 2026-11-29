package com.watchreader

import org.junit.Assert.assertEquals
import org.junit.Test

class ParagraphBadgeLayoutTest {
    @Test
    fun formatsEmptyExactAndCappedCounts() {
        val expected = mapOf(-1 to "+", 0 to "+", 1 to "1", 2 to "2", 999 to "999", 1000 to "999+")
        for ((count, label) in expected) assertEquals(label, ParagraphBadgeLayout.formatCount(count))
    }

    @Test
    fun shortLineFollowsTextAndCentersOnGlyphs() {
        val badge = place()
        assertEquals(65f, badge.left, 0.001f) // 20px margin + 40px of text + 5dp
        assertEquals(40f, badge.availableLineWidth, 0.001f)
        assertEquals(72f, badge.top, 0.001f) // glyph center at 80px, minimum height 16dp
        assertEquals(20.48f, badge.right - badge.left, 0.001f)
        assertEquals(16f, badge.bottom - badge.top, 0.001f)
    }

    @Test
    fun fullLineClampsWideCountToRightInsetAtDoubleDensity() {
        val badge = place(lineWidth = 270f, density = 2f, labelWidth = 48f)
        assertEquals(288f, badge.right, 0.001f) // view width 300px minus 6dp
        assertEquals(220f, badge.left, 0.001f)
        assertEquals(190f, badge.availableLineWidth, 0.001f)
        assertEquals(32f, badge.bottom - badge.top, 0.001f)
    }

    @Test
    fun heightScalesWithBodySizeUpToCap() {
        assertEquals(17.6f, ParagraphBadgeLayout.height(20f, 1f), 0.001f)
        assertEquals(44f, ParagraphBadgeLayout.height(80f, 2f), 0.001f)
    }

    @Test
    fun hitsInsideAndWithinTenDpOfEachEdge() {
        val badge = place(density = 2f)
        val x = (badge.left + badge.right) / 2f
        val y = (badge.top + badge.bottom) / 2f
        fun hit(px: Float, py: Float) = ParagraphBadgeLayout.hitTest(listOf(badge), px, py, 0f)
        assertEquals(7, hit(x, y))
        assertEquals(7, hit(badge.left - 20f, y))
        assertEquals(7, hit(badge.right + 20f, y))
        assertEquals(7, hit(x, badge.top - 20f))
        assertEquals(7, hit(x, badge.bottom + 20f))
        assertEquals(-1, hit(x, badge.bottom + 21f))
        assertEquals(-1, hit(0f, 0f))
    }

    @Test
    fun overlappingTouchAreasChooseNearestParagraphInEitherListOrder() {
        val first = place()
        val second = place(index = 8, baseline = 110f)
        val x = (first.left + first.right) / 2f
        for (badges in listOf(listOf(first, second), listOf(second, first))) {
            assertEquals(7, ParagraphBadgeLayout.hitTest(badges, x, 91f, 10f))
            assertEquals(8, ParagraphBadgeLayout.hitTest(badges, x, 93f, 10f))
        }
    }

    private fun place(
        index: Int = 7,
        lineWidth: Float = 40f,
        baseline: Float = 86f,
        density: Float = 1f,
        labelWidth: Float = 7f
    ) = ParagraphBadgeLayout.Badge().also {
        ParagraphBadgeLayout.place(it, index, 20f, lineWidth, baseline, -16f, 4f, 300f,
            labelWidth, ParagraphBadgeLayout.height(16f, density), density)
    }
}
