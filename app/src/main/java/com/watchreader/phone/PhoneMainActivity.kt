package com.watchreader.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiDropdown
import ui.feice.mochi.basic.MochiDropdownDefaults
import ui.feice.mochi.basic.MochiItem
import ui.feice.mochi.basic.MochiSwitch
import ui.feice.mochi.icons.MochiIonicon
import ui.feice.mochi.effect.content.MochiBlurText
import ui.feice.mochi.effect.content.crossfadeOrChange
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.basic.rememberMochiToastState
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.effect.glass.mochiBackdropSource
import ui.feice.mochi.effect.glass.rememberMochiBackdrop
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListDefaults
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSliderRow
import ui.feice.mochi.navigation.MochiCompactTitleScaffold
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.navigation.MochiNavHost
import ui.feice.mochi.navigation.MochiTabScaffold
import ui.feice.mochi.navigation.rememberMochiTabScaffoldState
import ui.feice.mochi.navigation.rememberMochiNavigator
import ui.feice.mochi.theme.ColorSchemeMode
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.ThemeController
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

private const val HomeRoute = "home"
private const val SettingsRoute = "settings"

private val ImportMimeTypes = arrayOf("text/plain", "text/*", "application/pdf", "application/epub+zip", "application/octet-stream")

private enum class RootTab { Home, Fanqie, Settings }

private fun rootTab(value: String?): RootTab = when (value) {
    RootTabFanqieValue -> RootTab.Fanqie
    RootTabSettingsValue -> RootTab.Settings
    else -> RootTab.Home
}

class PhoneMainActivity : ComponentActivity() {

    /** onResume（含从旧阅读页/官方缓存页返回）自增，用于只刷新本地进度。 */
    private val libraryRevision = mutableIntStateOf(1)

