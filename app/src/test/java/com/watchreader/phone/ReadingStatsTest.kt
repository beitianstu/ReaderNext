package com.watchreader.phone

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingStatsTest {
    private var now = 0L
    private val today = LocalDate.of(2026, 12, 25)
    private val midnight = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    private val rows = mutableListOf<ReadingSlice>()
    private val meter = ReadingMeter({ now }, { midnight + now }, { ZoneOffset.UTC }) { rows.add(it) }

    @Test fun samePageKeepsTwoMinuteBudgetAcrossPauseAndOverlays() {
        meter.page("a", "1", 180)
        meter.foreground(true)
        now += 5000
        meter.visible(true)
        now += 60_000
        meter.visible(false)
        now += 300_000
        meter.visible(true)
        now += 20_000
        meter.foreground(false)
        now += 900_000
        meter.foreground(true)
        meter.page("a", "1", 180)
        now += 90_000
        meter.visible(false)
        meter.visible(true)
        now += 5000
        meter.page("a", "2", 121)
        now += 4000
        meter.foreground(false)
        val report = ReadingSummary(rows, today, 1)
        assertEquals(124_000L, report.millis)
        assertEquals(301L, report.characters)
        assertEquals(2L, report.pages)
        assertEquals(1, report.books)
    }

    @Test fun onlyCountTextOnceAfterOneVisibleSecondAndDoNotInventPdfText() {
        meter.foreground(true)
        meter.visible(true)
        now += 5000
        meter.page("a", "1", 500)
        now += 300
        meter.page("a", "2", 30)
        now += 700
        meter.visible(false)
        now += 5000
        meter.visible(true)
        now += 300
        meter.page("pdf", "1", 0)
        now += 1400
        meter.foreground(false)
        val report = ReadingSummary(rows, today, 0)
        assertEquals(2700L, report.millis)
        assertEquals(30L, report.characters)
        assertEquals(2L, report.pages)
        assertEquals(2, report.books)
    }

    @Test fun midnightAndInclusiveLocalCalendarWindows() {
        now = -2000
        meter.page("fanqie-42", "1:0", 80)
        meter.foreground(true)
        meter.visible(true)
        now = 3000
        meter.page("fanqie-42", "1100", 60)
        now += 4000
        meter.foreground(false)
        rows.add(ReadingSlice(today.minusDays(7), "old", 8000, 21, 1))
        val report = ReadingSummary(rows, today, 7)
        assertEquals(7000L, ReadingSummary(rows, today, 1).millis)
        assertEquals(9000L, report.millis)
        assertEquals(140L, report.characters)
        assertEquals(1, report.books)
        assertEquals(2, report.longestStreak)
        assertEquals(4500L, report.average)
        assertEquals(2000L, report.series[5].second)
        assertEquals(3, ReadingSummary(rows, today, 30).activeDays)
        assertEquals(0, ReadingSummary(emptyList(), today, 0).longestStreak)
    }
}
