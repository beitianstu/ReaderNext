package com.watchreader.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.mochiAnimateHeight
import ui.feice.mochi.theme.MochiTheme

private const val PreviewLines = 4

/** Search back from the measured fourth line. Word wrapping can change when the suffix is appended. */
internal fun findCollapsedPrefixLength(text: String, maxLength: Int, fits: (Int) -> Boolean): Int {
    var end = maxLength.coerceIn(0, text.length)
    while (end > 0) {
        if (end < text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
        if (end == 0 || fits(end)) break
        end--
    }
    return end
}

@Composable
internal fun BookDescription(bookKey: String, text: String) {
    var expanded by remember(bookKey, text) { mutableStateOf(false) }
    val style = MochiTheme.textStyles.footnote.copy(color = MochiTheme.colorScheme.onSurfaceVariant)
    val link = SpanStyle(color = MochiTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        .mochiAnimateHeight(enabled = !mochiReduceMotion(), animationSpec = MochiTheme.motionScheme.defaultSpatial)) {
        val bounds = Constraints(maxWidth = constraints.maxWidth)
        val preview = remember(text, bounds, style, link, measurer) {
            fun measure(value: AnnotatedString) =
                measurer.measure(value, style, maxLines = PreviewLines, constraints = bounds, skipCache = true)
            fun collapsed(end: Int) = buildAnnotatedString {
                append(text, 0, end)
                append("… ")
                withStyle(link) { append("显示更多...") }
            }
            val layout = measure(AnnotatedString(text))
            if (!layout.hasVisualOverflow) null else {
                val limit = layout.getLineEnd(layout.lineCount - 1)
                val end = findCollapsedPrefixLength(text, limit) { length ->
                    val result = measure(collapsed(length))
                    !result.hasVisualOverflow && result.getLineForOffset(length) == result.lineCount - 1
                }
                collapsed(end)
            }
        }
        val value = remember(text, preview, expanded, link) {
            when {
                preview == null -> AnnotatedString(text)
                !expanded -> preview
                else -> buildAnnotatedString { append(text); withStyle(link) { append("  收起") } }
            }
        }
        val interaction = if (preview != null) Modifier.clickable(
            onClickLabel = if (expanded) "收起简介" else "显示更多",
        ) { expanded = !expanded } else Modifier
        BasicText(value, modifier = Modifier.fillMaxWidth().then(interaction), style = style)
    }
}
