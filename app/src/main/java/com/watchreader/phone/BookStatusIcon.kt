package com.watchreader.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.theme.MochiTheme

@Composable
internal fun BookStatusIcon(status: BookStatus, description: String, onExplain: (() -> Unit)? = null) {
    val scheme = MochiTheme.colorScheme
    val color = when (status) {
        BookStatus.Error -> scheme.error
        BookStatus.Synced, BookStatus.Downloaded -> scheme.primary
        else -> scheme.onSurfaceVariant
    }
    val icon = when (status) {
        BookStatus.Downloading -> "download"
        BookStatus.Downloaded -> "checkmark-done-circle"
        BookStatus.Syncing -> "sync"
        BookStatus.Synced -> "cloud-done"
        BookStatus.Pending -> "time"
        BookStatus.Paused -> "pause-circle"
        BookStatus.Error -> "warning"
        else -> "information-circle"
    }
    Box(Modifier.size(if (onExplain == null) 28.dp else 44.dp)
        .then(if (onExplain != null) Modifier.clickable(onClick = onExplain) else Modifier)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        MochiIonicon(icon, tint = color)
    }
}
