package com.watchreader.phone

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.theme.MochiTheme

internal const val ZeppTransferRoute = "zepp-transfer"

@Composable
internal fun ZeppTransferPage(
    books: List<PhoneBook>,
    onBack: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pairStore = remember(context) { ZeppPairStore(context.filesDir) }
    val sentStore = remember(context) { ZeppSentStore(context.filesDir) }

    var pair by remember { mutableStateOf(pairStore.current()) }
    var sentBooks by remember { mutableStateOf(sentStore.records()) }
    var session by remember { mutableStateOf<ZeppBookTransfer?>(null) }
    var serverError by remember { mutableStateOf<String?>(null) }
    var activeBookTitle by remember { mutableStateOf<String?>(null) }
    var transferStatus by remember { mutableStateOf<String?>(null) }
    var syncStatus by remember { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }

    var showScanner by remember { mutableStateOf(false) }
    var showManualPair by remember { mutableStateOf(false) }
    var manualInput by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }
    var managedBook by remember { mutableStateOf<ZeppSentBook?>(null) }
    var sessionGeneration by remember { mutableIntStateOf(0) }

    val refreshSent: () -> Unit = {
        sentBooks = sentStore.records()
    }

    // Keep one persistent local HTTP server alive for the entire lifetime of this route.
    LaunchedEffect(pair, sessionGeneration) {
        serverError = null
        var running: ZeppBookTransfer? = null
        try {
            val wifi = withContext(Dispatchers.IO) { ZeppBookTransfer.wifiAddress(context) }
            val created = withContext(Dispatchers.IO) {
                ZeppBookTransfer.startSession(
                    pair = pair,
                    wifiHost = wifi,
                    onWatchBooksSync = { watchBooks ->
                        val deletes = sentStore.reconcileWatchBooks(watchBooks)
                        scope.launch(Dispatchers.Main) {
                            refreshSent()
                            syncStatus = if (deletes.isNotEmpty()) {
                                "已同步手表书单（${watchBooks.size} 本，待删除 ${deletes.size} 本）"
                            } else {
                                "已同步手表书单（${watchBooks.size} 本）"
                            }
                        }
                        deletes
                    },
                    onProgress = { percent ->
                        scope.launch(Dispatchers.Main) {
                            transferStatus = if (percent == 0) "手表已连接，正在传输…" else "正在传输 $percent%"
                        }
                    },
                    onBookTransferred = { prepared ->
                        sentStore.recordSent(prepared.book, prepared.toSentMeta())
                        scope.launch(Dispatchers.Main) {
                            refreshSent()
                            transferStatus = "已发送：${prepared.title}"
                            activeBookTitle = null
                            onMessage("已发送到手表：${prepared.title}")
                        }
                    },
                )
            }
            running = created
            session = created
            withContext(Dispatchers.IO) { created.run() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            serverError = t.message ?: t.javaClass.simpleName
        } finally {
            running?.close()
            if (session === running) session = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            session?.close()
            session = null
        }
    }

    val queueBook: (PhoneBook) -> Unit = { book ->
        val live = session
        if (live == null) {
            onMessage("本地传书服务尚未就绪")
        } else if (!preparing) {
            preparing = true
            transferStatus = "正在编码并生成目录索引…"
            scope.launch {
                try {
                    val prepared = withContext(Dispatchers.IO) { ZeppBookTransfer.encodeBook(book) }
                    live.setBook(prepared)
                    activeBookTitle = prepared.title
                    transferStatus = "已就绪，请在手表点「开始接收」"
                    onMessage("已准备：${prepared.title}")
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    transferStatus = t.message ?: "准备传书失败"
                    onMessage(t.message ?: "准备传书失败")
                } finally {
                    preparing = false
                }
            }
        }
    }

    val copyUrl: (String, String) -> Unit = { url, label ->
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Reader Next Zepp 传书地址", url))
        onMessage("已复制 $label")
    }

    val subtitle = when {
        serverError != null -> "服务异常"
        activeBookTitle != null -> "待传：$activeBookTitle"
        pair.pairedByQr -> "已扫码配对 ${pair.shortCode}"
        else -> "配对码 ${pair.shortCode}"
    }

    Box(Modifier.fillMaxSize()) {
        MochiLazyCompactTitleScaffold(
            title = "传书到 Zepp",
            subtitle = subtitle,
            navigationIcon = { MochiBackButton(onClick = onBack) },
        ) {
            item("zepp-connect") {
                val live = session
                val footer = buildString {
                    append("在手表 WatchReader 打开「接收 → 扫码配对」，用下方扫码即可直接绑定配对码，之后无需反复复制地址。")
                    if (live != null && !live.preferredPortUsed) {
                        append("（端口 ${pair.port} 被占用，已改用 ${live.localPort}）")
                    }
                    syncStatus?.let { append(" $it。") }
                }
                MochiListSection(header = "手表连接", footer = footer) {
                    if (serverError != null) {
                        MochiListRow("传书服务启动失败", subtitle = serverError, destructive = true)
                        MochiListButton("重试启动", onClick = { sessionGeneration++ })
                    } else {
                        MochiListRow(
                            title = if (pair.pairedByQr) "已扫码配对" else "等待配对",
                            value = pair.shortCode,
                        )
                    }
                    MochiListButton("扫描 Zepp 二维码连接", onClick = { showScanner = true })
                    MochiListButton("手动输入配对码", onClick = {
                        manualInput = ""
                        manualError = null
                        showManualPair = true
                    })
                    live?.wifiUrl?.let { wifi ->
                        MochiListRow(
                            title = "复制 Wi-Fi 备用地址",
                            chevron = true,
                            onClick = { copyUrl(wifi, "Wi-Fi 备用地址") },
                        )
                    }
                    live?.loopbackUrl?.let { loopback ->
                        MochiListRow(
                            title = "复制本机回环地址",
                            chevron = true,
                            onClick = { copyUrl(loopback, "本机地址") },
                        )
                    }
                }
            }

            if (activeBookTitle != null || transferStatus != null) {
                item("zepp-active") {
                    MochiListSection(
                        header = "当前传输",
                        footer = "保持此页面打开，手表点击「开始接收」会自动增量续传或接收新书。",
                    ) {
                        MochiListRow(
                            title = activeBookTitle ?: "传输状态",
                            subtitle = transferStatus,
                            loading = preparing,
                        )
                        if (activeBookTitle != null) {
                            MochiListButton(
                                text = "取消待传",
                                destructive = true,
                                onClick = {
                                    session?.clearBook()
                                    activeBookTitle = null
                                    transferStatus = null
                                },
                            )
                        }
                    }
                }
            }

            item("zepp-sent") {
                MochiListSection(
                    header = "已发送书籍（${sentBooks.size}）",
                    footer = "点击已发送书籍可一键增量更新、排队从手表删除或移出记录；手表下次点「开始接收」会自动同步书单并执行删除。",
                ) {
                    if (sentBooks.isEmpty()) {
                        MochiListRow("暂无已发送记录")
                    } else {
                        sentBooks.forEach { record ->
                            val localBook = books.firstOrNull { it.file.absolutePath == record.filePath }
                            val hasUpdate = localBook != null && sentStore.hasLocalUpdate(record, localBook)
                            val badge = buildSentStatusLabel(record, localBook != null, hasUpdate)
                            MochiListRow(
                                title = record.title,
                                subtitle = badge,
                                destructive = record.pendingWatchDelete,
                                chevron = true,
                                onClick = { managedBook = record },
                            )
                        }
                    }
                }
            }

            item("zepp-local") {
                MochiListSection(
                    header = "选择本地 TXT 发送（${books.size}）",
                    footer = "只支持 UTF-8 / GBK 的 TXT（≤ 4 MiB），会自动复用共享 bookId 保留手表阅读进度。",
                ) {
                    if (books.isEmpty()) {
                        MochiListRow("还没有可发送的 TXT 书籍")
                    } else {
                        books.forEach { book ->
                            val isSelected = activeBookTitle == book.title
                            MochiListRow(
                                title = book.title,
                                value = if (isSelected) "待传" else formatSize(book.file.length()),
                                chevron = true,
                                onClick = { queueBook(book) },
                            )
                        }
                    }
                }
            }

            item("zepp-bottom-pad") {
                Spacer(Modifier.height(96.dp))
            }
        }

        if (showScanner) {
            ZeppQrScannerOverlay(
                onScanned = { scanned ->
                    pairStore.save(scanned)
                    pair = scanned
                    showScanner = false
                    onMessage("已扫码配对：${scanned.shortCode}")
                },
                onManualInput = {
                    showScanner = false
                    manualInput = ""
                    manualError = null
                    showManualPair = true
                },
                onClose = { showScanner = false },
            )
        }
    }

    if (showManualPair) {
        MochiDialog(
            visible = true,
            title = "手动输入配对码",
            onDismissRequest = { showManualPair = false },
            actions = persistentListOf(
                MochiDialogAction("取消", role = MochiDialogActionRole.Cancel) {
                    showManualPair = false
                },
                MochiDialogAction("保存并连接", role = MochiDialogActionRole.Default) {
                    val parsed = parsePairInput(manualInput)?.copy(pairedByQr = true)
                    if (parsed == null) {
                        manualError = "格式无效，请输入如 45821-A1B2C3D4E5F"
                    } else {
                        pairStore.save(parsed)
                        pair = parsed
                        showManualPair = false
                        onMessage("已配对：${parsed.shortCode}")
                    }
                },
            ),
        ) {
            Column(Modifier.fillMaxWidth()) {
                MochiTextField(
                    value = manualInput,
                    onValueChange = {
                        manualInput = it
                        manualError = null
                    },
                    placeholder = "45821-A1B2C3D4E5F",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                manualError?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(err, style = MochiTheme.textStyles.bodySmall, color = MochiTheme.colorScheme.error)
                }
            }
        }
    }

    managedBook?.let { record ->
        val localBook = books.firstOrNull { it.file.absolutePath == record.filePath }
        val hasUpdate = localBook != null && sentStore.hasLocalUpdate(record, localBook)
        val actions = buildList {
            if (localBook != null) {
                add(
                    MochiDialogAction(
                        label = if (hasUpdate) "增量更新到手表" else "重新发送到手表",
                        role = MochiDialogActionRole.Default,
                    ) {
                        managedBook = null
                        queueBook(localBook)
                    }
                )
            }
            if (record.onWatch) {
                if (record.pendingWatchDelete) {
                    add(
                        MochiDialogAction("取消从手表删除", role = MochiDialogActionRole.Default) {
                            sentStore.cancelWatchDelete(record.bookId)
                            refreshSent()
                            managedBook = null
                            onMessage("已取消删除：${record.title}")
                        }
                    )
                } else {
                    add(
                        MochiDialogAction("从手表删除", role = MochiDialogActionRole.Destructive) {
                            sentStore.markWatchDelete(record.bookId)
                            refreshSent()
                            managedBook = null
                            onMessage("已标记删除，手表下次点接收时自动删除")
                        }
                    )
                }
            }
            add(
                MochiDialogAction("移出发送记录", role = MochiDialogActionRole.Destructive) {
                    sentStore.removeRecord(record.bookId)
                    refreshSent()
                    managedBook = null
                    onMessage("已移出记录：${record.title}")
                }
            )
            add(
                MochiDialogAction("取消", role = MochiDialogActionRole.Cancel) {
                    managedBook = null
                }
            )
        }
        MochiDialog(
            visible = true,
            title = record.title,
            message = buildSentDetailMessage(record, localBook != null, hasUpdate),
            onDismissRequest = { managedBook = null },
            actions = actions.toImmutableList(),
        )
    }
}

