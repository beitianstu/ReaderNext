package com.watchreader.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.LocalDate
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurText
import ui.feice.mochi.effect.content.MochiBlurVisibility
import ui.feice.mochi.effect.content.MochiCounterText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.theme.MochiTheme

private fun duration(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds >= 3600 -> "${seconds / 3600} 小时 ${seconds / 60 % 60} 分"
        seconds >= 60 -> "${seconds / 60} 分 ${seconds % 60} 秒"
        else -> "$seconds 秒"
    }
}

@Composable
internal fun ReadingReportPage(onBack: () -> Unit) {
    val context = LocalContext.current
    var period by rememberSaveable { mutableIntStateOf(1) }
    var history by remember { mutableStateOf<List<ReadingSlice>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            history = ReadingHistory.load(context)
        } catch (_: android.database.SQLException) {
            failed = true
        }
    }
    val today = LocalDate.now()
    val summary = remember(history, period, today) {
        history?.let { ReadingSummary(it, today, listOf(1, 7, 30, 0)[period]) }
    }
    val number = remember { NumberFormat.getIntegerInstance() }
    MochiLazyCompactTitleScaffold(
        title = "阅读报告",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        item("range") {
            ShelfModeBar(listOf("今天", "近 7 天", "近 30 天", "全部"), period, { period = it })
        }
        if (summary == null) {
            item("loading") {
                MochiListSection {
                    MochiListRow(if (failed) "无法读取本机记录" else "正在读取记录", loading = !failed)
                }
            }
        } else {
            item("duration") {
                val colors = MochiTheme.colorScheme
                Column(
                    Modifier.fillMaxWidth().background(colors.primaryContainer, MochiRoundedRectangle(32.dp))
                        .padding(horizontal = 22.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    MochiCounterText(summary.millis, style = MochiTheme.textStyles.largeTitle.copy(fontWeight = FontWeight.Bold),
                        color = colors.onPrimaryContainer, format = ::duration, modifier = Modifier.semantics {
                            contentDescription = "阅读时长 ${duration(summary.millis)}"
                        })
                    MochiBlurVisibility(summary.series.isNotEmpty()) {
                        MochiBlurCrossfade(summary) { data -> ReportChart(data, today) }
                    }
                }
            }
            item("totals") {
                MochiListSection {
                    ReportMetric("阅读字数", summary.characters) { "${number.format(it)} 字" }
                    ReportMetric("阅读书籍", summary.books.toLong()) { "$it 本" }
                    ReportMetric("阅读页数", summary.pages) { "${number.format(it)} 页" }
                }
            }
            item("days") {
                MochiBlurVisibility(period != 0) {
                    MochiListSection {
                        ReportMetric("阅读天数", summary.activeDays.toLong()) { "$it 天" }
                        ReportMetric("最长连续阅读", summary.longestStreak.toLong()) { "$it 天" }
                        ReportMetric("阅读日均时长", summary.average, ::duration)
                        ReportMetric("单日最长", summary.bestDay, ::duration)
                    }
                }
            }
            item("note") {
                MochiBlurText(if (summary.millis == 0L) "这段时间还没有阅读记录。打开一本书，开始阅读后就会自动记录。"
                    else "仅统计本机前台阅读，每页最多计时 2 分钟。停留满 1 秒计入页数和字数，重读会累计，PDF 不计字数。",
                    style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp), maxLines = 6)
            }
        }
    }
}

@Composable
private fun ReportMetric(title: String, value: Long, format: (Long) -> String) {
    MochiListRow(title, trailing = {
        MochiCounterText(value, format = format, style = MochiTheme.textStyles.bodyLarge,
            color = MochiTheme.colorScheme.onSurfaceVariant)
    })
}

@Composable
private fun ReportChart(data: ReadingSummary, today: LocalDate) {
    if (data.series.isEmpty()) return
    val colors = MochiTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val peak = data.bestDay.coerceAtLeast(1)
        Row(Modifier.fillMaxWidth().height(100.dp),
            horizontalArrangement = Arrangement.spacedBy(if (data.series.size == 7) 8.dp else 3.dp),
            verticalAlignment = Alignment.Bottom) {
            data.series.forEach { (day, value) ->
                val label = "${day.monthValue}月${day.dayOfMonth}日，${duration(value)}"
                Box(Modifier.weight(1f).semantics { contentDescription = label }
                    .height((4f + 96f * value / peak).dp)
                    .background(if (value > 0) colors.primary else colors.onPrimaryContainer.copy(alpha = 0.16f),
                        MochiRoundedRectangle(18.dp)))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (day in listOf(data.series.first().first, data.series.last().first)) {
                Text(if (day == today) "今天" else "${day.monthValue}月${day.dayOfMonth}日",
                    style = MochiTheme.textStyles.footnote, color = colors.onPrimaryContainer)
            }
        }
    }
}
