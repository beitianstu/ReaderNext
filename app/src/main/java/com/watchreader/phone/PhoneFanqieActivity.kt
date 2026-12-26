package com.watchreader.phone

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import com.watchreader.Book
import com.watchreader.ReaderView
import com.watchreader.fanqie.ChapterPosition
import com.watchreader.fanqie.ReaderPlugin.BookDetails
import com.watchreader.fanqie.ReaderPlugin.BookInfo
import com.watchreader.fanqie.ReaderPlugin.ChapterContent
import com.watchreader.fanqie.ReaderPlugin.ChapterInfo
import com.watchreader.fanqie.ReaderPlugin.Comment
import com.watchreader.fanqie.ReaderPlugin.Paragraph
import com.watchreader.fanqie.ReaderPlugin.ReadingProgress
import com.watchreader.fanqie.ReaderPlugin.ShelfGroup
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ui.feice.mochi.basic.MochiBarButton
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import kotlinx.collections.immutable.persistentListOf
import androidx.compose.ui.text.font.FontWeight
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetDetent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.MochiToastHost
import ui.feice.mochi.basic.Text
import ui.feice.mochi.basic.rememberMochiToastState
import ui.feice.mochi.effect.glass.LocalMochiBackdrop
import ui.feice.mochi.effect.glass.rememberMochiBarBackdrop
import ui.feice.mochi.effect.overscroll.ProvideMochiOverscroll
import ui.feice.mochi.list.MochiListButton
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSliderRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.list.MochiListSectionHeader
import ui.feice.mochi.list.MochiListSectionFooter
import ui.feice.mochi.shape.MochiRoundedRectangle
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiCompactTitleScaffold
import ui.feice.mochi.navigation.MochiNavHost
import ui.feice.mochi.navigation.MochiNavigator
import ui.feice.mochi.navigation.rememberMochiNavigator
import ui.feice.mochi.theme.ColorSchemeMode
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme
import ui.feice.mochi.theme.ThemeController
import ui.feice.mochi.utils.mochiEnableEdgeToEdge

private const val RouteShelf = "shelf"
private const val RouteGroupPrefix = "group/"
private const val RouteSearch = "search"

/** 主壳创建番茄标签导航器时使用的根路由。 */
internal const val FanqieRootRoute = RouteShelf
private const val RouteBook = "book"
private const val RouteToc = "toc"
private const val RouteReader = "reader"
private const val RouteParagraphs = "paragraphs"
private const val RouteComments = "comments"
private const val RouteCompose = "compose"
private const val RouteCover = "cover"
private const val RouteDownload = "download"
private const val RouteAccount = "account"
private const val RouteFanqieDisplay = "fanqie-display"
private const val RouteFanqieSeek = "fanqie-seek"
private const val SearchNav = "fanqie.search"
private const val GroupTtlMs = 12L * 60 * 60 * 1000

private enum class ChapterEntry { Resume, FirstPage, LastPage }
private data class ChapterFailure(val message: String, val link: String?, val retry: () -> Unit)

/**
 * 番茄业务控制器：由 PhoneMainActivity 持有，走同一个主壳导航。
 * 只经 [FanqieSession] 调用既有插件接口，host 不接触 Cookie。
 * 旧 PhoneFanqieActivity 现在只是重定向到主壳的兼容入口。
 */
