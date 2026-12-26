package com.watchreader.phone

import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import ui.feice.mochi.basic.*
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import java.util.UUID

@Composable
internal fun SavedShelfSheet(
    book: BookInfo,
    choices: List<CachedGroup>,
    memberships: Set<String>,
    saving: Boolean,
    error: String?,
    onSave: (List<CachedGroup>, onSaved: () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberMochiSheetState(listOf(MochiSheetDetent.Medium))
    var picked by remember { mutableStateOf(memberships.ifEmpty { setOf(SavedShelf.DefaultId) }) }
    var extra by remember { mutableStateOf<List<CachedGroup>>(emptyList()) }
    var newName by remember { mutableStateOf("") }
    val all = (choices + extra).distinctBy { it.id }
    LaunchedEffect(Unit) { state.show() }
    MochiSheet(state = state, onDismiss = onDismiss) {
        MochiSheetHeader("加入书架", actions = {
            MochiBarButton(if (saving) "保存中" else "保存", onClick = {
                if (!saving) onSave(all.filter { it.id in picked }, state::hide)
            })
        })
        MochiSheetContent(Modifier.imePadding()) {
            MochiListSection(footer = "${book.title}\n保存到当前账号的本机书架；选择云端分组仅在本机归类，不修改云端书架。取消全部勾选会移除本机添加记录。") {
                all.forEach { group ->
                    MochiListRow(group.name, checked = group.id in picked, enabled = !saving,
                        onClick = { picked = if (group.id in picked) picked - group.id else picked + group.id })
                }
            }
            MochiListSection(footer = "输入名称后点创建，再保存所选分组。") {
                MochiTextField(value = newName, onValueChange = { newName = it.take(40) },
                    placeholder = "新建分组名称", singleLine = true)
                MochiListRow("创建分组", enabled = !saving && newName.isNotBlank(), onClick = {
                    val name = newName.trim()
                    if (name.isNotEmpty()) {
                        val group = all.firstOrNull { it.name == name }
                            ?: CachedGroup("reader-next-local:" + UUID.randomUUID(), name, 0).also { extra = extra + it }
                        picked = picked + group.id
                        newName = ""
                    }
                })
            }
            if (error != null) MochiListSection { MochiListRow("未保存", subtitle = error, destructive = true) }
            MochiListSection { MochiListRow("取消", enabled = !saving, onClick = state::hide) }
        }
    }
}