    private lateinit var fanqie: FanqieController
    private val requestedTab = mutableStateOf(RootTabHomeValue)
    private var tabRequestId by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        mochiEnableEdgeToEdge()
        super.onCreate(savedInstanceState)
        PhoneLibrary.ensurePhoneFontSize(this)
        // Controller 在 STARTED 之前创建，插件 ActivityResult 只注册一次；首次进入番茄才连接。
        fanqie = FanqieController(this)
        requestedTab.value = intent?.getStringExtra(ExtraRootTab) ?: RootTabHomeValue
        setContent {
            PhoneApp(
                revision = libraryRevision.intValue,
                fanqie = fanqie,
                requestedTab = requestedTab.value,
                requestId = tabRequestId,
                applyInitialTab = savedInstanceState == null,
                onRefreshLibrary = { libraryRevision.intValue++ },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        libraryRevision.intValue++
        fanqie.onHostResume()
    }

    override fun onPause() {
        fanqie.onHostPause()
        super.onPause()
    }

    override fun onDestroy() {
        fanqie.close()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedTab.value = intent.getStringExtra(ExtraRootTab) ?: RootTabHomeValue
        tabRequestId++
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::fanqie.isInitialized && fanqie.handleVolumeKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun PhoneApp(
    revision: Int,
    fanqie: FanqieController,
    requestedTab: String,
    requestId: Int,
    applyInitialTab: Boolean,
    onRefreshLibrary: () -> Unit,
) {
    ReadingAppTheme {
        val tabs = rememberMochiTabScaffoldState(rootTab(requestedTab).ordinal)
        val tab = RootTab.entries[tabs.selectedIndex.coerceIn(RootTab.entries.indices)]
        val homeNav = rememberMochiNavigator(HomeRoute)
        val fanqieNav = rememberMochiNavigator(FanqieRootRoute)
        val settingsNav = rememberMochiNavigator(SettingsRoute)
        val toast = rememberMochiToastState()
        val items = rememberRootTabItems()

        LaunchedEffect(requestId) {
            if (requestId > 0) {
                fanqieNav.popTo(0)
                tabs.select(rootTab(requestedTab).ordinal)
            }
        }
        LaunchedEffect(Unit) {
            if (applyInitialTab) tabs.select(rootTab(requestedTab).ordinal)
        }
        BackHandler(enabled = tab != RootTab.Home && !fanqieNav.canPop && !fanqieNav.isTransitioning) {
            tabs.select(RootTab.Home.ordinal)
        }
        var zeppBooks by remember { mutableStateOf(emptyList<PhoneBook>()) }
        val goHome: () -> Unit = {
            fanqieNav.popTo(0)
            tabs.select(RootTab.Home.ordinal)
        }
        ProvideMochiOverscroll {
            Box(Modifier.fillMaxSize()) {
                // The tab scaffold is the root route of the same navigator as grouped books.
                // Pushes cover it as one surface, so the library owns bar hiding and back order.
                fanqie.FanqieContent(nav = fanqieNav, onGoHome = goHome, rootContent = {
                    MochiTabScaffold(items = items, state = tabs, collapseOnScroll = false) { index ->
                        when (RootTab.entries[index]) {
                            RootTab.Home -> MochiNavHost(homeNav, Modifier.fillMaxSize()) { route ->
                                when (route) {
                                    "report" -> ReadingReportPage { homeNav.pop() }
                                    ZeppTransferRoute -> ZeppTransferPage(
                                        books = zeppBooks,
                                        onBack = { homeNav.pop() },
                                        onMessage = { toast.show(it) },
                                    )
                                    else -> LibraryPage(
                                        revision = revision,
                                        onMessage = { toast.show(it) },
                                        onReport = { homeNav.push("report") },
                                        onOpenZeppTransfer = { localTxt ->
                                            zeppBooks = localTxt
                                            homeNav.push(ZeppTransferRoute)
                                        },
                                    )
                                }
                            }
                            RootTab.Fanqie -> fanqie.GroupsPage(fanqieNav)
                            RootTab.Settings -> MochiNavHost(settingsNav, Modifier.fillMaxSize()) {
                                SettingsPage(onRefreshLibrary = onRefreshLibrary, onGoHome = goHome)
                            }
                        }
                    }
                })
                MochiToastHost(toast)
            }
        }
    }
}

@Composable
private fun LibraryPage(
    revision: Int,
    onMessage: (String) -> Unit,
    onReport: () -> Unit,
    onOpenZeppTransfer: (List<PhoneBook>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var filterIndex by rememberSaveable { mutableIntStateOf(0) }
    var sortIndex by rememberSaveable { mutableIntStateOf(0) }
    var books by remember { mutableStateOf(emptyList<PhoneBook>()) }
    var scanning by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var askedPermission by rememberSaveable { mutableStateOf(false) }
    var showImport by rememberSaveable { mutableStateOf(false) }
    var openZeppAfterImport by remember { mutableStateOf(false) }
    var showFilter by remember { mutableStateOf(false) }
    var showSort by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val filter = ShelfReadFilter.entries[filterIndex.coerceIn(ShelfReadFilter.entries.indices)]
    val sort = ShelfSort.entries[sortIndex.coerceIn(ShelfSort.entries.indices)]

    val reload: suspend () -> Unit = {
        scanning = true
        error = null
        try {
            books = withContext(Dispatchers.IO) { PhoneLibrary.scan(context) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            error = t.message ?: t.javaClass.simpleName
        } finally {
            scanning = false
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val name = runInterruptible(Dispatchers.IO) { PhoneLibrary.importBook(context, uri) }
                onMessage("已导入 $name")
                reload()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                onMessage("导入失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) onMessage("未授权存储：只显示 App 私有目录里的书")
        scope.launch { reload() }
    }

    LaunchedEffect(revision) {
        if (!askedPermission && !PhoneLibrary.hasPublicAccess(context)) {
            askedPermission = true
            permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        reload()
    }

    val visible = remember(books, query, filter, sort) {
        ShelfRules.localVisible(books, query, filter, sort)
    }
    val subtitle = if (scanning && books.isEmpty()) "正在扫描本机书籍…" else "本地书库，${visible.size}/${books.size} 本"
    LaunchedEffect(query, filter, sort) { gridState.scrollToItem(0) }

    val importSheet = rememberMochiSheetState(listOf(MochiSheetDetent.Medium))
    LaunchedEffect(showImport) { if (showImport) importSheet.show() else importSheet.hide() }

    ShelfGridScreen(
        title = "主页",
        subtitle = subtitle,
        actionLabel = "导入",
        actionNavId = "phone.home.import",
        onReport = onReport,
        onAction = { showImport = true },
        reserveBottomBar = true,
        state = gridState,
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "home-search") {
            MochiSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "按书名 / 作者筛选",
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }, key = "home-filter") {
            ShelfFilterSortCard(
                filter = filter,
                sort = sort,
                onFilterClick = { showFilter = true },
                onSortClick = { showSort = true },
            )
        }

        if (error != null) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "home-error") {
                MochiListSection(header = "扫描失败", footer = error) {
                    MochiListRow("无法读取书库", subtitle = error, destructive = true)
                    MochiListButton("重试", onClick = { scope.launch { reload() } })
                }
            }
        }
        if (scanning && books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "home-scanning") {
                MochiListSection {
                    MochiListRow("正在扫描本机书籍…", loading = true)
                }
            }
        }
        if (!scanning && error == null && books.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "home-empty") {
                Column(Modifier.fillMaxWidth()) {
                    MochiListSection(
                        header = "本机书库",
                        footer = "支持 TXT（UTF-8 / GBK）、EPUB、PDF。导入后会复制到 App 私有目录，卸载时一起删除。",
                    ) {
                        MochiListRow(
                            title = "还没有书",
                            subtitle = "点右上角「导入」选择文件，或放到 Download 目录后重新扫描",
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    MochiButton(
                        onClick = { showImport = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("导入书籍", style = MochiTheme.textStyles.bodyLarge)
                    }
                }
            }
        }
        if (books.isNotEmpty() && visible.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "home-no-match") {
                MochiListSection(header = "筛选结果", footer = "换个关键词，或把阅读状态改回「全部」。") {
                    MochiListRow("没有匹配的书", subtitle = "当前共 ${books.size} 本")
                }
            }
        }

        items(visible, key = { it.file.absolutePath }, contentType = { "local-book" }) { book ->
            ShelfBookCard(
                title = book.title,
                info = ShelfRules.localInfoText(book),
                onClick = { openBook(context, book.file, onMessage) },
            ) {
                LocalBookCover(
                    book = book,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ShelfRules.CoverAspect),
                )
            }
        }
    }

    val zeppBooks = remember(books) { books.filter { BookFormat.fromName(it.file.name) == BookFormat.TXT } }

    MochiSheet(state = importSheet, onDismiss = {
        showImport = false
        if (openZeppAfterImport) {
            openZeppAfterImport = false
            onOpenZeppTransfer(zeppBooks)
        }
    }) {
        MochiSheetHeader(
            "导入",
            actions = { MochiBarButton("关闭", onClick = { showImport = false }) },
        )
        MochiSheetContent {
            MochiListSection(
                footer = "官方缓存需要 root；没有 root 时会直接放弃，主程序不读取 Cookie 或账号文件。",
            ) {
                MochiListRow(
                    "导入本机书籍",
                    subtitle = "通过系统文件选择器复制到私有书库",
                    chevron = true,
                    onClick = {
                        showImport = false
                        importer.launch(ImportMimeTypes)
                    },
                )
                MochiListRow(
                    "导入官方番茄缓存（Root）",
                    subtitle = "只读官方 App 已下载的本地缓存",
                    chevron = true,
                    onClick = {
                        showImport = false
                        if (!openOfficialCache(context)) onMessage("缓存导入入口尚未就绪")
                    },
                )
                MochiListRow(
                    "重新扫描书库",
                    subtitle = "刷新新文件与阅读进度",
                    chevron = true,
                    onClick = {
                        showImport = false
                        if (!scanning) scope.launch { reload() }
                    },
                )
                MochiListRow("传书到 Zepp", subtitle = "扫码连接、发送 TXT 及管理手表已发书籍", chevron = true,
                    onClick = {
                        openZeppAfterImport = true
                        importSheet.hide()
                    })
            }
        }
    }

    ShelfChoiceSheet(
        visible = showFilter,
        title = "阅读状态",
        options = ShelfReadFilter.entries.map { it.label },
        selected = ShelfReadFilter.entries.indexOf(filter),
        onSelect = { filterIndex = it },
        onDismiss = { showFilter = false },
    )
    ShelfChoiceSheet(
        visible = showSort,
        title = "排序",
        options = ShelfSort.entries.map { it.label },
        selected = ShelfSort.entries.indexOf(sort),
        onSelect = { sortIndex = it },
        onDismiss = { showSort = false },
    )
}

@Suppress("DEPRECATION")
@Composable
private fun SettingsPage(
    onRefreshLibrary: () -> Unit,
    onGoHome: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(PhoneLibrary.PREFS, Context.MODE_PRIVATE) }
    var fontSize by remember {
        mutableIntStateOf(
            prefs.getInt(PhoneLibrary.FONT_SIZE, PhoneLibrary.PHONE_FONT_SIZE).coerceIn(12, 30),
        )
    }
    var lineSpacing by remember {
        mutableStateOf(ReadingAppearance.clampLineHeight(prefs.getFloat(ReadingAppearance.KEY_LINE_HEIGHT, ReadingAppearance.DEFAULT_LINE_HEIGHT)))
    }
    var paragraphSpacing by remember {
        mutableStateOf(ReadingAppearance.clampParagraphSpacing(prefs.getFloat(ReadingAppearance.KEY_PARAGRAPH_SPACING, ReadingAppearance.DEFAULT_PARAGRAPH_SPACING)))
    }
    var readingTheme by remember {
        mutableStateOf(ReadingAppearance.normalizeTheme(prefs.getString(ReadingAppearance.KEY_THEME, ReadingAppearance.DEFAULT_THEME)))
    }
    var appStyle by remember {
        mutableStateOf(AppAppearance.normalizeStyle(prefs.getString(AppAppearance.KEY_STYLE, AppAppearance.DEFAULT_STYLE)))
    }
    var scrollBlur by remember { mutableStateOf(prefs.getBoolean(AppAppearance.KEY_BLUR, AppAppearance.DEFAULT_BLUR)) }
    var volumePageTurn by remember {
        mutableStateOf(prefs.getBoolean(ReadingAppearance.KEY_VOLUME_PAGE_TURN, ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN))
    }
    var confirmGlass by rememberSaveable { mutableStateOf(false) }
    var autoSyncOnExit by remember {
        mutableStateOf(prefs.getBoolean(ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT, ReadingAppearance.DEFAULT_AUTO_SYNC_ON_EXIT))
    }
    val themeReveal = LocalAppThemeReveal.current
    val chooseStyle: (String) -> Unit = { next ->
        themeReveal.crossfadeOrChange {
            appStyle = next
            prefs.edit().putString(AppAppearance.KEY_STYLE, next).apply()
        }
    }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            when (key) {
                PhoneLibrary.FONT_SIZE -> fontSize = source.getInt(PhoneLibrary.FONT_SIZE, PhoneLibrary.PHONE_FONT_SIZE).coerceIn(12, 30)
                ReadingAppearance.KEY_LINE_HEIGHT -> lineSpacing = ReadingAppearance.clampLineHeight(source.getFloat(ReadingAppearance.KEY_LINE_HEIGHT, ReadingAppearance.DEFAULT_LINE_HEIGHT))
                ReadingAppearance.KEY_PARAGRAPH_SPACING -> paragraphSpacing = ReadingAppearance.clampParagraphSpacing(source.getFloat(ReadingAppearance.KEY_PARAGRAPH_SPACING, ReadingAppearance.DEFAULT_PARAGRAPH_SPACING))
                ReadingAppearance.KEY_THEME -> readingTheme = ReadingAppearance.normalizeTheme(source.getString(ReadingAppearance.KEY_THEME, ReadingAppearance.DEFAULT_THEME))
                AppAppearance.KEY_STYLE -> appStyle = AppAppearance.normalizeStyle(source.getString(AppAppearance.KEY_STYLE, AppAppearance.DEFAULT_STYLE))
                AppAppearance.KEY_BLUR -> scrollBlur = source.getBoolean(AppAppearance.KEY_BLUR, AppAppearance.DEFAULT_BLUR)
                ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT -> autoSyncOnExit = source.getBoolean(key, ReadingAppearance.DEFAULT_AUTO_SYNC_ON_EXIT)
                ReadingAppearance.KEY_VOLUME_PAGE_TURN -> volumePageTurn = source.getBoolean(ReadingAppearance.KEY_VOLUME_PAGE_TURN, ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull() ?: "未知"
    }
    val supportsScrollBlur = AppAppearance.usesBlur(true, Build.VERSION.SDK_INT)

    Box(Modifier.fillMaxSize()) {
        MochiLazyCompactTitleScaffold(
            title = "设置",
            subtitle = "阅读外观，书库",
        ) {
            item("settings-0") {
                MochiListSection(
                    header = "界面风格",
                    footer = "玻璃和滚动边缘模糊均需要 Android 13。阅读背景独立设置。",
                ) {
                    ThemedListPickerRow("风格", options = persistentListOf("纯色", "LiquidGlass"),
                        selectedIndex = if (appStyle == AppAppearance.LIQUID_GLASS) 1 else 0,
                        onSelect = { index ->
                            if (index == 1 && appStyle != AppAppearance.LIQUID_GLASS) confirmGlass = true
                            else if (index == 0) chooseStyle(AppAppearance.SOLID)
                        })
                    MochiListRow("滚动边缘模糊", trailing = {
                        MochiSwitch(checked = supportsScrollBlur && scrollBlur, enabled = supportsScrollBlur, onCheckedChange = { enabled ->
                            themeReveal.crossfadeOrChange {
                                scrollBlur = enabled
                                prefs.edit().putBoolean(AppAppearance.KEY_BLUR, enabled).apply()
                            }
                        })
                    })
                }
            }
            item("settings-1") {
                MochiListSection(
                    header = "正文字号",
                    footer = "当前 ${fontSize}sp，作用于阅读页；下次打开书生效。",
                ) {
                    MochiListSliderRow(
                        title = "字号",
                        valueText = "$fontSize sp",
                        value = fontSize.toFloat(),
                        onValueChange = {
                            val next = it.roundToInt().coerceIn(12, 30)
                            if (next != fontSize) {
                                fontSize = next
                                prefs.edit().putInt(PhoneLibrary.FONT_SIZE, next).apply()
                            }
                        },
                        valueRange = 12f..30f,
                        steps = 17,
                    )
                }
            }

            ReadingAppearanceSection.entries.forEach { appearanceSection ->
                item("reading-${appearanceSection.name}") {
                    ReaderAppearanceSections(
                        section = appearanceSection,
                        lineSpacing = lineSpacing,
                        paragraphSpacing = paragraphSpacing,
                        onParagraphSpacing = { requested ->
                            val next = ReadingAppearance.clampParagraphSpacing(requested)
                            paragraphSpacing = next
                            prefs.edit().putFloat(ReadingAppearance.KEY_PARAGRAPH_SPACING, next).apply()
                        },
                        readingTheme = readingTheme,
                        onLineSpacing = { requested ->
                            val next = ReadingAppearance.clampLineHeight(requested)
                            lineSpacing = next
                            prefs.edit().putFloat(ReadingAppearance.KEY_LINE_HEIGHT, next).apply()
                        },
                        onReadingTheme = { requested ->
                            val next = ReadingAppearance.normalizeTheme(requested)
                            readingTheme = next
                            prefs.edit().putString(ReadingAppearance.KEY_THEME, next).apply()
                        },
                    )
                }
            }
            item("settings-volume-turn") {
                MochiListSection(
                    header = "按键翻页",
                    footer = "开启后，在阅读界面按音量上键翻上一页、音量下键翻下一页；离开阅读界面恢复正常音量调节。",
                ) {
                    MochiListRow(
                        title = "音量键翻页",
                        trailing = {
                            MochiSwitch(checked = volumePageTurn, onCheckedChange = { enabled ->
                                volumePageTurn = enabled
                                prefs.edit().putBoolean(ReadingAppearance.KEY_VOLUME_PAGE_TURN, enabled).apply()
                            })
                        },
                    )
                }
            }
            item("settings-2") {
                ReaderSyncSection(autoSyncOnExit) { enabled ->
                    prefs.edit().putBoolean(ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT, enabled).apply()
                }
            }
            item("settings-library") {
                MochiListSection(
                    header = "书库",
                    footer = "卸载 App 会删除私有书库里的书，重要文件请保留原文件。",
                ) {
                    MochiListButton("返回主页并重新扫描", onClick = {
                        onRefreshLibrary()
                        onGoHome()
                    })
                }
            }

            item("settings-3") {
                MochiListSection(header = "关于") {
                    MochiListRow("版本", value = versionName)
                }
            }

        }
        MochiDialog(visible = confirmGlass, onDismissRequest = { confirmGlass = false },
            title = "启用 LiquidGlass？",
            message = "玻璃效果会增加 GPU 负载和耗电，可随时切回纯色。",
            icon = { MochiIonicon("warning") },
            actions = persistentListOf(
                MochiDialogAction("取消", role = MochiDialogActionRole.Cancel, onClick = { confirmGlass = false }),
                MochiDialogAction("启用", role = MochiDialogActionRole.Primary, onClick = {
                    confirmGlass = false
                    chooseStyle(AppAppearance.LIQUID_GLASS)
                }),
            ))
    }
}

/**
 * 与 MochiListPickerRow 外观一致，但恢复 Mochi 0.2.0 的弹出面板色（surfaceContainerHigh），
 * 避免 Mochi 0.3.0 浅色模式下默认纯白面板在纸黄/浅绿等阅读主题下显得突兀。
 */
@Composable
private fun ThemedListPickerRow(
    title: String,
    options: ImmutableList<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    enabled: Boolean = true,
) {
    val listColors = MochiListDefaults.colors()
    var expanded by remember { mutableStateOf(false) }
    val items = remember(options) { options.map(::MochiItem).toImmutableList() }
    MochiListRow(
        title = title,
        enabled = enabled,
        colors = listColors,
        trailing = {
            MochiDropdown(
                expanded = expanded,
                onExpandedChange = { expanded = it },
                items = items,
                onItemClick = onSelect,
                enabled = enabled,
                selectedIndex = selectedIndex,
                colors = MochiDropdownDefaults.dropdownColors(
                    buttonColor = MochiDefaults.fill().compositeOver(MochiDefaults.groupedContainer()),
                    buttonContentColor = listColors.content,
                    panelColor = MochiTheme.colorScheme.surfaceContainerHigh,
                ),
                behavior = MochiDropdownDefaults.behavior(align = MochiAlign.End),
                buttonPadding = PaddingValues(horizontal = 12.dp),
                buttonMinHeight = 34.dp,
            ) {
                val label = options.getOrNull(selectedIndex).orEmpty()
                MochiBlurText(
                    text = label,
                    style = MochiTheme.textStyles.body,
                    maxLines = 1,
                )
                Spacer(Modifier.width(6.dp))
                PickerUpDownChevrons(tint = listColors.secondary)
            }
        },
    )
}

@Composable
private fun PickerUpDownChevrons(tint: androidx.compose.ui.graphics.Color) {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val up = Path().apply {
            moveTo(w * 0.24f, h * 0.36f)
            lineTo(w * 0.50f, h * 0.14f)
            lineTo(w * 0.76f, h * 0.36f)
        }
        val down = Path().apply {
            moveTo(w * 0.24f, h * 0.64f)
            lineTo(w * 0.50f, h * 0.86f)
            lineTo(w * 0.76f, h * 0.64f)
        }
        drawPath(up, color = tint, style = stroke)
        drawPath(down, color = tint, style = stroke)
    }
}

private fun openBook(context: Context, file: File, onMessage: (String) -> Unit) {
    val activity = if (BookFormat.fromName(file.name) == BookFormat.PDF) {
        PdfReaderActivity::class.java
    } else {
        PhoneReaderActivity::class.java
    }
    val intent = Intent(context, activity).putExtra(PhoneReaderActivity.EXTRA_PATH, file.absolutePath)
    try {
        context.startActivity(intent)
    } catch (t: Throwable) {
        onMessage("无法打开：${t.message ?: t.javaClass.simpleName}")
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
