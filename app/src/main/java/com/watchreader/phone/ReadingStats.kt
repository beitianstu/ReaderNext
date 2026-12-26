package com.watchreader.phone

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class ReadingSlice(
    val day: LocalDate, val book: String, val millis: Long, val characters: Long, val pages: Long,
)

// The same physical page keeps its budget when a sheet, pause or recompose interrupts it.
internal class ReadingMeter(
    private val elapsed: () -> Long,
    private val wall: () -> Long,
    private val zone: () -> ZoneId,
    private val record: (ReadingSlice) -> Unit,
) {
    private var book = ""
    private var page = ""
    private var characters = 0
    private var spent = 0L
    private var start: Long? = null
    private var startedAt = 0L
    private var foreground = false
    private var visible = false

    fun foreground(value: Boolean) {
        foreground = value
        reconcile()
    }

    fun visible(value: Boolean) {
        visible = value
        reconcile()
    }

    fun page(bookKey: String, pageKey: String, count: Int) {
        if (bookKey == book && pageKey == page) return
        settle()
        book = bookKey
        page = pageKey
        characters = count
        spent = 0
        reconcile()
    }

    private fun reconcile() {
        if (!foreground || !visible || book.isEmpty() || spent >= LIMIT) {
            settle()
        } else if (start == null) {
            start = elapsed()
            startedAt = wall()
        }
    }

    private fun settle() {
        val from = start ?: return
        start = null
        val duration = (elapsed() - from).coerceIn(0, LIMIT - spent)
        if (duration == 0L) return
        val end = startedAt + duration
        val tz = zone()
        var cursor = startedAt
        while (cursor < end) {
            val day = Instant.ofEpochMilli(cursor).atZone(tz).toLocalDate()
            val until = minOf(end, day.plusDays(1).atStartOfDay(tz).toInstant().toEpochMilli())
            val part = until - cursor
            // A quick swipe counts only its actual time, never an entire page of text.
            val read = spent < 1000 && spent + part >= 1000
            record(ReadingSlice(day, book, part, if (read) characters.toLong() else 0, if (read) 1 else 0))
            spent += part
            cursor = until
        }
    }

    private companion object { const val LIMIT = 120_000L }
}

internal class ReadingSummary(rows: List<ReadingSlice>, today: LocalDate, days: Int) {
    private val selected = rows.filter {
        it.day <= today && (days == 0 || it.day > today.minusDays(days.toLong()))
    }
    private val daily = selected.groupingBy { it.day }.fold(0L) { total, row -> total + row.millis }
    val millis = daily.values.sum()
    val characters = selected.sumOf { it.characters }
    val pages = selected.sumOf { it.pages }
    val books = selected.filter { it.pages > 0 }.map { it.book }.distinct().size
    val activeDays = daily.size
    val average = if (activeDays > 0) millis / activeDays else 0L
    val bestDay = daily.values.maxOrNull() ?: 0L
    val longestStreak = daily.keys.sorted().let { dates ->
        var run = 0
        dates.map { run = if (it.minusDays(1) in daily) run + 1 else 1; run }.maxOrNull() ?: 0
    }
    val series = if (days == 7 || days == 30) {
        (days - 1 downTo 0).map { today.minusDays(it.toLong()) }.map { it to (daily[it] ?: 0L) }
    } else emptyList()
}