private fun buildSentStatusLabel(record: ZeppSentBook, hasLocal: Boolean, hasUpdate: Boolean): String {
    val parts = ArrayList<String>(3)
    when {
        record.pendingWatchDelete -> parts.add("待从手表删除")
        record.onWatch -> parts.add("手表上")
        else -> parts.add("历史记录")
    }
    when {
        !hasLocal -> parts.add("本地已移除")
        hasUpdate -> parts.add("有更新可续传")
        else -> parts.add("已同步")
    }
    if (record.lastSentAt > 0L) {
        parts.add(SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(record.lastSentAt)))
    }
    return parts.joinToString(" · ")
}

private fun buildSentDetailMessage(record: ZeppSentBook, hasLocal: Boolean, hasUpdate: Boolean): String = buildString {
    append("大小：${formatSize(record.size)}")
    if (record.chapterCount > 0) append(" · ${record.chapterCount} 章")
    append("\n状态：")
    append(
        when {
            record.pendingWatchDelete -> "已加入手表待删队列（下次连接手表自动删除）"
            !hasLocal -> "本地 TXT 已不存在，可选择从手表删除或移出记录"
            hasUpdate -> "本地文件有变化，重发将自动增量续传并保留阅读进度"
            else -> "与本地一致"
        }
    )
}

private fun formatSize(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024} KB"
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