internal class FanqieController(private val host: ComponentActivity) : ContextWrapper(host) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val progressLifetime = SupervisorJob()
    private val progressScope = CoroutineScope(progressLifetime + Dispatchers.Main.immediate)
    private lateinit var session: FanqieSession
    private lateinit var prefs: SharedPreferences
    private var destroyed = false

    private val meter = ReadingHistory.meter(host)
    private var controlsVisible by mutableStateOf(false)
    private var showToc by mutableStateOf(false)
    private var chapterStart by mutableStateOf(true)
    private var connecting by mutableStateOf(false)
    private var loggedIn by mutableStateOf(false)
    private var fatal by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var notice by mutableStateOf("")
    private var shelfError by mutableStateOf<String?>(null)

    private var groups by mutableStateOf<List<ShelfGroup>>(emptyList())
    private var groupId by mutableStateOf("")
    private var shelf by mutableStateOf<List<BookInfo>>(emptyList())
    private var shelfNext by mutableStateOf("")
    private var shelfMore by mutableStateOf(false)

    private var shelfFilter by mutableStateOf(ShelfReadFilter.All)
    private var shelfSort by mutableStateOf(ShelfSort.Default)
    private var progressById by mutableStateOf<Map<String, ReadingProgress>>(emptyMap())
    private var progressKnownIds by mutableStateOf<Set<String>>(emptySet())
    private var shelfProgressJob: Job? = null
    /** 换账号后自增，让封面/进度状态整体失效，避免跨账号残留。 */
    private var sessionRevision by mutableIntStateOf(0)

    private var keyword by mutableStateOf("")
    private var searchResults by mutableStateOf<List<BookInfo>>(emptyList())
    private var searchNext by mutableStateOf("")
    private var searchMore by mutableStateOf(false)
    private var searched by mutableStateOf(false)

    private var selected by mutableStateOf<BookInfo?>(null)
    private var details by mutableStateOf<BookDetails?>(null)
    private var detailsLoading by mutableStateOf(false)
    private var detailsError by mutableStateOf<String?>(null)
    private var chapters by mutableStateOf<List<ChapterInfo>>(emptyList())
    private var bookLoading by mutableStateOf(false)
    private var bookLoadError by mutableStateOf<String?>(null)
    private var coverThumb by mutableStateOf<Bitmap?>(null)
    private var bookLoadJob: Job? = null
    private var coverThumbJob: Job? = null
    private var bookLoadToken = 0
    private var progressSyncToken = 0
    private var pendingReadBookId = ""
    private var chapterIndex by mutableIntStateOf(0)
    private var chapter by mutableStateOf<ChapterContent?>(null)
    private var chapterBook by mutableStateOf<Book?>(null)
    private var readerOffset by mutableIntStateOf(0)
    private var readerPercent by mutableIntStateOf(0)
    private var chapterLoading by mutableStateOf(false)
    private var chapterFailure by mutableStateOf<ChapterFailure?>(null)
    private var chapterRequest = 0
    private var syncStatus by mutableStateOf("尚未同步")
    private var resumeProgress by mutableStateOf<ReadingProgress?>(null)
    private var progressChapterId by mutableStateOf("")
    private var hasKnownProgress by mutableStateOf(false)
    private var lastTimestamp = 0L
    private var chapterAccount = ""
    private var readerActive = false
    private data class ExitPosition(val account: String, val book: String, val item: String, val offset: Int, val timestamp: Long, val upload: Boolean)
    private var lastExit: ExitPosition? = null
    /** 本章准备恢复到的偏移；用来挡掉 setBook 首次回调的 0 偏移，避免覆盖云端进度。 */
    private var restoreAnchor = 0
    /** 跨章方向是一次性落点，收到真实页面后再恢复为普通位置恢复。 */
    private var chapterEntry = ChapterEntry.Resume

    private var paragraph by mutableStateOf<Paragraph?>(null)
    private var inlineCommentSheetVisible by mutableStateOf(false)
    private var inlineCommentParagraph by mutableStateOf<Paragraph?>(null)
    private var inlineComposeMode by mutableStateOf(false)
    private var chapterCommentCounts by mutableStateOf<Map<Int, Int>>(emptyMap())
    private var commentsJob: Job? = null
    private var commentsLoading by mutableStateOf(false)
    private var commentsError by mutableStateOf<String?>(null)
    private var comments by mutableStateOf<List<Comment>>(emptyList())
    private var commentsNext by mutableStateOf("")
    private var commentsMore by mutableStateOf(false)
    private var draft by mutableStateOf("")
    private var confirming by mutableStateOf(false)
    private var publishing by mutableStateOf(false)
    private var publishError by mutableStateOf<String?>(null)

    private var cover by mutableStateOf<Bitmap?>(null)
    private var coverError by mutableStateOf<String?>(null)

    private var downloading by mutableStateOf(false)
    private var downloadDone by mutableIntStateOf(0)
    private var downloadTotal by mutableIntStateOf(0)
    private var downloadThreads by mutableIntStateOf(3)
    private var downloadFiles by mutableStateOf<Map<String, File>>(emptyMap())
    private var downloadCheckToken = 0
    private var downloadError by mutableStateOf<String?>(null)
    private var downloadBookId by mutableStateOf("")
    private var downloadScopeKey = ""
    private var downloadStates by mutableStateOf<Map<String, BookStatus>>(emptyMap())
    private val cancelDownload = java.util.concurrent.atomic.AtomicBoolean(false)

    private var pendingRoute by mutableStateOf<String?>(null)
    private var currentRoute by mutableStateOf(RouteShelf)
    private var fontSize by mutableIntStateOf(18)
    private var fontFamily by mutableStateOf("sans-serif")
    private var lineSpacing by mutableStateOf(ReadingAppearance.DEFAULT_LINE_HEIGHT)
    private var paragraphSpacing by mutableStateOf(ReadingAppearance.DEFAULT_PARAGRAPH_SPACING)
    private var readingTheme by mutableStateOf(ReadingAppearance.DEFAULT_THEME)
    private var pageAnimation by mutableStateOf(ReadingAppearance.DEFAULT_ANIMATION)
    private var volumePageTurn by mutableStateOf(ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN)
    private var autoSyncOnExit by mutableStateOf(ReadingAppearance.DEFAULT_AUTO_SYNC_ON_EXIT)
    private val syncPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
        if (key == ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT) {
            autoSyncOnExit = source.getBoolean(key, ReadingAppearance.DEFAULT_AUTO_SYNC_ON_EXIT)
            if (!autoSyncOnExit) syncJob?.cancel()
        }
    }
    private var formattingDisplay = false
    private var displayAnchor = 0
    private var restoringReader = false
    private var pageTurnSerial by mutableIntStateOf(0)
    private var pageTurnForward by mutableStateOf(true)
    private var lastAnimatedPage = -1
    private var currentReader: ReaderView? = null
    private var syncJob: Job? = null

    private val snapshotStore = FanqieSnapshotStore(host)
    private val savedShelfStore = SavedShelfStore(host)
    private var savedShelf by mutableStateOf<SavedShelf?>(null)
    private var addingBook by mutableStateOf<BookInfo?>(null)
    private var savingShelf by mutableStateOf(false)
    private var savingShelfError by mutableStateOf<String?>(null)
    private var snapshotScopeKey by mutableStateOf("")
    private var snapshotSavedAt by mutableStateOf(0L)
    private var snapshotLoaded by mutableStateOf(false)
    private var previewById by mutableStateOf<Map<String, List<BookInfo>>>(emptyMap())
    // Metadata only: image completion updates its own cell, not the entire grid.
    private var coverUrls: Map<String, String> = emptyMap()
    private var started by mutableStateOf(false)
    private var bootstrapped = false
    private var awaitingBootstrap = false
    private val groupCache = LinkedHashMap<String, GroupCache>()
    private var loadingGroupId = ""
    private var persistJob: Job? = null

    private val pluginLauncher = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (awaitingBootstrap) {
            awaitingBootstrap = false
            connecting = false
            bootstrapped = result.resultCode == Activity.RESULT_OK
            if (bootstrapped) connectAndLoad() else fatal = "插件连接未完成，请重试"
        } else if (result.resultCode == Activity.RESULT_OK) {
            connectAndLoad()
        } else notice = "未修改插件账号"
    }

    init {
        prefs = host.getSharedPreferences(PhoneLibrary.PREFS, Context.MODE_PRIVATE)
        readAppearancePreferences()
        prefs.registerOnSharedPreferenceChangeListener(syncPreferenceListener)
        downloadThreads = prefs.getInt("downloadThreads", 3).coerceIn(1, 64)
        session = FanqieSession(host)
    }

    private data class GroupCache(
        val books: List<BookInfo>,
        val next: String,
        val more: Boolean,
        val fetchedAt: Long,
    )

    @Composable
    internal fun FanqieContent(nav: MochiNavigator, rootContent: (@Composable () -> Unit)? = null, onGoHome: () -> Unit) {
        val toast = rememberMochiToastState()
        val reading = nav.current == RouteReader && !controlsVisible && !showToc && !inlineCommentSheetVisible &&
            !chapterLoading && chapterFailure == null && chapter != null && chapterBook != null
        LaunchedEffect(reading) { meter.visible(reading) }
        ReadingSystemBars(nav.current == RouteReader && !controlsVisible)
        LaunchedEffect(Unit) { ensureStarted() }
        LaunchedEffect(sessionRevision) {
            addingBook = null
            invalidateChapterRequest()
            val directoryPending = chapters.isEmpty() && bookLoadJob?.isActive == true
            val detailsPending = detailsLoading
            if (bookLoading || detailsPending || bookLoadJob?.isActive == true || coverThumbJob?.isActive == true) {
                cancelBookLoad()
                if (directoryPending) bookLoadError = "账号状态已变化，请重试"
                if (detailsPending) detailsError = "账号状态已变化，请重试"
            }
            progressSyncToken++
            if (selected != null) {
                resumeProgress = null
                progressChapterId = ""
                hasKnownProgress = false
                syncStatus = "账号状态已变化，请重新同步"
            }
        }
        LaunchedEffect(nav.current) {
            val previous = currentRoute
            currentRoute = nav.current
            if (previous != nav.current) invalidateChapterRequest()
            if (previous == RouteBook && nav.current != RouteBook &&
                nav.current != RouteCover && nav.current != RouteToc
            ) cancelBookLoad()
            if (nav.current != RouteFanqieDisplay) endDisplayFormatting()
        }
        LaunchedEffect(nav.current, nav.isTransitioning, loggedIn) {
            // 等返回动画结束，再按最新进度重排或筛掉书卡。
            if (!nav.isTransitioning && loggedIn &&
                (nav.current == RouteShelf || nav.current.startsWith(RouteGroupPrefix))
            ) refreshShelfProgress()
        }
        androidx.activity.compose.BackHandler(nav.current == RouteReader && controlsVisible && !inlineCommentSheetVisible) { controlsVisible = false }

        LaunchedEffect(pendingRoute) {
            val target = pendingRoute ?: return@LaunchedEffect
            pendingRoute = null
            if (target == RouteToc) {
                showToc = true
            } else if (nav.current != target) {
                nav.push(target)
            }
        }
        LaunchedEffect(notice) {
            if (notice.isNotEmpty()) {
                toast.show(notice)
                notice = ""
            }
        }

        MochiNavHost(nav, Modifier.fillMaxSize(), windowGlass = false) { route ->
            when {
                route == RouteShelf -> if (rootContent != null) rootContent() else GroupsPage(nav)
                route.startsWith(RouteGroupPrefix) -> GroupPage(nav, route.removePrefix(RouteGroupPrefix))
                route == RouteSearch -> SearchPage(nav)
                route == RouteBook -> BookPage(nav)
                route == RouteToc -> TocPage(nav)
                route == RouteReader -> ReaderRoute(nav)
                route == RouteParagraphs -> ParagraphPage(nav)
                route == RouteComments -> CommentsPage(nav)
                route == RouteCompose -> ComposePage(nav)
                route == RouteCover -> CoverPage(nav)
                route == RouteDownload -> DownloadPage(nav)
                route == RouteAccount -> AccountPage(nav, onGoHome)
                route == RouteFanqieDisplay -> DisplayPage(nav)
                route == RouteFanqieSeek -> SeekPage(nav)
                else -> GroupsPage(nav)
            }
        }
        MochiToastHost(toast)
        val failure = chapterFailure
        MochiDialog(
            visible = failure != null,
            onDismissRequest = { chapterFailure = null },
            title = "章节加载失败",
            message = failure?.message.orEmpty(),
            actions = persistentListOf(
                MochiDialogAction("取消", role = MochiDialogActionRole.Cancel, onClick = { chapterFailure = null }),
                MochiDialogAction("重试", role = MochiDialogActionRole.Primary, onClick = {
                    if (failure != null && chapterFailure === failure) failure.retry()
                }),
            ).let { actions ->
                val link = failure?.link
                if (link == null) actions else actions.add(MochiDialogAction("在番茄官网打开本章", onClick = {
                    if (chapterFailure === failure) {
                        chapterFailure = null
                        openOfficialPage(link)
                    }
                }))
            },
        )
        ReaderChapterSheet(showToc, selected?.title.orEmpty(), chapters.map { it.title }, chapterIndex,
            onPick = { openChapter(it) }, onDismiss = { showToc = false })
        addingBook?.let { book ->
            val saved = savedShelf
            if (saved != null) key(book.id, saved.snapshot.scopeKey) {
                val choices = (listOf(SavedShelf.DefaultGroup) +
                    groups.filter { it.id.isNotBlank() }.map { CachedGroup(it.id, it.name, it.count) } +
                    saved.snapshot.groups).distinctBy { it.id }
                SavedShelfSheet(book, choices, saved.memberships(book.id), savingShelf, savingShelfError,
                    onSave = { groups, onSaved -> saveToShelf(book, groups, onSaved) },
                    onDismiss = { addingBook = null })
            }
        }
    }

    // ---------------- 书架 / 搜索 ----------------

    private suspend fun refreshShelfProgress() {
        if (!loggedIn || !currentRoute.startsWith(RouteGroupPrefix)) return
        val id = currentRoute.removePrefix(RouteGroupPrefix)
        val ids = (groupCache[id]?.books.orEmpty() + savedShelf?.books(id).orEmpty()).map { it.id }.distinct()
        if (ids.isEmpty()) return
        val revision = sessionRevision
        val fresh = session.progressMap(ids)
        if (revision != sessionRevision) return
        progressById = (progressById - ids.toSet()) + fresh
        progressKnownIds = session.progressKnownIds()
    }

    private fun ensureStarted() {
        if (started) return
        started = true
        scope.launch {
            if (!snapshotLoaded) {
                val snapshot = withContext(Dispatchers.IO) { snapshotStore.loadLast() }
                if (snapshot != null) applySnapshot(snapshot) else snapshotLoaded = true
            }
            connectAndLoad()
        }
    }

    @Composable
    internal fun GroupsPage(nav: MochiNavigator) {
        val gridState = rememberLazyGridState()
        val coverUrlFor = remember { { id: String -> coverUrls[id] } }
        val loadPreview = loggedIn && nav.current == RouteShelf && !nav.isTransitioning
        val realGroups = remember(groups, savedShelf) { savedShelf?.groups(groups) ?: groups.filter { it.id.isNotBlank() } }
        val total = remember(realGroups) { realGroups.sumOf { maxOf(0, it.count) } }
        val subtitle = when {
            connecting -> if (loggedIn) "账号已保存，正在更新书架…" else "正在连接插件…"
            fatal != null -> if (loggedIn) "账号已保存，读取失败" else "连接失败"
            shelfError != null -> "账号已保存，书架待更新"
            !loggedIn -> "未连接账号"
            else -> if (realGroups.any { it.count < 0 }) "${realGroups.size} 组，含本机添加" else "${realGroups.size} 组，$total 本"
        }
        ShelfGridScreen(
            title = "番茄",
            subtitle = subtitle,
            actionLabel = "搜索",
            actionNavId = SearchNav,
            onAction = { nav.push(RouteSearch) },
            reserveBottomBar = true,
            state = gridState,
        ) {
            if (!snapshotLoaded) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-snapshot-loading") {
                    MochiListSection { MochiListRow("正在读取本地书架快照…", loading = true) }
                }
            }
            if (connecting) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-connecting") {
                    MochiListSection { MochiListRow(if (loggedIn) "账号已恢复，正在更新书架…" else "正在连接番茄插件…", loading = true) }
                }
            }
            if (fatal != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-error") {
                    MochiListSection(header = if (loggedIn) "读取失败" else "连接失败", footer = fatal) {
                        MochiListRow("无法读取番茄数据", subtitle = fatal, destructive = true)
                        MochiListButton("重试", onClick = { retryConnection() })
                    }
                }
            }
            if (shelfError != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-shelf-error") {
                    MochiListSection(header = "书架更新失败", footer = "账号仍在插件内加密保存，已有书架可继续查看。") {
                        MochiListRow("暂时无法更新书架", subtitle = shelfError, destructive = true)
                        MochiListButton("重试更新书架", onClick = { refreshGroups() })
                        MochiListButton("打开账号设置", onClick = { openPluginSetup() })
                    }
                }
            }
            if (!connecting && fatal == null && !loggedIn) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-account") {
                    MochiListSection(
                        header = "账号",
                        footer = "账号只保存在插件里；主程序不读取 Cookie。",
                    ) {
                        MochiListRow("尚未导入番茄账号", subtitle = "先在插件设置里导入 Cookie")
                        MochiListButton("打开插件账号设置", onClick = { openPluginSetup() })
                    }
                }
            }
            if (groups.isNotEmpty() || (loggedIn && fatal == null)) {
                if (realGroups.isEmpty() && !busy) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-groups-empty") {
                        MochiListSection(
                            header = "分组",
                            footer = "插件没有返回可用分组；没有数据时不伪造分类。",
                        ) {
                            MochiListRow("暂无分组", subtitle = "点下方「刷新分组」重新读取")
                        }
                    }
                }
                groupsGrid(realGroups, nav, loadPreview, coverUrlFor)
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-footer") {
                    MochiListSection(
                        header = "账号与刷新",
                        footer = if (busy) "正在刷新…" else "书架会自动保存；需要更新时可手动刷新。",
                    ) {
                        MochiListRow(
                            title = "番茄账号",
                            subtitle = if (loggedIn) "已连接，账号由插件保管" else "未连接，打开插件设置",
                            chevron = true,
                            onClick = { nav.push(RouteAccount) },
                        )
                        MochiListRow(
                            title = "刷新分组",
                            subtitle = "更新分组与数量，不清空已加载书",
                            chevron = true,
                            onClick = { refreshGroups() },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun GroupPage(nav: MochiNavigator, id: String) {
        val currentGroup = remember(id, groups, savedShelf) {
            (savedShelf?.groups(groups) ?: groups).firstOrNull { it.id == id }
        }
        val gridState = rememberLazyGridState()
        val gridBackdrop = if (MochiTheme.materials.bar != null) rememberMochiBarBackdrop() else null
        val coverUrlFor = remember { { bookId: String -> coverUrls[bookId] } }
        val cloudBooks = if (groupId == id) shelf else groupCache[id]?.books.orEmpty()
        val hasMore = if (groupId == id) shelfMore else groupCache[id]?.more ?: false
        val groupBooks = remember(id, cloudBooks, savedShelf) { savedShelf?.mergeBooks(id, cloudBooks) ?: cloudBooks }
        val shelfItems = remember(groupBooks, progressById, progressKnownIds) {
            groupBooks.map { book -> FanqieShelfItem(book, progressById[book.id], book.id in progressKnownIds) }
        }
        val displayed = remember(shelfItems, shelfFilter, shelfSort) {
            ShelfRules.fanqieVisible(shelfItems, shelfFilter, shelfSort)
        }
        var showFilter by remember { mutableStateOf(false) }
        var showSort by remember { mutableStateOf(false) }
        LaunchedEffect(id, snapshotLoaded, loggedIn, currentGroup != null) {
            if (snapshotLoaded) activateGroup(id)
        }
        val subtitle = buildString {
            if (currentGroup != null && currentGroup.count >= 0) append("共 ").append(currentGroup.count).append(" 本")
            if (savedShelf?.snapshot?.groupBooks?.get(id)?.isNotEmpty() == true) {
                if (isNotEmpty()) append("，")
                append("含本机添加")
            }
            if (hasMore) {
                if (isNotEmpty()) append("，")
                append("已加载 ").append(cloudBooks.size)
            }
        }.ifEmpty { "分组" }

        ShelfGridScreen(
            title = currentGroup?.name ?: "分组",
            subtitle = subtitle,
            onBack = { nav.pop() },
            actionLabel = "筛选",
            actionNavId = "fanqie.group.filter",
            onAction = { showFilter = true },
            reserveBottomBar = false,
            state = gridState,
            titleBackdrop = gridBackdrop,
        ) {
            if (currentGroup == null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-group-missing") {
                    MochiListSection(header = "分组", footer = "快照里没有这个分组，返回分组列表刷新。") {
                        MochiListRow("分组不存在")
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-group-filter") {
                ShelfFilterSortCard(
                    filter = shelfFilter,
                    sort = shelfSort,
                    onFilterClick = { showFilter = true },
                    onSortClick = { showSort = true },
                )
            }
            if (fatal != null) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-group-error") {
                    MochiListSection(header = "读取失败", footer = fatal) {
                        MochiListRow("无法加载该分组", subtitle = fatal, destructive = true)
                        MochiListButton("重试", onClick = { scope.launch { loadGroup(id, reset = true) } })
                    }
                }
            }
            if (busy && groupBooks.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-group-loading") {
                    MochiListSection { MochiListRow("正在加载该分组…", loading = true) }
                }
            }
            if (!busy && fatal == null && groupBooks.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-books-empty") {
                    MochiListSection(header = "该分组") {
                        MochiListRow("这个分组还没有书", subtitle = "返回分组或刷新重试")
                    }
                }
            }
            if (groupBooks.isNotEmpty() && displayed.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-no-match") {
                    MochiListSection(header = "筛选结果", footer = "把阅读状态改回「全部」可看全部已加载书。") {
                        MochiListRow("没有符合条件的书", subtitle = "当前共 ${groupBooks.size} 本")
                    }
                }
            }
            bookGrid(displayed, coverUrlFor) { book -> openBook(book, readNow = false) }
            if (hasMore) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "fanqie-more") {
                    MochiButton(
                        onClick = { scope.launch { loadGroup(id, reset = false) } },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) {
                        Text(if (busy) "加载中…" else "加载更多", style = MochiTheme.textStyles.bodyLarge)
                    }
                }
            }
        }
        CompositionLocalProvider(LocalMochiBackdrop provides gridBackdrop) {
            ShelfChoiceSheet(
                visible = showFilter,
                title = "阅读状态",
                options = ShelfReadFilter.entries.map { it.label },
                selected = ShelfReadFilter.entries.indexOf(shelfFilter),
                onSelect = { shelfFilter = ShelfReadFilter.entries[it] },
                onDismiss = { showFilter = false },
            )
            ShelfChoiceSheet(
                visible = showSort,
                title = "排序",
                options = ShelfSort.entries.map { it.label },
                selected = ShelfSort.entries.indexOf(shelfSort),
                onSelect = { shelfSort = ShelfSort.entries[it] },
                onDismiss = { showSort = false },
            )
        }
    }

    private fun LazyGridScope.groupsGrid(groups: List<ShelfGroup>, nav: MochiNavigator, loadPreview: Boolean,
                                         coverUrlFor: (String) -> String?) {
        items(groups, key = { "fanqie.group.${it.id}" }, contentType = { "fanqie-group" }) { group ->
            val cloudPreview = previewById[group.id].orEmpty()
            val preview = remember(group.id, cloudPreview, savedShelf) {
                savedShelf?.preview(group.id, cloudPreview) ?: ShelfRules.previewOf(cloudPreview)
            }
            ShelfGroupCard(
                group = group,
                session = session,
                preview = preview,
                coverUrlFor = coverUrlFor,
                revision = sessionRevision,
                // 分组和书卡都会随书架数据移动，侧推的退场不依赖卡片坐标。
                onClick = { nav.push(RouteGroupPrefix + group.id) },
                loadPreview = loadPreview,
                onVisible = { ensurePreview(group.id) },
                onCoverUrl = { bookId, url -> rememberCover(bookId, url) },
            )
        }
    }

    private fun LazyGridScope.bookGrid(
        entries: List<FanqieShelfItem>,
        coverUrlFor: (String) -> String?,
        onOpen: (BookInfo) -> Unit,
    ) {
        items(entries, key = { it.book.id }, contentType = { "fanqie-book" }) { item ->
            ShelfBookCard(
                title = item.book.title,
                info = ShelfRules.fanqieInfoText(item),
                onClick = { onOpen(item.book) },
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(ShelfRules.CoverAspect)) {
                    FanqieCoverImage(
                        session = session,
                        book = item.book,
                        revision = sessionRevision,
                        modifier = Modifier.fillMaxSize(),
                        knownUrlProvider = { coverUrlFor(item.book.id) },
                        shape = MochiTheme.shapes.medium,
                        onUrl = { url -> rememberCover(item.book.id, url) },
                    )
                }
            }
        }
    }

    private fun activateGroup(id: String) {
        if (groupId != id) {
            groupId = id
            val cached = groupCache[id]
            shelf = cached?.books.orEmpty()
            shelfNext = cached?.next.orEmpty()
            shelfMore = cached?.more ?: false
        }
        if (groups.none { it.id == id }) {
            shelf = emptyList()
            shelfMore = false
            shelfNext = ""
            fatal = null
            scope.launch { cacheShelfProgress(savedShelf?.books(id).orEmpty()) }
            return
        }
        val cached = groupCache[id]
        if (cached != null) scope.launch { cacheShelfProgress(cached.books) }
        if (cached == null || System.currentTimeMillis() - cached.fetchedAt > GroupTtlMs) {
            scope.launch { loadGroup(id, reset = true) }
        }
    }

    private suspend fun loadGroup(id: String, reset: Boolean) {
        if (!loggedIn) return
        if (groups.none { it.id == id }) return
        if (loadingGroupId == id) return
        loadingGroupId = id
        val revision = sessionRevision
        busy = true
        if (reset) fatal = null
        val old = groupCache[id]
        try {
            val cursor = if (reset) "" else old?.next.orEmpty()
            val page = session.shelf(id, cursor)
            if (revision != sessionRevision) return
            val merged = if (reset) {
                ShelfMerge.mergeBooks(old?.books.orEmpty(), page.items)
            } else {
                ShelfMerge.appendBooks(old?.books.orEmpty(), page.items)
            }
            val fetchedAt = System.currentTimeMillis()
            groupCache[id] = GroupCache(merged, page.next, page.more, fetchedAt)
            if (groupId == id) {
                shelf = merged
                shelfNext = page.next
                shelfMore = page.more
            }
            if (previewById[id].isNullOrEmpty() && merged.isNotEmpty()) {
                previewById = previewById + (id to merged.take(4))
            }
            cacheShelfProgress(merged)
            persistSnapshot()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (groupId == id) fatal = FanqieSession.errorText(t) else notice = FanqieSession.errorText(t)
        } finally {
            if (loadingGroupId == id) loadingGroupId = ""
            busy = false
        }
    }

    private suspend fun ensurePreview(groupId: String) {
        if (!loggedIn || previewById.containsKey(groupId) || groups.none { it.id == groupId }) return
        val revision = sessionRevision
        try {
            val books = groupCache[groupId]?.books?.take(4) ?: session.preview(groupId)
            if (revision == sessionRevision && groups.any { it.id == groupId }) {
                previewById = previewById + (groupId to books)
                persistSnapshot()
            }
        } catch (t: Exception) {
            if (t is CancellationException) throw t
        }
    }

    private fun refreshGroups() {
        scope.launch {
            if (!loggedIn) {
                connectAndLoad()
                return@launch
            }
            busy = true
            fatal = null
            shelfError = null
            try {
                refreshGroupsNow()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                shelfError = FanqieSession.errorText(t)
            } finally {
                busy = false
            }
        }
    }

    private fun applySnapshot(snapshot: ShelfSnapshot) {
        snapshotScopeKey = snapshot.scopeKey
        snapshotSavedAt = snapshot.savedAt
        groups = snapshot.groups.map { ShelfGroup(it.id, it.name, it.count) }
        groupCache.clear()
        snapshot.groupBooks.forEach { (id, books) ->
            groupCache[id] = GroupCache(
                books = books.map { BookInfo(it.id, it.title, it.author) },
                next = snapshot.groupNext[id].orEmpty(),
                more = snapshot.groupMore[id] ?: false,
                fetchedAt = snapshot.groupFetchedAt[id] ?: 0L,
            )
        }
        previewById = snapshot.previews.mapValues { (_, books) ->
            books.map { BookInfo(it.id, it.title, it.author) }
        }
        coverUrls = snapshot.coverUrls
        snapshot.coverUrls.forEach { (id, url) -> session.rememberCoverUrl(id, url) }
        snapshotLoaded = true
    }

    private fun persistSnapshot(markGroups: Boolean = false) {
        if (snapshotScopeKey.isEmpty()) return
        if (markGroups) snapshotSavedAt = System.currentTimeMillis()
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(500)
            val snapshot = buildSnapshot() ?: return@launch
            withContext(Dispatchers.IO) { snapshotStore.save(snapshot) }
        }
    }

    private fun buildSnapshot(): ShelfSnapshot? {
        if (snapshotScopeKey.isEmpty()) return null
        fun cached(books: List<BookInfo>): List<CachedBook> = books.map { book ->
            CachedBook(book.id, book.title, book.author, coverUrls[book.id] ?: session.coverUrl(book.id).orEmpty())
        }
        return ShelfSnapshot(
            scopeKey = snapshotScopeKey,
            savedAt = snapshotSavedAt,
            groups = groups.map { CachedGroup(it.id, it.name, it.count) },
            groupBooks = groupCache.mapValues { (_, cache) -> cached(cache.books) },
            groupNext = groupCache.mapValues { (_, cache) -> cache.next },
            groupMore = groupCache.mapValues { (_, cache) -> cache.more },
            groupFetchedAt = groupCache.mapValues { (_, cache) -> cache.fetchedAt },
            previews = previewById.mapValues { (_, books) -> cached(books) },
            coverUrls = coverUrls.toMap(),
        )
    }

    private fun rememberCover(bookId: String, url: String) {
        if (url.isEmpty() || coverUrls[bookId] == url) return
        coverUrls = coverUrls + (bookId to url)
        session.rememberCoverUrl(bookId, url)
        persistSnapshot()
    }

    private fun clearShelfData() {
        savedShelf = null
        addingBook = null
        savingShelfError = null
        downloadStates = emptyMap()
        downloadFiles = emptyMap()
        cancelDownload.set(true)
        shelfError = null
        shelfProgressJob?.cancel()
        progressKnownIds = emptySet()
        groups = emptyList()
        groupCache.clear()
        loadingGroupId = ""
        previewById = emptyMap()
        coverUrls = emptyMap()
        shelf = emptyList()
        shelfNext = ""
        shelfMore = false
        groupId = ""
        snapshotScopeKey = ""
        snapshotSavedAt = 0L
    }

    @Composable
    private fun SearchPage(nav: MochiNavigator) {
        MochiCompactTitleScaffold(
            title = "搜索番茄小说",
            subtitle = if (searched) "“$keyword”，${searchResults.size} 本" else "书名 / 作者",
            navigationIcon = { MochiBackButton(history = { "番茄书架" }, onClick = { nav.pop() }) },
            searchBar = {
                MochiSearchBar(
                    query = keyword,
                    onQueryChange = { keyword = it },
                    placeholder = "书名 / 作者",
                )
            },
            actions = {
                MochiBarButton("搜索", onClick = { runSearch(reset = true) }, navId = SearchNav)
            },
        ) {
            if (!searched) {
                MochiListSection(header = "提示", footer = "搜索走插件接口，不需要在主程序登录。") {
                    MochiListRow("输入关键词后点右上角搜索")
                }
            } else if (searchResults.isEmpty() && !busy) {
                MochiListSection(header = "结果", footer = "换个关键词试试") {
                    MochiListRow("没有找到相关书籍")
                }
            } else {
                MochiListSection(header = "搜索结果", footer = if (searchMore) "还有更多结果" else null) {
                    searchResults.forEach { book ->
                        MochiListRow(
                            title = book.title,
                            subtitle = book.author.takeIf { it.isNotBlank() },
                            trailing = {
                                MochiBarButton(if (savedShelf?.memberships(book.id).isNullOrEmpty()) "加入" else "分组",
                                    onClick = { chooseShelf(book) })
                            },
                            onClick = { openBook(book, readNow = false) },
                        )
                    }
                    if (searchMore) {
                        MochiListButton("加载更多", onClick = { runSearch(reset = false) })
                    }
                }
            }
        }
    }

    // ---------------- 书籍 / 目录 ----------------

    @Composable
    private fun BookPage(nav: MochiNavigator) {
        val book = selected
        MochiCompactTitleScaffold(
            title = book?.title ?: "书籍",
            subtitle = book?.author?.takeIf { it.isNotBlank() },
            navigationIcon = { MochiBackButton(history = { "番茄书架" }, onClick = { nav.pop() }) },
        ) {
            if (book == null) {
                MochiListSection { MochiListRow("没有选中的书") }
                return@MochiCompactTitleScaffold
            }
            if (bookLoading) {
                MochiListSection { MochiListRow("正在读取目录与进度…", loading = true) }
            }
            if (bookLoadError != null) {
                MochiListSection {
                    MochiListRow("目录读取失败", subtitle = bookLoadError, destructive = true)
                    MochiListButton("重试", onClick = { openBook(book, readNow = false) })
                    FanqieWeb.book(book.id)?.let { link ->
                        MochiListButton("在番茄官网查看目录", onClick = { openOfficialPage(link) })
                    }
                }
            }
            val detail = details
            val latestChapter = remember(chapters) {
                DetailLabels.latestChapter(chapters.map { it.title })
            }
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(MochiDefaults.groupedContainer(), MochiRoundedRectangle(32.dp))
                        .padding(12.dp).heightIn(min = 180.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 32dp outer corner minus the 12dp inset gives a concentric 20dp cover corner.
                    val thumb = coverThumb
                    val coverAspect = thumb?.let { it.width.toFloat() / it.height } ?: ShelfRules.CoverAspect
                    val coverModifier = Modifier.width(112.dp).aspectRatio(coverAspect)
                        .clip(MochiRoundedRectangle(20.dp)).clickable { nav.push(RouteCover) }
                    if (thumb != null) {
                        Image(
                            bitmap = remember(thumb) { thumb.asImageBitmap() },
                            contentDescription = "${book.title}封面，点击放大",
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = coverModifier,
                        )
                    } else {
                        CoverPlaceholder(book.title, coverModifier, clip = false)
                    }
                    Column(Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val count = if (chapters.isNotEmpty()) chapters.size else detail?.chapters ?: 0
                        DetailInfo("章节", if (count > 0) "$count 章" else "待加载")
                        Box(Modifier.fillMaxWidth().height(0.5.dp)
                            .background(MochiTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
                        DetailInfo("最新章节", latestChapter ?: if (bookLoading) "正在读取目录…" else "暂无目录")
                        Box(Modifier.fillMaxWidth().height(0.5.dp)
                            .background(MochiTheme.colorScheme.onSurface.copy(alpha = 0.08f)))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) { DetailInfo("阅读进度", readingChapterLabel()) }
                            BookStatusIcon(BookStatus.sync(syncStatus), syncStatus) { notice = syncStatus }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MochiButton(onClick = { openBook(book, readNow = true) },
                        modifier = Modifier.weight(1.35f), style = MochiButtonStyle.Filled) {
                        Text(if (hasKnownProgress) "继续阅读" else "开始阅读", maxLines = 1,
                            style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.Medium))
                    }
                    MochiButton(onClick = { chooseShelf(book) },
                        modifier = Modifier.weight(1f), style = MochiButtonStyle.Tonal) {
                        Text(if (savedShelf?.memberships(book.id).isNullOrEmpty()) "加入书架" else "管理书架",
                            maxLines = 1, style = MochiTheme.textStyles.body)
                    }
                }
                BookDescription(book.id, detail?.description?.takeIf { it.isNotBlank() }
                    ?: if (detailsLoading) "正在读取简介…" else detailsError ?: "暂无简介")
                if (detailsError != null) {
                    MochiListSection {
                        MochiListButton("重试读取详情", onClick = { openBook(book, readNow = false) })
                    }
                }
            }
            MochiListSection {
                MochiListRow("章节目录", chevron = true, onClick = { showToc = true })
                MochiListRow("同步进度", subtitle = readingChapterLabel(),
                    trailing = { BookStatusIcon(BookStatus.sync(syncStatus), syncStatus) { notice = syncStatus } },
                    onClick = { syncNow() })
                MochiListRow(
                    title = "离线下载",
                    subtitle = "完整下载后加入本机书库，可离线阅读并同步进度",
                    chevron = true,
                    trailing = { BookStatusIcon(downloadStates[book.id] ?: BookStatus.Unknown,
                        downloadDescription(book.id)) { notice = downloadDescription(book.id) } },
                    onClick = { nav.push(RouteDownload) },
                )
            }
        }
    }

    @Composable
    private fun DetailInfo(label: String, value: String) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MochiTheme.textStyles.footnote,
                color = MochiTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MochiTheme.textStyles.body,
                color = MochiTheme.colorScheme.onSurface)
        }
    }

    @Composable
    private fun TocPage(nav: MochiNavigator) {
        var limit by remember { mutableIntStateOf(100) }
        val shown = minOf(limit, chapters.size)
        MochiCompactTitleScaffold(
            title = "章节目录",
            subtitle = selected?.title ?: "",
            navigationIcon = { MochiBackButton(history = { "书籍" }, onClick = { nav.pop() }) },
        ) {
            MochiListSection(
                header = "共 ${chapters.size} 章",
                footer = if (shown < chapters.size) "已显示 $shown 章" else null,
            ) {
                if (chapters.isEmpty() && !busy) {
                    MochiListRow("这本书暂时没有可读章节")
                }
                for (index in 0 until shown) {
                    MochiListRow(
                        title = chapters[index].title,
                        subtitle = "第 ${index + 1} 章",
                        value = if (index == chapterIndex) "在读" else null,
                        onClick = { openChapter(index) },
                    )
                }
                if (shown < chapters.size) {
                    MochiListButton("显示更多章节", onClick = { limit += 100 })
                }
            }
        }
    }

    // ---------------- 阅读 ----------------

    @Composable
    private fun ReaderRoute(nav: MochiNavigator) {
        val content = chapter
        val book = chapterBook
        if (content == null || book == null) {
            MochiCompactTitleScaffold(
                title = "阅读",
                navigationIcon = { MochiBackButton(history = { "目录" }, onClick = { nav.pop() }) },
            ) {
                MochiListSection {
                    MochiListRow(if (chapterLoading) "正在加载章节…" else "没有可显示的章节", loading = chapterLoading)
                }
            }
            return
        }
        DisposableEffect(Unit) {
            readerActive = true
            lastExit = null
            onDispose {
                if (!destroyed) flushCurrentReader()
                readerActive = false
                inlineCommentSheetVisible = false
            }
        }
        val lineParagraphIndices = remember(content.itemId, content.paragraphs) {
            IntArray(content.paragraphs.size) { content.paragraphs[it].index }
        }
        LaunchedEffect(content, sessionRevision) {
            if (chapterAccount == session.scope) chapterCommentCounts = session.commentCounts(content)
        }
        val listener = remember(content) { readerListener(content) }
        val dark = MochiTheme.colorScheme.isDark
        val palette = remember(readingTheme, dark) { ReadingAppearance.resolve(readingTheme, dark) }
        val desiredFontSize = fontSize
        val desiredParagraphSpacing = paragraphSpacing
        val desiredFontFamily = fontFamily
        val desiredLineSpacing = lineSpacing
        val desiredEntry = chapterEntry
        ReaderPage(
            title = selected?.title ?: content.title,
            controlsVisible = controlsVisible,
            passiveTitle = if (chapterStart) selected?.title ?: content.title else content.title,
            readingProgress = if (chapters.isEmpty()) 0 else
                ((chapterIndex + readerPercent / 100f) * 100f / chapters.size).roundToInt(),
            readingPalette = palette,
            subtitle = "${selected?.title.orEmpty()}，第 ${chapterIndex + 1}/${chapters.size} 章，$readerPercent%",
            onBack = { nav.pop() },
            onToc = { showToc = true },
            onDisplay = { beginDisplayFormatting(); nav.push(RouteFanqieDisplay) },
            onSeek = { nav.push(RouteFanqieSeek) },
            onPrevPage = { currentReader?.turnPage(false, true) },
            onNextPage = { currentReader?.turnPage(true, true) },
            readerContent = { contentTopInset ->
                key(content) {
                    ReaderPageTurn(pageTurnSerial, pageTurnForward, pageAnimation,
                        enabled = nav.current == RouteReader) {
                    AndroidView(
                        factory = { viewContext ->
                            ReaderView(viewContext).apply {
                                setPhoneLayout(true)
                                setChromeVisible(false)
                                setChapterLayout(true)
                                setStandaloneChapterTitle(content.title)
                                setImmersiveTap(true)
                                setPhoneContentInsets(contentTopInset, 30f)
                                setReadingColors(palette.background, palette.body, palette.muted, palette.accent)
                                // apply 的 Receiver 也有 fontSize/fontFamily 属性，必须用显式捕获值。
                                setFontSize(desiredFontSize)
                                setFontFamily(desiredFontFamily)
                                setLineHeightMultiplier(desiredLineSpacing)
                                setParagraphSpacingMultiplier(desiredParagraphSpacing)
                                currentReader = this
                                restoringReader = true
                                restoreAnchor = readerOffset
                                setBook(book)
                                setParagraphComments(lineParagraphIndices, chapterCommentCounts)
                                setListener(listener)
                                if (desiredEntry == ChapterEntry.LastPage) {
                                    restoreToEnd()
                                } else {
                                    restoreTo(ReadingRules.clampOffset(readerOffset, book.charCount()))
                                }
                                currentReader = this
                            }
                        },
                        // uiMode/主题变化时只同步配色：不重设 book、不重排、不重新分页
                        update = { view ->
                            view.updateParagraphCommentCounts(chapterCommentCounts)
                            view.setPhoneContentInsets(contentTopInset, 30f)
                            view.setReadingColors(palette.background, palette.body, palette.muted, palette.accent)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    }
                }
            },
            // 段评与字号/进度共用一行，窄屏时由 FlowRow 自然换行。
            bottomExtraActions = {
                MochiBarButton("段评", onClick = { nav.push(RouteParagraphs) })
            },
            overlay = {
                if (chapterLoading) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MochiDefaults.groupedBackground())
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        MochiListSection { MochiListRow("正在切换章节…", loading = true) }
                    }
                }
            },
        )
        if (inlineCommentSheetVisible) {
            inlineCommentParagraph?.let { target -> InlineCommentSheet(content, target) }
        }
    }

    private fun readerListener(content: ChapterContent): ReaderView.Listener = object : ReaderView.Listener {
        override fun onProgressChanged(charOffset: Int, percent: Float) {
            if (destroyed || chapter !== content || selected?.id != content.bookId) return
            readerPercent = percent.roundToInt()
            chapterStart = currentReader?.isChapterStartPage ?: (charOffset == 0)
            if (formattingDisplay) return
            meter.page("fanqie-${content.bookId}", "${content.itemId}:$charOffset",
                currentReader?.visibleCharacterCount() ?: 0)
            if (restoringReader) {
                if (chapterEntry != ChapterEntry.LastPage &&
                    ReadingRules.isRestorePlaceholder(restoreAnchor, charOffset)) return
                // 页面可能向前取整；恢复首帧不覆盖精确的已保存偏移。
                // 跨章到末页则以分页器给出的真实页首为准，短章的唯一一页也可为 0。
                readerOffset = if (chapterEntry == ChapterEntry.LastPage) charOffset else restoreAnchor
                chapterEntry = ChapterEntry.Resume
                restoringReader = false
                restoreAnchor = 0
                return
            }
            restoreAnchor = 0
            if (readerOffset == charOffset) return
            readerOffset = charOffset
            lastTimestamp = maxOf(System.currentTimeMillis(), lastTimestamp + 1)
            val timestamp = lastTimestamp
            val account = chapterAccount
            val count = chapters.size
            val index = chapterIndex
            val requestSession = session
            val revision = sessionRevision
            progressScope.launch {
                try {
                    requestSession.savePosition(content, index, count, charOffset, timestamp, account)
                    if (!destroyed && revision == sessionRevision && chapter === content && lastTimestamp == timestamp) {
                        hasKnownProgress = true
                        progressChapterId = content.itemId
                    }
                } catch (t: Exception) {
                    if (t is CancellationException) throw t
                    if (!destroyed) notice = "本地阅读进度保存失败"
                }
            }
            scheduleFlush()
        }

        override fun onPageChanged(pageIndex: Int, pageCount: Int) {
            if (pageIndex != lastAnimatedPage) {
                if (lastAnimatedPage >= 0) pageTurnForward = pageIndex > lastAnimatedPage
                lastAnimatedPage = pageIndex
                pageTurnSerial++
            }
        }

        override fun onChromeToggleRequested() { controlsVisible = !controlsVisible }

        override fun onSeekRequested() {
            pendingRoute = RouteFanqieSeek
        }

        override fun onTocRequested() {
            pendingRoute = RouteToc
        }

        override fun onChapterBoundary(forward: Boolean) {
            adjacentChapter(forward)
        }

        override fun onParagraphCommentRequested(paragraphIndex: Int) {
            if (chapter !== content || publishing || chapterLoading || chapterAccount != session.scope) return
            val target = content.paragraphs.firstOrNull { it.index == paragraphIndex } ?: return
            inlineCommentParagraph = target
            inlineComposeMode = false
            draft = ""
            confirming = false
            publishError = null
            inlineCommentSheetVisible = true
            loadComments(content, target, append = false)
        }
    }

    @Composable
    private fun DisplayPage(nav: MochiNavigator) {
        ReaderDisplayPage(
            title = selected?.title.orEmpty(),
            fontSize = fontSize,
            fontFamily = fontFamily,
            onFontSize = { requested ->
                val size = ReadingRules.clampFontSize(requested)
                if (size != fontSize) {
                    fontSize = size
                    currentReader?.setFontSize(size)
                    prefs.edit().putInt(PhoneLibrary.FONT_SIZE, size).apply()
                }
            },
            onFontFamily = { family ->
                if (family != fontFamily) {
                    fontFamily = family
                    currentReader?.setFontFamily(family)
                    prefs.edit().putString("fontFamily", family).apply()
                }
            },
            lineSpacing = lineSpacing,
            paragraphSpacing = paragraphSpacing,
            onParagraphSpacing = { requested ->
                paragraphSpacing = ReadingAppearance.clampParagraphSpacing(requested)
                currentReader?.setParagraphSpacingMultiplier(paragraphSpacing)
                prefs.edit().putFloat(ReadingAppearance.KEY_PARAGRAPH_SPACING, paragraphSpacing).apply()
            },
            readingTheme = readingTheme,
            pageAnimation = pageAnimation,
            onLineSpacing = { requested ->
                lineSpacing = ReadingAppearance.clampLineHeight(requested)
                currentReader?.setLineHeightMultiplier(lineSpacing)
                prefs.edit().putFloat(ReadingAppearance.KEY_LINE_HEIGHT, lineSpacing).apply()
            },
            onReadingTheme = { requested ->
                readingTheme = ReadingAppearance.normalizeTheme(requested)
                prefs.edit().putString(ReadingAppearance.KEY_THEME, readingTheme).apply()
            },
            onPageAnimation = { requested ->
                pageAnimation = ReadingAppearance.normalizeAnimation(requested)
                prefs.edit().putString(ReadingAppearance.KEY_ANIMATION, pageAnimation).apply()
            },
            volumePageTurn = volumePageTurn,
            autoSyncOnExit = autoSyncOnExit,
            onAutoSyncOnExit = { prefs.edit().putBoolean(ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT, it).apply() },
            onVolumePageTurn = { enabled ->
                volumePageTurn = enabled
                prefs.edit().putBoolean(ReadingAppearance.KEY_VOLUME_PAGE_TURN, enabled).apply()
            },
            onBack = { nav.pop() },
        )
    }

    @Composable
    private fun SeekPage(nav: MochiNavigator) {
        ReaderSeekPage(
            title = chapter?.title ?: "本章",
            percent = readerPercent,
            onSeek = { value ->
                val total = currentReader?.charCount ?: 0
                if (total > 0) currentReader?.seekTo((total.toLong() * value / 100L).toInt())
                nav.pop()
            },
            onBack = { nav.pop() },
        )
    }

    // ---------------- 段评 ----------------

    @Composable
    private fun ParagraphPage(nav: MochiNavigator) {
        val content = chapter
        var limit by remember { mutableIntStateOf(50) }
        val total = content?.paragraphs?.size ?: 0
        val shown = minOf(limit, total)
        MochiCompactTitleScaffold(
            title = "选择段落",
            subtitle = content?.title ?: "",
            navigationIcon = { MochiBackButton(history = { "阅读" }, onClick = { nav.pop() }) },
        ) {
            MochiListSection(
                header = "共 $total 段",
                footer = if (shown < total) "已显示 $shown 段" else null,
            ) {
                if (content == null) {
                    MochiListRow("请先打开一章")
                }
                for (index in 0 until shown) {
                    val item = content!!.paragraphs[index]
                    MochiListRow(
                        title = "第 ${item.index + 1} 段",
                        subtitle = item.text.take(48),
                        chevron = true,
                        onClick = {
                            paragraph = item
                            loadComments(content, item, append = false)
                            nav.push(RouteComments)
                        },
                    )
                }
                if (shown < total) {
                    MochiListButton("更多段落", onClick = { limit += 50 })
                }
            }
        }
    }

    @Composable
    private fun InlineCommentSheet(content: ChapterContent, target: Paragraph) {
        val state = rememberMochiSheetState(listOf(MochiSheetDetent.Medium, MochiSheetDetent.Large))
        LaunchedEffect(Unit) { state.show() }
        val count = chapterCommentCounts[target.index] ?: 0
        val title = "第 ${target.index + 1} 段 · 段评" + if (count > 0) " ($count)" else ""
        MochiSheet(state = state, onDismiss = { inlineCommentSheetVisible = false }) {
            MochiSheetHeader(title, actions = {
                MochiBarButton(if (inlineComposeMode) "返回列表" else "写段评", onClick = {
                    if (!publishing) {
                        confirming = false
                        inlineComposeMode = !inlineComposeMode
                    }
                })
            })
            MochiSheetContent(Modifier.imePadding()) {
                if (inlineComposeMode) {
                    CommentEditor(content, target, onReviewList = { inlineComposeMode = false })
                } else {
                    CommentList(content, target)
                    MochiButton(onClick = { inlineComposeMode = true }, modifier = Modifier.fillMaxWidth(), enabled = !publishing) {
                        Text("发表段评")
                    }
                }
            }
        }
    }

    @Composable
    private fun CommentsPage(nav: MochiNavigator) {
        val target = paragraph
        val content = chapter
        MochiCompactTitleScaffold(
            title = "段评",
            subtitle = target?.let { "第 ${it.index + 1} 段" },
            navigationIcon = { MochiBackButton(history = { "段落" }, onClick = { nav.pop() }) },
            actions = {
                MochiBarButton("写段评", onClick = {
                    draft = ""
                    confirming = false
                    publishError = null
                    nav.push(RouteCompose)
                })
            },
        ) {
            if (content != null && target != null) CommentList(content, target)
        }
    }

    @Composable
    private fun CommentList(content: ChapterContent, target: Paragraph) {
        MochiListSection(header = "原文") { MochiListRow(target.text) }
        MochiListSection(header = "段评") {
            if (commentsLoading) MochiListRow("正在加载段评…", loading = true)
            if (commentsError != null) {
                MochiListRow("段评加载失败", subtitle = commentsError)
                MochiListButton("重新加载", onClick = { loadComments(content, target, append = false) })
            } else if (comments.isEmpty() && !commentsLoading) {
                MochiListRow("暂无段评，点击右上角写下第一条")
            }
            comments.forEach { comment ->
                MochiListRow(title = comment.text, subtitle = comment.author.ifBlank { "匿名" })
            }
            if (commentsMore && !commentsLoading) {
                MochiListButton("更多段评", onClick = { loadComments(content, target, append = true) })
            }
        }
    }

    @Composable
    private fun ComposePage(nav: MochiNavigator) {
        val target = paragraph
        val content = chapter
        MochiCompactTitleScaffold(
            title = "写段评",
            subtitle = target?.let { "第 ${it.index + 1} 段" },
            navigationIcon = { MochiBackButton(history = { "段评" }, onClick = { nav.pop() }) },
        ) {
            if (content != null && target != null) CommentEditor(content, target, onReviewList = {
                if (nav.current == RouteCompose) nav.pop()
            })
        }
    }

    @Composable
    private fun CommentEditor(content: ChapterContent, target: Paragraph, onReviewList: () -> Unit) {
        if (!confirming) {
            MochiListSection(header = "内容", footer = "发表后使用当前账号公开可见。") {
                MochiTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = "输入段评（1–500 字）",
                    singleLine = false,
                    maxLines = 5,
                    maxLength = 500,
                    supportingText = "${draft.length}/500",
                )
            }
            MochiButton(
                onClick = { confirming = true },
                enabled = draft.trim().length in 1..500 && !publishing,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("预览并确认") }
        } else {
            MochiListSection(header = "确认发表", footer = "确认后将使用当前账号公开发表。发送结果不明时，请刷新段评确认，不会自动重试。") {
                MochiListRow("原文", subtitle = target.text)
                MochiListRow("段评", subtitle = draft.trim())
            }
            if (publishError != null) {
                MochiListSection {
                    MochiListRow("结果未确认", subtitle = publishError, destructive = true)
                    MochiListButton("刷新段评确认", onClick = {
                        onReviewList()
                        loadComments(content, target, append = false)
                    })
                }
            }
            MochiButton(
                onClick = { publish(content, target, onReviewList) },
                enabled = !publishing && publishError == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (publishing) "发送中…" else "确认公开发表") }
            if (!publishing) MochiListSection {
                MochiListButton("返回修改", onClick = { confirming = false; publishError = null })
            }
        }
    }

    // ---------------- 封面 / 下载 / 账号 ----------------

    @Composable
    private fun CoverPage(nav: MochiNavigator) {
        val book = selected
        LaunchedEffect(book?.id) {
            val target = book ?: return@LaunchedEffect
            cover = coverThumb ?: session.cachedThumb(target.id)
            coverError = null
            try {
                cover = session.cover(target)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                coverError = FanqieSession.errorText(t)
            }
        }
        MochiCompactTitleScaffold(
            title = "封面",
            subtitle = book?.title,
            navigationIcon = { MochiBackButton(history = { "书籍" }, onClick = { nav.pop() }) },
        ) {
            val image = cover
            when {
                image != null -> Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = image.asImageBitmap(),
                        contentDescription = "${book?.title.orEmpty()}封面",
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp),
                    )
                }

                coverError != null -> MochiListSection(header = "封面", footer = coverError) {
                    MochiListRow("封面暂时无法加载", subtitle = coverError, destructive = true)
                }

                else -> MochiListSection {
                    MochiListRow("正在加载封面…", loading = true)
                }
            }
        }
    }

    @Composable
    private fun DownloadPage(nav: MochiNavigator) {
        val book = selected
        val isThisJob = book?.id == downloadBookId && downloadScopeKey == snapshotScopeKey
        val localFile = downloadFiles[book?.id]
        MochiCompactTitleScaffold(
            title = "下载到本地",
            subtitle = book?.title,
            navigationIcon = { MochiBackButton(history = { "书籍" }, onClick = { nav.pop() }) },
        ) {
            MochiListSection(
                header = "下载",
                footer = "更新时检查最新目录，只下载本地缺少的章节。暂停后可继续下载。",
            ) {
                MochiListRow("章节", value = "${chapters.size} 章")
                if (downloading && isThisJob) {
                    MochiListRow(
                        "下载进度",
                        subtitle = "$downloadDone / $downloadTotal 章",
                        value = if (downloadTotal > 0) "${downloadDone * 100 / downloadTotal}%" else null,
                        trailing = { BookStatusIcon(BookStatus.Downloading, "正在下载") },
                    )
                }
                localFile?.let { file ->
                    MochiListRow("本地文件", subtitle = file.name,
                        trailing = { BookStatusIcon(BookStatus.Downloaded, "已下载到本地") })
                }
                if (isThisJob) downloadError?.let { message ->
                    MochiListRow("下载进度", subtitle = message, destructive = !message.startsWith("已暂停"),
                        trailing = { BookStatusIcon(downloadStates[book?.id] ?: BookStatus.Error, message) })
                }
                if (!isThisJob) MochiListRow("本地下载", subtitle = if (downloading) "其他书籍正在下载，请等待完成或返回其下载页暂停" else null,
                    trailing = { BookStatusIcon(downloadStates[book?.id] ?: BookStatus.Unknown,
                        downloadDescription(book?.id.orEmpty())) })
            }
            MochiListSection(header = "下载线程", footer = "1–64 线程；高并发增加内存和带宽占用，可能受服务器限流。更改在下次下载生效。") {
                MochiListRow("并行下载", value = "$downloadThreads 线程")
                MochiListSliderRow(
                    value = downloadThreads.toFloat(),
                    onValueChange = {
                        val next = it.roundToInt().coerceIn(1, 64)
                        if (!downloading && next != downloadThreads) {
                            downloadThreads = next
                            prefs.edit().putInt("downloadThreads", next).apply()
                        }
                    },
                    valueRange = 1f..64f,
                    steps = 62,
                )
            }
            if (downloading && isThisJob) {
                MochiButton(
                    onClick = { cancelDownload.set(true) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("暂停并保留进度", style = MochiTheme.textStyles.bodyLarge)
                }
            } else {
                MochiButton(
                    onClick = { if (book != null) startDownload(book) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !downloading && book != null && chapters.isNotEmpty(),
                ) {
                    Text(
                        if (localFile == null) "开始 / 继续下载" else "更新章节",
                        style = MochiTheme.textStyles.bodyLarge,
                    )
                }
            }
            localFile?.let { file ->
                MochiListSection {
                    MochiListButton("离线阅读这本书", onClick = {
                        startActivity(
                            Intent(host, PhoneReaderActivity::class.java)
                                .putExtra(PhoneReaderActivity.EXTRA_PATH, file.absolutePath),
                        )
                    })
                }
            }
        }
    }

    @Composable
    private fun AccountPage(nav: MochiNavigator, onGoHome: () -> Unit) {
        MochiCompactTitleScaffold(
            title = "番茄账号",
            subtitle = if (loggedIn) "已连接，账号由插件保管" else "未连接",
            navigationIcon = { MochiBackButton(history = { "番茄书架" }, onClick = { nav.pop() }) },
        ) {
            MochiListSection(
                header = "插件",
                footer = "Cookie 只在插件内加密保存；主程序通过证书校验后的 ContentProvider 读取书架与进度。",
            ) {
                MochiListRow("连接状态", value = if (loggedIn) "已连接" else "未连接")
                MochiListRow("账号作用域", value = if (loggedIn) "已绑定当前账号" else "无")
                MochiListButton("插件账号设置", onClick = { openPluginSetup() })
                MochiListButton("重新连接", onClick = { connectAndLoad() })
            }
            MochiListSection(header = "本机") {
                MochiListRow(
                    title = "本地 TXT 书库",
                    subtitle = "回到手机书库导入、筛选与阅读",
                    chevron = true,
                    onClick = {
                        nav.popTo(0)
                        onGoHome()
                    },
                )
            }
        }
    }

    // ---------------- 业务动作 ----------------

    private fun retryConnection() {
        // A temporary network/Binder failure must not discard the account's cover and shelf caches.
        connectAndLoad()
    }

    private fun connectAndLoad() {
        if (destroyed || connecting) return
        if (!bootstrapped) {
            connecting = true
            awaitingBootstrap = true
            try {
                pluginLauncher.launch(session.client.bootstrapIntent())
            } catch (t: Throwable) {
                awaitingBootstrap = false
                connecting = false
                fatal = FanqieSession.errorText(t)
            }
            return
        }
        connecting = true
        scope.launch {
            fatal = null
            shelfError = null
            var accountConnected = false
            try {
                val beforeScope = session.scope
                val beforeLoggedIn = session.loggedIn
                val ok = session.connect()
                if (beforeScope != session.scope || beforeLoggedIn != ok) {
                    if (!ok || beforeLoggedIn || snapshotScopeKey != fanqieScopeKey(session.scope)) {
                        clearShelfData()
                    }
                    progressById = emptyMap()
                    sessionRevision++
                }
                loggedIn = ok
                accountConnected = true
                if (!ok) {
                    clearShelfData()
                    snapshotLoaded = true
                    return@launch
                }
                val key = fanqieScopeKey(session.scope)
                if (key != snapshotScopeKey) {
                    val snapshot = withContext(Dispatchers.IO) { snapshotStore.load(key) }
                    if (snapshot != null) {
                        applySnapshot(snapshot)
                    } else {
                        clearShelfData()
                        snapshotScopeKey = key
                        snapshotLoaded = true
                    }
                }
                snapshotLoaded = true
                try {
                    val saved = withContext(Dispatchers.IO) { savedShelfStore.load(key) }
                    savedShelf = saved
                    val restoredCovers = saved.snapshot.groupBooks.values.flatten()
                        .filter { it.coverUrl.isNotBlank() }.associate { it.id to it.coverUrl }
                    if (restoredCovers.isNotEmpty()) {
                        coverUrls = coverUrls + restoredCovers
                        restoredCovers.forEach { (id, url) -> session.rememberCoverUrl(id, url) }
                        persistSnapshot()
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    savedShelf = null
                    notice = "本机添加的书架读取失败，原文件已保留；重新连接可重试"
                }
                refreshShelfProgress()
                val staleGroups = groups.isEmpty() ||
                    System.currentTimeMillis() - snapshotSavedAt > GroupTtlMs
                if (staleGroups) {
                    busy = true
                    try {
                        refreshGroupsNow()
                    } finally {
                        busy = false
                    }
                }
                val active = groupCache[groupId]
                if (groupId.isNotEmpty() &&
                    (active == null || System.currentTimeMillis() - active.fetchedAt > GroupTtlMs)
                ) {
                    loadGroup(groupId, reset = true)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (accountConnected && loggedIn) shelfError = FanqieSession.errorText(t)
                else fatal = FanqieSession.errorText(t)
            } finally {
                connecting = false
            }
        }
    }

    private suspend fun refreshGroupsNow() {
        val revision = sessionRevision
        val fresh = session.groups()
        if (revision != sessionRevision) return
        val oldCounts = groups.associate { it.id to it.count }
        val changed = fresh.filter { oldCounts[it.id] != it.count }.map { it.id }.toSet()
        changed.forEach { groupCache.remove(it) }
        if (changed.isNotEmpty()) {
            previewById = previewById.filterKeys { it !in changed }
            session.clearPreviews()
        }
        groups = ShelfMerge.mergeGroups(groups, fresh)
        val ids = groups.map { it.id }.toSet()
        groupCache.keys.retainAll(ids)
        previewById = previewById.filterKeys { it in ids }
        persistSnapshot(markGroups = true)
    }

    private suspend fun cacheShelfProgress(books: List<BookInfo>) {
        if (books.isEmpty()) return
        val revision = sessionRevision
        val ids = books.map { it.id }
        val fresh = session.progressMap(ids)
        if (revision != sessionRevision) return
        progressById = (progressById - ids.toSet()) + fresh
        progressKnownIds = session.progressKnownIds()
        refreshGroupProgressInBackground(ids, revision)
    }

    private fun refreshGroupProgressInBackground(ids: List<String>, revision: Int) {
        shelfProgressJob?.cancel()
        shelfProgressJob = scope.launch {
            // Let first composition/cover uploads settle before applying one batched progress update.
            delay(350)
            session.refreshProgress(ids)
            if (revision != sessionRevision) return@launch
            val fresh = session.progressMap(ids)
            if (revision != sessionRevision) return@launch
            progressById = (progressById - ids.toSet()) + fresh
            progressKnownIds = session.progressKnownIds()
        }
    }

    private fun chooseShelf(book: BookInfo) {
        if (!loggedIn || connecting) {
            notice = "请先连接番茄账号"
            return
        }
        if (savedShelf == null) {
            notice = "本机书架尚未读取成功，请重新连接后重试"
            return
        }
        if (savingShelf) return
        savingShelfError = null
        addingBook = book
    }

    private fun saveToShelf(book: BookInfo, chosen: List<CachedGroup>, onSaved: () -> Unit) {
        val original = savedShelf ?: return
        if (savingShelf || !loggedIn || original.snapshot.scopeKey != snapshotScopeKey) return
        val revision = sessionRevision
        val savedBook = CachedBook(book.id, book.title, book.author,
            coverUrls[book.id] ?: session.coverUrl(book.id).orEmpty())
        savingShelf = true
        savingShelfError = null
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) {
                    original.assign(savedBook, chosen).also { savedShelfStore.save(it) }
                }
                if (revision != sessionRevision || next.snapshot.scopeKey != snapshotScopeKey) return@launch
                savedShelf = next
                onSaved()
                notice = if (chosen.isEmpty()) "已移除本机添加记录" else "已保存到本机书架"
                refreshShelfProgress()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (revision == sessionRevision) savingShelfError = "保存失败，原书架已保留，请重试"
            } finally {
                savingShelf = false
            }
        }
    }

    private fun runSearch(reset: Boolean) {
        val query = keyword.trim()
        if (query.isEmpty()) {
            notice = "请输入关键词"
            return
        }
        scope.launch {
            busy = true
            try {
                val page = session.search(query, if (reset) "" else searchNext)
                searchResults = if (reset) page.items else searchResults + page.items
                searchNext = page.next
                searchMore = page.more
                searched = true
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                notice = FanqieSession.errorText(t)
            } finally {
                busy = false
            }
        }
    }

    private fun openBook(book: BookInfo, readNow: Boolean) {
        if (selected?.id == book.id && bookLoadJob?.isActive == true) {
            if (readNow) pendingReadBookId = book.id
            return
        }
        if (selected?.id == book.id && currentRoute == RouteBook && chapters.isNotEmpty() &&
            bookLoadError == null && (readNow || detailsError == null)
        ) {
            if (readNow) loadChapter(chapterIndex, push = true)
            return
        }
        cancelBookLoad()
        val token = bookLoadToken
        val revision = sessionRevision
        val requestSession = session
        selected = book
        val downloadRevision = sessionRevision
        val checkToken = downloadCheckToken
        scope.launch {
            val local = requestSession.downloadedFile(book)
            if (downloadRevision == sessionRevision && checkToken == downloadCheckToken) {
                downloadStates = downloadStates + (book.id to BookStatus.afterDownloadCheck(downloadStates[book.id], local != null))
                downloadFiles = if (local != null) downloadFiles + (book.id to local) else downloadFiles - book.id
            }
        }
        details = null
        detailsLoading = true
        detailsError = null
        chapters = emptyList()
        bookLoading = true
        bookLoadError = null
        coverThumb = requestSession.cachedThumb(book.id)
        resumeProgress = null
        progressChapterId = ""
        hasKnownProgress = false
        syncStatus = "正在读取进度…"
        chapterIndex = 0
        pendingReadBookId = if (readNow) book.id else ""
        requestSession.coverUrl(book.id)
            ?.takeIf { it.isNotBlank() }
            ?.takeIf { coverThumb == null }
            ?.let { loadBookThumbnail(book, it, token, revision, requestSession) }

        // 详情页先进入导航栈；简介/目录/进度分别异步到达，不互相阻塞。
        if (!readNow) pendingRoute = RouteBook
        bookLoadJob = scope.launch {
            try {
                val detail = try {
                    requestSession.details(book)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (isCurrentBookRequest(book, token, revision, requestSession)) {
                        detailsError = FanqieSession.errorText(t)
                        detailsLoading = false
                    }
                    null
                }
                if (!isCurrentBookRequest(book, token, revision, requestSession)) return@launch
                if (detail != null) {
                    details = detail
                    detailsLoading = false
                    if (coverThumb == null && detail.coverUrl.isNotBlank()) {
                        loadBookThumbnail(book, detail.coverUrl, token, revision, requestSession)
                    }
                }

                val directory = try {
                    requestSession.directory(book)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (isCurrentBookRequest(book, token, revision, requestSession)) {
                        bookLoadError = FanqieSession.errorText(t)
                    }
                    emptyList()
                }
                if (!isCurrentBookRequest(book, token, revision, requestSession)) return@launch
                chapters = directory
                if (directory.isEmpty()) {
                    if (bookLoadError == null) bookLoadError = "这本书暂时没有可读章节"
                    bookLoading = false
                }

                val (resume, status) = try {
                    requestSession.progress(book)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    null to "进度暂不可用"
                }
                if (!isCurrentBookRequest(book, token, revision, requestSession)) return@launch
                resumeProgress = resume
                progressChapterId = resume?.itemId.orEmpty()
                hasKnownProgress = resume != null
                syncStatus = status
                lastTimestamp = resume?.timestamp ?: 0L
                val byItem = ReadingRules.chapterIndexOf(directory, resume?.itemId)
                chapterIndex = ReadingRules.clampChapterIndex(if (byItem >= 0) byItem else 0, directory.size)
                bookLoading = false

                if (pendingReadBookId == book.id && directory.isNotEmpty()) {
                    pendingReadBookId = ""
                    loadChapter(chapterIndex, push = true)
                }

                bookLoadJob = null
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (isCurrentBookRequest(book, token, revision, requestSession)) {
                    bookLoadError = FanqieSession.errorText(t)
                    bookLoading = false
                    if (pendingReadBookId == book.id) pendingReadBookId = ""
                }
            } finally {
                if (isCurrentBookRequest(book, token, revision, requestSession)) {
                    bookLoading = false
                    detailsLoading = false
                }
            }
        }
    }

    private fun cancelBookLoad() {
        invalidateChapterRequest()
        bookLoadToken++
        progressSyncToken++
        bookLoadJob?.cancel()
        bookLoadJob = null
        coverThumbJob?.cancel()
        coverThumbJob = null
        bookLoading = false
        detailsLoading = false
        pendingReadBookId = ""
    }

    private fun isCurrentBookRequest(
        book: BookInfo,
        token: Int,
        revision: Int,
        requestSession: FanqieSession,
    ): Boolean = token == bookLoadToken && revision == sessionRevision &&
        requestSession === session && selected?.id == book.id

    private fun loadBookThumbnail(
        book: BookInfo,
        url: String,
        token: Int,
        revision: Int,
        requestSession: FanqieSession,
    ) {
        if (url.isBlank() || coverThumb != null || !isCurrentBookRequest(book, token, revision, requestSession)) return
        coverThumbJob?.cancel()
        coverThumbJob = scope.launch {
            try {
                val thumbnail = requestSession.thumb(book, url)
                if (isCurrentBookRequest(book, token, revision, requestSession)) coverThumb = thumbnail
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
            }
        }
    }

    private fun readingChapterLabel(): String {
        val id = progressChapterId.ifBlank { resumeProgress?.itemId.orEmpty() }
        val title = chapters.firstOrNull { it.id == id }?.title?.takeIf { it.isNotBlank() }
        return DetailLabels.readingPosition(syncStatus, title, hasKnownProgress)
    }

    private fun downloadDescription(bookId: String): String = when (downloadStates[bookId]) {
        BookStatus.Downloading -> "正在下载 $downloadDone / $downloadTotal 章"
        BookStatus.Downloaded -> "已下载到本地"
        BookStatus.Paused -> "下载已暂停，断点已保留"
        BookStatus.Error -> "下载失败，可打开下载页重试"
        null -> "正在检查本地下载"
        else -> "本机尚无已完成的下载"
    }

    private fun openChapter(index: Int) {
        loadChapter(index, push = currentRoute != RouteReader, entry = ChapterEntry.FirstPage)
    }

    private fun openOfficialPage(link: String) {
        try {
            host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            notice = "没有能打开番茄官网的应用"
        } catch (_: SecurityException) {
            notice = "系统不允许打开番茄官网"
        }
    }

    private fun invalidateChapterRequest() {
        chapterRequest++
        chapterLoading = false
        chapterFailure = null
    }

    private fun loadChapter(index: Int, push: Boolean, entry: ChapterEntry = ChapterEntry.Resume) {
        readAppearancePreferences()
        val book = selected ?: return
        val target = chapters.getOrNull(index) ?: return
        val request = ++chapterRequest
        chapterFailure = null
        if (readerActive) flushCurrentReader()
        val account = session.scope
        val revision = sessionRevision
        fun current() = !destroyed && request == chapterRequest && account == session.scope &&
            revision == sessionRevision && selected?.id == book.id && chapters.getOrNull(index)?.id == target.id
        scope.launch {
            if (!current()) return@launch
            chapterLoading = true
            try {
                val content = session.chapter(book, target)
                if (!current()) return@launch
                val built = buildChapterBook(content)
                val resume = resumeProgress?.takeIf { entry == ChapterEntry.Resume && it.itemId == content.itemId }
                val restore = resume?.let { ChapterPosition.offset(content, it) } ?: 0
                lastTimestamp = resume?.timestamp ?: maxOf(System.currentTimeMillis(), lastTimestamp + 1)
                chapterAccount = account
                chapterCommentCounts = emptyMap()
                inlineCommentSheetVisible = false
                lastExit = null
                chapter = content
                chapterBook = built
                chapterIndex = index
                progressChapterId = content.itemId
                readerOffset = ReadingRules.clampOffset(restore, built.charCount())
                restoreAnchor = readerOffset
                chapterEntry = entry
                restoringReader = true
                lastAnimatedPage = -1
                readerPercent = if (built.charCount() > 0) (readerOffset * 100 / built.charCount()) else 0
                resumeProgress = null
                if (push) pendingRoute = RouteReader
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (!current()) return@launch
                chapterFailure = ChapterFailure(FanqieSession.errorText(t), FanqieWeb.chapter(target.id)) {
                    if (current()) loadChapter(index, push, entry)
                }
            } finally {
                if (request == chapterRequest) chapterLoading = false
            }
        }
    }

    private fun adjacentChapter(forward: Boolean) {
        if (chapterLoading) return
        val target = chapterIndex + if (forward) 1 else -1
        if (target < 0 || target >= chapters.size) {
            notice = if (forward) "已到最后一章" else "已到第一章"
            return
        }
        loadChapter(target, push = false,
            entry = if (forward) ChapterEntry.FirstPage else ChapterEntry.LastPage)
    }

    private fun buildChapterBook(content: ChapterContent): Book {
        val text = StringBuilder()
        val lines = ArrayList<IntArray>()
        for (item in content.paragraphs) {
            val start = text.length
            text.append("　　").append(item.text.replace('\n', ' '))
            lines.add(intArrayOf(start, text.length))
            text.append('\n')
        }
        val file = File(host.cacheDir, content.itemId + ".txt")
        return Book(
            file,
            text.length.toLong(),
            1L,
            content.title,
            "",
            "UTF-8",
            text.toString(),
            lines.toTypedArray(),
            0L,
        )
    }

    private fun scheduleFlush() {
        val book = selected ?: return
        syncJob?.cancel()
        if (!autoSyncOnExit || !loggedIn || chapterAccount != session.scope) return
        val account = chapterAccount
        syncJob = scope.launch {
            delay(15_000)
            val status = session.flush(book.id, account)
            if (selected?.id == book.id && account == session.scope) syncStatus = status
        }
    }

    private fun flushCurrentReader() {
        val bookId = selected?.id ?: return
        flushProgressOnReaderExit(bookId, chapter, chapterIndex, chapters.size, readerOffset)
    }

    private fun flushProgressOnReaderExit(bookId: String, content: ChapterContent?, chapIdx: Int, chapCount: Int, offset: Int) {
        if (content == null || content.bookId != bookId || chapCount == 0) return
        syncJob?.cancel()
        val account = chapterAccount
        val upload = autoSyncOnExit && loggedIn && account == session.scope
        val position = ExitPosition(account, bookId, content.itemId, offset, lastTimestamp, upload)
        if (lastExit == position) return
        lastExit = position
        val revision = sessionRevision
        fun stillCurrent() = !destroyed && revision == sessionRevision && selected?.id == bookId &&
            chapter === content && lastTimestamp == position.timestamp && session.scope == account
        fun showProgress(saved: ReadingProgress?) {
            if (saved != null && stillCurrent()) {
                resumeProgress = saved
                progressChapterId = saved.itemId
                hasKnownProgress = true
                progressById = progressById + (bookId to saved)
                progressKnownIds = progressKnownIds + bookId
            }
        }
        progressScope.launch {
            try {
                val saved = session.savePosition(content, chapIdx, chapCount, offset, position.timestamp, account)
                showProgress(saved)
                if (upload && autoSyncOnExit) {
                    val status = session.flush(bookId, account)
                    if (stillCurrent()) {
                        syncStatus = status
                        showProgress(session.progressMap(listOf(bookId))[bookId])
                    }
                } else if (stillCurrent()) syncStatus = "进度已保存在本机"
            } catch (t: Exception) {
                if (t is CancellationException) throw t
                if (lastExit == position) lastExit = null
                if (stillCurrent()) syncStatus = "进度保存失败，请重试"
            }
        }
    }

    private fun syncNow() {
        val book = selected ?: return
        val token = ++progressSyncToken
        val revision = sessionRevision
        val requestSession = session
        fun isCurrent(): Boolean = token == progressSyncToken && revision == sessionRevision &&
            requestSession === session && selected?.id == book.id

        scope.launch {
            syncStatus = "正在同步…"
            try {
                val flushStatus = requestSession.flush(book.id)
                if (!isCurrent()) return@launch
                syncStatus = flushStatus

                val (resume, status) = requestSession.progress(book)
                if (!isCurrent()) return@launch
                resumeProgress = resume
                progressChapterId = resume?.itemId.orEmpty()
                hasKnownProgress = resume != null
                syncStatus = status
                val index = ReadingRules.chapterIndexOf(chapters, resume?.itemId)
                if (resume != null && index >= 0) {
                    chapterIndex = index
                    if (currentRoute == RouteReader) loadChapter(index, push = false)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (isCurrent()) syncStatus = "进度同步失败：${FanqieSession.errorText(t)}"
            }
        }
    }

    private fun loadComments(content: ChapterContent, target: Paragraph, append: Boolean) {
        if (append && (commentsLoading || !commentsMore)) return
        commentsJob?.cancel()
        val cursor = if (append) commentsNext else ""
        if (!append) {
            comments = emptyList()
            commentsNext = ""
            commentsMore = false
        }
        commentsLoading = true
        commentsError = null
        commentsJob = scope.launch {
            try {
                val page = session.comments(content, target, cursor)
                comments = if (append) comments + page.items else page.items
                commentsNext = page.next
                commentsMore = page.more
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                commentsError = FanqieSession.errorText(t)
            }
            commentsLoading = false
        }
    }

    private fun publish(content: ChapterContent, target: Paragraph, onReviewList: () -> Unit) {
        val text = draft.trim()
        if (publishing || !confirming || text.length !in 1..500 || chapterAccount != session.scope) return
        val revision = sessionRevision
        val inline = inlineCommentSheetVisible
        fun viewingTarget() = chapter === content && if (inline) {
            inlineCommentSheetVisible && inlineCommentParagraph === target
        } else paragraph === target
        scope.launch {
            publishing = true
            publishError = null
            try {
                session.publish(content, target, text)
                if (revision != sessionRevision || chapterAccount != session.scope) return@launch
                val counts = session.incrementCommentCount(content, target.index)
                if (chapter === content) chapterCommentCounts = counts
                notice = "已发表"
                if (viewingTarget()) {
                    confirming = false
                    draft = ""
                    onReviewList()
                    loadComments(content, target, append = false)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (viewingTarget()) publishError = "发送结果未确认：${FanqieSession.errorText(t)}。请先刷新段评，勿重复发送。"
            } finally {
                publishing = false
            }
        }
    }

    private fun startDownload(book: BookInfo) {
        if (downloading) return
        val list = chapters
        downloadBookId = book.id
        downloadScopeKey = snapshotScopeKey
        if (list.isEmpty()) {
            downloadError = "没有可下载的章节"
            downloadStates = downloadStates + (book.id to BookStatus.Error)
            return
        }
        downloadCheckToken++
        cancelDownload.set(false)
        downloadError = null
        downloadDone = 0
        downloadTotal = list.size
        downloading = true
        downloadStates = downloadStates + (book.id to BookStatus.Downloading)
        val revision = sessionRevision
        scope.launch {
            try {
                val result = session.download(book, list, downloadThreads, cancelDownload) { done, total ->
                    if (revision == sessionRevision) {
                        downloadDone = done
                        downloadTotal = total
                    }
                }
                if (revision != sessionRevision) return@launch
                if (result == null) {
                    downloadError = "已暂停，已完成章节保留"
                    if (revision == sessionRevision) downloadStates = downloadStates + (book.id to BookStatus.Paused)
                } else {
                    downloadFiles = downloadFiles + (book.id to result.file)
                    if (selected?.id == book.id && chapters === list) {
                        val activeId = list.getOrNull(chapterIndex)?.id
                        chapters = result.directory
                        val restored = chapters.indexOfFirst { it.id == activeId }
                        if (restored >= 0) chapterIndex = restored
                    }
                    notice = if (result.unchanged) "本地已是最新版本" else "已保存到本地，共 ${result.directory.size} 章"
                    if (revision == sessionRevision) downloadStates = downloadStates + (book.id to BookStatus.Downloaded)
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (revision == sessionRevision) downloadError = FanqieSession.errorText(t)
                if (revision == sessionRevision) downloadStates = downloadStates + (book.id to BookStatus.Error)
            } finally {
                downloading = false
            }
        }
    }

    private fun openPluginSetup() {
        try {
            pluginLauncher.launch(session.client.configureIntent()
                .putExtra(ReadingAppearance.KEY_THEME, ReadingAppearance.normalizeTheme(prefs.getString(ReadingAppearance.KEY_THEME, ReadingAppearance.DEFAULT_THEME)))
                .putExtra(AppAppearance.KEY_STYLE, AppAppearance.normalizeStyle(prefs.getString(AppAppearance.KEY_STYLE, AppAppearance.DEFAULT_STYLE)))
                .putExtra(AppAppearance.KEY_BLUR, prefs.getBoolean(AppAppearance.KEY_BLUR, AppAppearance.DEFAULT_BLUR)))
        } catch (t: Throwable) {
            fatal = FanqieSession.errorText(t)
        }
    }

    private fun readAppearancePreferences() {
        fontSize = ReadingRules.clampFontSize(prefs.getInt(PhoneLibrary.FONT_SIZE, ReadingRules.DEFAULT_PHONE_FONT_SIZE))
        fontFamily = prefs.getString("fontFamily", "sans-serif") ?: "sans-serif"
        lineSpacing = ReadingAppearance.clampLineHeight(prefs.getFloat(ReadingAppearance.KEY_LINE_HEIGHT, ReadingAppearance.DEFAULT_LINE_HEIGHT))
        paragraphSpacing = ReadingAppearance.clampParagraphSpacing(prefs.getFloat(ReadingAppearance.KEY_PARAGRAPH_SPACING, ReadingAppearance.DEFAULT_PARAGRAPH_SPACING))
        readingTheme = ReadingAppearance.normalizeTheme(prefs.getString(ReadingAppearance.KEY_THEME, ReadingAppearance.DEFAULT_THEME))
        pageAnimation = ReadingAppearance.normalizeAnimation(prefs.getString(ReadingAppearance.KEY_ANIMATION, ReadingAppearance.DEFAULT_ANIMATION))
        volumePageTurn = prefs.getBoolean(ReadingAppearance.KEY_VOLUME_PAGE_TURN, ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN)
        autoSyncOnExit = prefs.getBoolean(ReadingAppearance.KEY_AUTO_SYNC_ON_EXIT, ReadingAppearance.DEFAULT_AUTO_SYNC_ON_EXIT)
    }

    internal fun handleVolumeKeyEvent(event: KeyEvent): Boolean {
        if (currentRoute != RouteReader || showToc || inlineCommentSheetVisible || chapterLoading || chapter == null || chapterBook == null) {
            return false
        }
        val enabled = prefs.getBoolean(
            ReadingAppearance.KEY_VOLUME_PAGE_TURN,
            ReadingAppearance.DEFAULT_VOLUME_PAGE_TURN,
        )
        if (enabled != volumePageTurn) volumePageTurn = enabled
        val action = ReadingAppearance.volumeKeyPageAction(
            enabled = enabled,
            keyCode = event.keyCode,
            volumeUpCode = KeyEvent.KEYCODE_VOLUME_UP,
            volumeDownCode = KeyEvent.KEYCODE_VOLUME_DOWN,
        )
        if (action == VolumeKeyPageAction.NONE) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            currentReader?.turnPage(action == VolumeKeyPageAction.NEXT, true)
        }
        return true
    }

    private fun beginDisplayFormatting() {
        if (formattingDisplay) return
        displayAnchor = readerOffset.coerceAtLeast(0)
        formattingDisplay = true
    }

    private fun endDisplayFormatting() {
        if (!formattingDisplay) return
        currentReader?.seekTo(displayAnchor)
        readerOffset = displayAnchor
        formattingDisplay = false
    }

    fun onHostResume() {
        meter.foreground(true)
        lastExit = null
        readAppearancePreferences()
        // 从独立阅读/账号页面回来时只刷新本机进度显示，不主动拉云端或下载。
        if (started && loggedIn) scope.launch { refreshShelfProgress() }
    }

    fun onHostPause() {
        meter.foreground(false)
        if (readerActive) flushCurrentReader()
    }

    fun close() {
        meter.foreground(false)
        if (readerActive) flushCurrentReader()
        destroyed = true
        prefs.unregisterOnSharedPreferenceChangeListener(syncPreferenceListener)
        cancelDownload.set(true)
        syncJob?.cancel()
        persistJob?.cancel()
        scope.cancel()
        // 最后的落盘、上传仍持有插件连接；最后一个进度任务结束后再关闭。
        progressLifetime.invokeOnCompletion { session.close() }
        progressLifetime.complete()
    }
}
