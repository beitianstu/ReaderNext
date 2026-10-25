package com.watchreader.phone

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.theme.MochiTheme

/** Measure actual overflow, so short descriptions do not get a redundant expand button. */
@Composable
internal fun BookDescription(bookKey: String, text: String) {
    var expanded by remember(bookKey, text) { mutableStateOf(false) }
    var overflowing by remember(bookKey, text) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        BasicText(
            text = text,
            style = MochiTheme.textStyles.footnote.copy(color = MochiTheme.colorScheme.onSurfaceVariant),
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { overflowing = it.hasVisualOverflow || it.lineCount > 4 },
        )
        if (overflowing || expanded) {
            MochiBarButton(if (expanded) "收起简介" else "展开简介", onClick = { expanded = !expanded })
        }
    }
}
