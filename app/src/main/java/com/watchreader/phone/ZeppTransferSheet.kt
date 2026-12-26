package com.watchreader.phone

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection

@Composable
internal fun ZeppTransferSheet(visible: Boolean, books: List<PhoneBook>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheet = rememberMochiSheetState(listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large))
    var selected by remember { mutableStateOf<PhoneBook?>(null) }
    var useWifiAddress by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var address by remember(visible, selected, useWifiAddress, attempt) { mutableStateOf<String?>(null) }
    var status by remember(visible, selected, useWifiAddress, attempt) { mutableStateOf("正在准备 TXT…") }
    LaunchedEffect(visible) { if (visible) sheet.show() else sheet.hide() }
    LaunchedEffect(visible, selected, useWifiAddress, attempt) {
        address = null
        val book = selected
        if (!visible || book == null) return@LaunchedEffect
        status = "正在准备 TXT…"
        var transfer: ZeppBookTransfer? = null
        try {
            withContext(Dispatchers.IO) {
                val bindAddress = if (useWifiAddress) {
                    ZeppBookTransfer.wifiAddress(context) ?: error("未找到 Wi-Fi IPv4 地址，请先连接 Wi-Fi")
                } else java.net.InetAddress.getByName("127.0.0.1")
                transfer = ZeppBookTransfer.prepare(book,
                    onProgress = { percent -> status = when (percent) {
                        0 -> "Zepp 已读取传书地址，正在等待接收…"
                        100 -> "等待手表确认保存…"
                        else -> "已发送 $percent%"
                    } },
                    onFinished = { done -> status = if (done) "手表已保存" else "传书地址已过期" },
                    bindAddress = bindAddress,
                )
            }
            val prepared = checkNotNull(transfer)
            address = prepared.address
            status = "等待手表接收"
            runInterruptible(Dispatchers.IO) { prepared.run() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status = error.message ?: "无法准备传书"
        } finally {
            transfer?.close()
            address = null
        }
    }
    MochiSheet(state = sheet, onDismiss = {
        selected = null
        useWifiAddress = false
        onDismiss()
    }) {
        MochiSheetHeader("传书到 Zepp", actions = { MochiBarButton("关闭", onClick = sheet::hide) })
        MochiSheetContent {
            val book = selected
            if (book == null) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                    if (books.isEmpty()) item { MochiListSection { MochiListRow("请先导入或下载 TXT") } }
                    items(books, key = { it.file.absolutePath }) { entry ->
                        MochiListSection { MochiListRow(entry.title, chevron = true, onClick = { selected = entry }) }
                    }
                }
            } else {
                val link = address
                MochiListSection(footer = if (link != null) "在同一部手机的 Zepp App 打开 WatchReader 设置并粘贴地址。回到此页，再在手表书库点「接收」。" else null) {
                    MochiListRow(book.title, subtitle = status)
                    if (link != null) MochiListRow(if (useWifiAddress) "复制 Wi-Fi 传书地址" else "复制传书地址", onClick = {
                        val clip = ClipData.newPlainText("WatchReader 传书地址", link)
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                    })
                    MochiListRow(if (useWifiAddress) "改用本机地址" else "改用 Wi-Fi 传书地址", onClick = { useWifiAddress = !useWifiAddress })
                    if (link == null) MochiListRow("重新生成传书地址", onClick = { attempt++ })
                    MochiListRow("选另一本", onClick = { selected = null; useWifiAddress = false })
                }
            }
        }
    }
}
