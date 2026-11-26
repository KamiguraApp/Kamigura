package li.mof.kamigura.reader.novel

import android.view.ViewConfiguration
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import li.mof.kamigura.KavitaApi
import li.mof.kamigura.ProgressDto
import li.mof.kamigura.PageBackground
import li.mof.kamigura.NovelSettings
import li.mof.kamigura.PersonalToCDto
import li.mof.kamigura.ReaderReadingDirection
import li.mof.kamigura.UserReadingProfileDto
import li.mof.kamigura.reader.ReaderJumpBackState
import li.mof.kamigura.reader.ReaderJumpLocation
import li.mof.kamigura.reader.ReaderJumpOpening
import li.mof.kamigura.reader.ReaderJumpTextPosition
import li.mof.kamigura.reader.ReaderProgressTarget
import li.mof.kamigura.reader.ReaderProgressWriter
import li.mof.kamigura.reader.ReaderSessionPreferenceCache
import li.mof.kamigura.reader.ReaderTurnDirection
import li.mof.kamigura.reader.shouldCommitReaderTurn
import li.mof.kamigura.reader.internal.ReaderChapterBoundary
import li.mof.kamigura.reader.internal.ReaderChapterBoundaryScreen
import li.mof.kamigura.reader.internal.ReaderChapterEntry
import li.mof.kamigura.reader.internal.ReaderChapterNeighbors
import li.mof.kamigura.reader.internal.ReaderKeyEffect
import li.mof.kamigura.reader.internal.ReaderGestureConfig
import li.mof.kamigura.reader.internal.ReaderTapLayer
import li.mof.kamigura.reader.internal.ReaderBookmarkState
import li.mof.kamigura.reader.internal.readerCanManageBookmarks
import coil.ImageLoader
import coil.imageLoader
import li.mof.kamigura.reader.internal.ReaderIllustrationViewer
import li.mof.kamigura.reader.internal.ReaderZoomPanState
import li.mof.kamigura.reader.internal.withTransform
import kotlin.coroutines.resume
import org.json.JSONObject

private val NovelPreferenceWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private sealed interface NovelJumpLanding {
    data class Turn(val from: ReaderJumpLocation) : NovelJumpLanding
    data object Jump : NovelJumpLanding
    data class Return(val from: ReaderJumpLocation) : NovelJumpLanding
}

private fun NovelPosition.jumpLocation(spine: Int): ReaderJumpLocation {
    val precise = location?.let { value -> runCatching {
        val json = JSONObject(value)
        ReaderJumpTextPosition(json.getInt("text"), json.getInt("offset"))
    }.getOrNull() }
    return ReaderJumpLocation(spine, screen, anchor, precise, lastScreen = screen == count - 1 && screen > 0)
}

@Composable
internal fun NovelReaderScreen(
    api: KavitaApi, baseUrl: String, libraryId: Int, seriesId: Int, volumeId: Int,
    chapterId: Int, spineCount: Int, seriesName: String,
    initialProgress: ProgressDto, incognito: Boolean, volumeKeys: Boolean,
    onMenuChanged: (Boolean) -> Unit, onBack: () -> Unit,
    profile: UserReadingProfileDto?, preferenceKey: String,
    defaultBackground: PageBackground, usePureColors: Boolean,
    currentChapter: ReaderChapterEntry, neighbors: ReaderChapterNeighbors,
    initialLastScreen: Boolean, chapterEntered: Boolean,
    chapterSwitching: Boolean, switchError: String?,
    onSwitchChapter: (ReaderChapterEntry, Boolean) -> Unit,
    offline: Boolean = false,
    novelSettings: NovelSettings = NovelSettings(),
    imageLoader: ImageLoader = LocalContext.current.imageLoader,
    jumpBack: ReaderJumpBackState = remember { ReaderJumpBackState() },
    jumpOpening: ReaderJumpOpening = ReaderJumpOpening.Resume,
    writer: ReaderProgressWriter = remember(incognito) { ReaderProgressWriter(incognito) }
) {
    val context = LocalContext.current
    val initialOverrides = remember(preferenceKey) {
        ReaderSessionPreferenceCache.getNovel(preferenceKey, System.currentTimeMillis())
            ?: NovelReaderOverrides()
    }
    val initialPreferences = resolveNovelReaderPreferences(profile, initialOverrides, defaultBackground, usePureColors, novelSettings)
    LaunchedEffect(preferenceKey) {
        if (initialOverrides.writingStyle != null || initialOverrides.fontSize != null || initialOverrides.background != null) {
            NovelPreferenceWriteScope.launch { ReaderSessionPreferenceCache.persist(context.cacheDir) }
        }
    }
    var writingStyle by rememberSaveable { mutableIntStateOf(if (initialPreferences.automaticWritingStyle) -1 else initialPreferences.writingStyle) }
    var fontSizeOverride by rememberSaveable { mutableStateOf(initialOverrides.fontSize?.takeIf { it in 1..1000 }) }
    val fontSize = fontSizeOverride ?: initialPreferences.fontSize
    var backgroundOverride by rememberSaveable { mutableStateOf(initialOverrides.background?.name) }
    val preferences = initialPreferences.copy(writingStyle = writingStyle.takeIf { it >= 0 } ?: initialPreferences.writingStyle,
        automaticWritingStyle = writingStyle < 0, fontSize = fontSize,
        background = backgroundOverride?.let { PageBackground.valueOf(it) } ?: initialPreferences.background)
    val colors = novelReaderColors(preferences.background, preferences.usePureColors)
    var spine by rememberSaveable { mutableIntStateOf(initialProgress.pageNum.coerceIn(0, spineCount - 1)) }
    var savedAnchor by rememberSaveable { mutableStateOf(initialProgress.bookScrollId) }
    var savedLocation by rememberSaveable { mutableStateOf<String?>(null) }
    var reachedAnchor by rememberSaveable { mutableStateOf(initialProgress.bookScrollId) }
    var openLast by rememberSaveable { mutableStateOf(initialLastScreen) }
    var menu by remember { mutableStateOf(false) }
    var illustration by rememberSaveable(chapterId) { mutableStateOf<String?>(null) }
    var illustrationZoom by remember { mutableStateOf(ReaderZoomPanState()) }
    var illustrationLookup by remember { mutableStateOf(false) }
    var pendingIllustrationZoom by remember { mutableStateOf(ReaderZoomPanState()) }
    var contentsList by remember { mutableStateOf(false) }
    var contentsTab by rememberSaveable { mutableIntStateOf(0) }
    var currentContentsEntry by remember { mutableStateOf<Int?>(null) }
    var bookmarkContext by remember { mutableStateOf<NovelBookmarkContext?>(null) }
    var bookmarkPositionError by remember { mutableStateOf<String?>(null) }
    var checkingBookmark by remember { mutableStateOf(false) }
    var pendingBookmarkAnchor by rememberSaveable { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var previousFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var position by remember { mutableStateOf<NovelPosition?>(null) }
    var historyOpened by rememberSaveable { mutableStateOf(false) }
    var pendingLanding by remember { mutableStateOf<NovelJumpLanding?>(null) }
    val rightToLeft = (position?.vertical ?: preferences.vertical) || preferences.readingDirection == 1
    var reachedSpine by rememberSaveable { mutableIntStateOf(spine) }
    var hasReachedPage by rememberSaveable { mutableStateOf(false) }
    var renderedSpine by remember { mutableIntStateOf(-1) }
    var renderedFonts by remember { mutableStateOf<String?>(null) }
    var moved by rememberSaveable { mutableStateOf(chapterEntered) }
    var turning by remember { mutableStateOf(false) }
    var queuedTurns by remember { mutableStateOf<List<Int>>(emptyList()) }
    var closing by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragDirection by remember { mutableStateOf<ReaderTurnDirection?>(null) }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    var reload by remember { mutableIntStateOf(0) }
    var boundaryDirection by rememberSaveable { mutableStateOf<Int?>(null) }
    val boundary = boundaryDirection?.let { delta ->
        (if (delta > 0) neighbors.next else neighbors.previous)?.let {
            ReaderChapterBoundary(if (delta > 0) ReaderTurnDirection.Next else ReaderTurnDirection.Previous, currentChapter, it)
        }
    }
    // Retrofit proxies need identity keys; their Object.equals implementation is not reflexive.
    val apiIdentity = System.identityHashCode(api)
    val view = remember { NovelPageView(context).apply { setColors(colors) } }
    val scope = rememberCoroutineScope()
    val illustrations = remember(apiIdentity, chapterId, baseUrl) { NovelIllustrationCache(scope, baseUrl, chapterId) }
    val sections = remember(illustrations) {
        NovelSectionCache(scope, onPrefetched = { page, html ->
            withContext(Dispatchers.Default) { illustrations.prepare(page, html, speculative = true) }
        }) { page -> withContext(Dispatchers.IO) { api.bookPage(chapterId, page).use { it.string() } } }
    }
    DisposableEffect(sections) { onDispose { sections.close(); illustrations.close() } }
    val bookmarks = remember(apiIdentity, chapterId, incognito, offline) {
        if (readerCanManageBookmarks(incognito, offline))
            NovelBookmarks(api, chapterId, volumeId, seriesId, libraryId, spineCount) else null
    }
    val contents = remember(apiIdentity, chapterId, offline) {
        if (!offline) NovelContents(api, chapterId, spineCount) else null
    }
    LaunchedEffect(colors) { view.setColors(colors) }
    LaunchedEffect(loading, novelSettings.margins) { view.setMargins(novelSettings.margins) }
    LaunchedEffect(loading, fontSize, preferences.lineSpacing) {
        if (!loading && renderedSpine == spine) view.setTypography(fontSize, preferences.lineSpacing)
    }
    val fontConfig = novelFontsJson(novelSettings)
    LaunchedEffect(loading, fontConfig) {
        if (!loading && renderedSpine == spine && renderedFonts != fontConfig) {
            renderedFonts = fontConfig
            turning = true
            view.setFonts(novelSettings)
        }
    }
    val minimumFlingVelocity = remember(context) { ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat() }

    fun progress(anchor: String?) = ReaderProgressTarget(
        preferenceKey, ProgressDto(libraryId, seriesId, volumeId, chapterId, reachedSpine, anchor), api
    )
    fun persistOverrides(style: Int? = null, font: Int? = null, background: PageBackground? = null) {
        preferenceKey.let { key ->
            val old = ReaderSessionPreferenceCache.getNovel(key, System.currentTimeMillis()) ?: NovelReaderOverrides()
            ReaderSessionPreferenceCache.putNovel(key, old.copy(writingStyle = style ?: old.writingStyle,
                fontSize = font ?: old.fontSize, background = background ?: old.background), System.currentTimeMillis())
            NovelPreferenceWriteScope.launch { ReaderSessionPreferenceCache.persist(context.cacheDir) }
        }
    }
    fun close() {
        if (illustration != null) { illustration = null; return }
        if (closing) return
        closing = true
        queuedTurns = emptyList()
        fun finishClose(anchor: String?) {
            if (moved && hasReachedPage && boundaryDirection == null) {
                writer.close(progress(anchor))
            }
            onMenuChanged(false)
            onBack()
        }
        if (loading || failure != null || boundaryDirection != null || chapterSwitching) finishClose(reachedAnchor)
        else view.position { latest -> finishClose(latest?.anchor ?: reachedAnchor) }
    }
    fun loadSpine(target: Int, last: Boolean = false, anchor: String? = null,
                  precise: String? = null, navigation: NovelJumpLanding? = null) {
        if (!loading && renderedSpine >= 0) previousFrame = view.captureFrame()?.asImageBitmap()
        renderedSpine = -1
        view.beginSectionLoad()
        spine = target
        savedAnchor = anchor
        savedLocation = precise
        pendingLanding = navigation
        openLast = last
        loading = true
        turning = false
        moved = true
    }
    fun openLocation(page: Int, anchor: String?) {
        if (loading || turning || chapterSwitching || closing || bookmarks?.state?.busy == true) return
        if (page !in 0 until spineCount) return
        bookmarkPositionError = null
        moved = true
        if (page != spine) {
            pendingBookmarkAnchor = anchor.orEmpty()
            loadSpine(page, anchor = anchor)
        } else {
            turning = true
            view.jumpToBookmark(anchor) { error ->
                turning = false
                bookmarkPositionError = error
                if (error != null && !menu) Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                if (error == null) {
                    position?.let { jumpBack.jumped(it.jumpLocation(reachedSpine)) }
                    contentsList = false; menu = false
                }
            }
        }
    }
    fun continueChapter() {
        boundary?.let { onSwitchChapter(it.neighbor, it.direction == ReaderTurnDirection.Previous) }
    }
    fun sectionBoundary(delta: Int, from: ReaderJumpLocation) {
        if (closing) return
        val target = spine + delta
        if (target in 0 until spineCount) {
            loadSpine(target, delta < 0, navigation = NovelJumpLanding.Turn(from))
            return
        }
        turning = false
        menu = false
        queuedTurns = emptyList()
        if (delta > 0) jumpBack.reset()
        if (delta > 0) writer.complete(progress(reachedAnchor)) else writer.reset(progress(null))
        if ((if (delta > 0) neighbors.next else neighbors.previous) == null) {
            closing = true
            onMenuChanged(false)
            onBack()
        } else boundaryDirection = delta
    }
    fun turn(delta: Int) {
        if (illustration != null) return
        if (menu || failure != null || chapterSwitching || closing) return
        if (loading || turning) { queuedTurns = queuedTurns + delta; return }
        boundaryDirection?.let {
            if (it == delta) continueChapter() else boundaryDirection = null
            return
        }
        val from = position?.jumpLocation(reachedSpine) ?: ReaderJumpLocation(reachedSpine)
        turning = true
        moved = true
        view.turn(delta, onLanded = { current ->
            if (renderedSpine == spine && !closing) jumpBack.turned(from, current.jumpLocation(spine))
        }, onBoundary = { sectionBoundary(it, from) })
    }
    LaunchedEffect(loading, turning, dragging, queuedTurns, menu, failure, chapterSwitching, closing, boundaryDirection, pendingBookmarkAnchor) {
        if (menu || failure != null || closing || boundaryDirection != null) queuedTurns = emptyList()
        else if (!loading && !turning && !dragging && !chapterSwitching && pendingBookmarkAnchor == null && queuedTurns.isNotEmpty()) {
            val next = queuedTurns.first()
            queuedTurns = queuedTurns.drop(1)
            turn(next)
        }
    }
    val latestPosition by rememberUpdatedState<(NovelPosition) -> Unit>({ current ->
        if (renderedSpine == spine && !closing) {
            position = current
            savedAnchor = current.anchor
            savedLocation = current.location
            reachedAnchor = current.anchor
            reachedSpine = renderedSpine
            hasReachedPage = true
            openLast = false
            loading = false
            previousFrame = null
            turning = false
            val location = current.jumpLocation(reachedSpine)
            if (!historyOpened) {
                jumpBack.opened(location, jumpOpening)
                historyOpened = true
            }
            when (val landing = pendingLanding) {
                is NovelJumpLanding.Turn -> jumpBack.turned(landing.from, location)
                NovelJumpLanding.Jump -> jumpBack.jumped(location)
                is NovelJumpLanding.Return -> jumpBack.returned(landing.from, location)
                null -> Unit
            }
            pendingLanding = null
            if (moved && boundaryDirection == null) writer.submit(progress(current.anchor), timerScope = scope)
        }
    })
    val latestFailure by rememberUpdatedState<(String) -> Unit>({ failure = it; loading = false; turning = false })
    DisposableEffect(view) {
        view.onPosition = { latestPosition(it) }
        view.onFailure = { latestFailure(it) }
        onDispose { if (!closing) writer.detach(flushMatured = false, chapterId = chapterId); view.dispose() }
    }
    LaunchedEffect(spine, reload) {
        val targetSpine = spine
        renderedSpine = -1
        view.beginSectionLoad()
        loading = true
        failure = null
        sections.retainAround(targetSpine, spineCount)
        illustrations.retainAround(targetSpine, spineCount)
        try {
            val html = sections.get(targetSpine)
            withContext(Dispatchers.Default) { illustrations.prepare(targetSpine, html, speculative = false) }
            withContext(Dispatchers.Main.immediate) {
                renderedSpine = targetSpine
                view.open(html, baseUrl, chapterId, savedAnchor, openLast,
                    if (preferences.automaticWritingStyle) null else preferences.vertical, savedLocation, preferences,
                    illustrations, targetSpine)
                renderedFonts = novelFontsJson(preferences.fonts)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Throwable) { failure = "Could not load this EPUB section."; loading = false }
    }
    LaunchedEffect(loading, failure, renderedSpine) {
        if (!loading && failure == null && renderedSpine == spine) sections.prefetchAround(spine, spineCount)
    }
    LaunchedEffect(menu) { onMenuChanged(menu); if (!menu) contentsList = false }
    LaunchedEffect(menu, bookmarks) { if (menu) bookmarks?.refresh() }
    LaunchedEffect(contentsList, contentsTab, contents) {
        if (contentsList && (bookmarks == null || contentsTab == 0) && contents?.state?.loaded == false) contents.refresh()
    }
    LaunchedEffect(position, spine, loading, writingStyle, fontSize, contents?.state?.entries) {
        currentContentsEntry = null
        if (!loading && contents?.state?.loaded == true) {
            val entries = contents.state.entries
            val parts = entries.filter { it.page == spine && it.part.isNotBlank() }.map { it.part }.distinct()
            val reached = suspendCancellableCoroutine<Set<String>?> { continuation ->
                view.contentsParts(parts) { if (continuation.isActive) continuation.resume(it) }
            }
            currentContentsEntry = currentNovelContentsEntry(entries, spine, reached.orEmpty())
        }
    }
    LaunchedEffect(menu, position, spine, loading, turning, writingStyle, fontSize,
        bookmarks?.state?.items, bookmarks?.state?.loaded, bookmarks?.state?.loading) {
        bookmarkContext = null
        if (menu && !loading && !turning && bookmarks?.state?.loaded == true) {
            val items = bookmarks.state.items.filter { it.pageNumber == spine }
            bookmarkContext = suspendCancellableCoroutine { continuation ->
                view.bookmarkContext(items) { if (continuation.isActive) continuation.resume(it) }
            }
            if (bookmarkContext == null) bookmarkPositionError = "Could not locate this page. Reopen the menu to retry."
        }
    }
    LaunchedEffect(pendingBookmarkAnchor, loading) {
        val anchor = pendingBookmarkAnchor ?: return@LaunchedEffect
        if (loading || closing || failure != null) return@LaunchedEffect
        pendingBookmarkAnchor = null
        turning = true
        view.jumpToBookmark(anchor) { error ->
            turning = false
            bookmarkPositionError = error
            if (error != null && !menu) Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            if (error == null) {
                position?.let { jumpBack.jumped(it.jumpLocation(reachedSpine)) }
                contentsList = false; menu = false
            }
        }
    }
    BackHandler { when { illustration != null -> illustration = null; contentsList && menu -> contentsList = false; menu -> menu = false; else -> close() } }
    ReaderKeyEffect(
        if (rightToLeft) ReaderReadingDirection.RightToLeft else ReaderReadingDirection.LeftToRight,
        volumeKeys, isBlocked = { illustration != null || menu || dragging || chapterSwitching || closing || failure != null },
        onTurn = { turn(if (it == ReaderTurnDirection.Next) 1 else -1) }
    )

    BoxWithConstraints(Modifier.fillMaxSize().background(Color(colors.background))) {
        fun openIllustration(point: androidx.compose.ui.geometry.Offset) {
            if (illustrationLookup || menu || loading || turning || chapterSwitching || closing || boundary != null || failure != null) return
            val targetSpine = spine
            val targetScreen = position?.screen
            illustrationLookup = true
            // Geometry is queried at the gesture: an image can finish after the last position report.
            view.illustrationAt(point) { url ->
                illustrationLookup = false
                if (url != null && targetSpine == spine && targetScreen == position?.screen && !menu && !loading &&
                    !turning && !closing && !chapterSwitching && failure == null && boundary == null && novelResourceAllowed(url, baseUrl, chapterId)) {
                    queuedTurns = emptyList()
                    illustrationZoom = pendingIllustrationZoom
                    illustration = url
                }
            }
        }
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        previousFrame?.let { Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        ReaderTapLayer(
            ReaderGestureConfig(
                rightToLeft = rightToLeft,
                onNextSpread = { turn(1) }, onPreviousSpread = { turn(-1) },
                onNextSingle = { turn(1) }, onPreviousSingle = { turn(-1) },
                onCenterTap = { if (illustration == null && boundary == null && !chapterSwitching && !closing) menu = !menu },
                onDoubleTap = { point -> pendingIllustrationZoom = ReaderZoomPanState(); openIllustration(point) },
                onTransform = { scale, pan, focal ->
                    if (illustration != null) {
                        illustrationZoom = illustrationZoom.withTransform(scale, pan, focal, 1f,
                            constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                    } else {
                        if (!illustrationLookup) pendingIllustrationZoom = ReaderZoomPanState()
                        pendingIllustrationZoom = pendingIllustrationZoom.withTransform(scale, pan, focal, 1f,
                            constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
                        openIllustration(focal)
                    }
                },
                interceptTap = intercept@ { tap, fallback ->
                    // With the menu open, the centre closes it; side taps reach turn(), which ignores them.
                    if (menu) return@intercept fallback()
                    if (illustration != null || chapterSwitching || closing || dragging) return@intercept
                    val snapshot = position
                    val link = if (!loading && !turning && failure == null && boundary == null && renderedSpine == spine &&
                        snapshot?.viewportWidthPx == view.width && snapshot.viewportHeightPx == view.height)
                        novelLinkAt(snapshot.links, tap.x, tap.y, view.width, view.height, spine, spineCount) else NovelLink.None
                    when (link) {
                        NovelLink.None -> fallback()
                        is NovelLink.Internal -> openLocation(link.page, link.anchor)
                        is NovelLink.External -> {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                            }) }.onFailure { Toast.makeText(context, "Could not open this link in a browser.", Toast.LENGTH_SHORT).show() }
                        }
                        NovelLink.Ignored -> Unit
                    }
                },
                turnVisualDistancePx = constraints.maxWidth.toFloat(),
                onTurnDragStart = { direction, _ -> dragging = true; dragDirection = direction; dragProgress = 0f },
                onTurnDrag = { direction, progress, _ -> dragDirection = direction; dragProgress = progress },
                onTurnDragEnd = { velocity ->
                    dragging = false
                    if (shouldCommitReaderTurn(dragProgress, velocity, dragDirection, preferences.rightToLeft, minimumFlingVelocity)) dragDirection?.let {
                        turn(if (it == ReaderTurnDirection.Next) 1 else -1)
                    }
                    dragDirection = null
                }, onTurnDragCancel = { dragging = false; dragDirection = null },
                closeSwipeEnabled = !menu && !loading && !turning && !chapterSwitching,
                closeVisualDistancePx = constraints.maxHeight.toFloat(),
                onCloseDrag = { dragging = true }, onCloseDragCancel = { dragging = false },
                onCloseDragEnd = { committed -> dragging = false; if (committed) close() }
            )
        )
        Box(Modifier.fillMaxSize().semantics {
            contentDescription = when {
                loading || failure != null -> "Loading EPUB"
                boundary != null -> "EPUB chapter boundary"
                else -> "EPUB page"
            }
            stateDescription = "Page ${spine + 1} / $spineCount • Screen ${(position?.screen ?: 0) + 1} / ${position?.count ?: 1}"
        })
        if (loading && previousFrame != null) {
            Text("...", color = Color(colors.text).copy(alpha = .45f),
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).semantics { contentDescription = "Loading EPUB section" })
        } else if (loading || failure != null) {
            Column(Modifier.align(Alignment.Center).background(Color(colors.background)).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(failure ?: "Opening EPUB...", color = Color(colors.text))
                if (failure != null) TextButton(onClick = { reload++ }) { Text("Retry") }
                TextButton(onClick = ::close) { Text("Back to series") }
            }
        }
        boundary?.let {
            ReaderChapterBoundaryScreen(seriesName, it, chapterSwitching, switchError != null,
                onContinue = ::continueChapter, onBackToSeries = ::close)
        }
        if (menu && contentsList && contents != null) {
            NovelContentsScreen(seriesName, contents.state, bookmarks?.state, contentsTab, currentContentsEntry,
                enabled = !loading && !turning && !chapterSwitching && !closing,
                feedback = bookmarkPositionError,
                onBack = { contentsList = false }, onDismiss = { contentsList = false; menu = false },
                onRefresh = { bookmarkPositionError = null; scope.launch {
                    if (bookmarks == null || contentsTab == 0) contents.refresh() else bookmarks.refresh()
                } },
                onTab = { bookmarkPositionError = null; contentsTab = it },
                onOpenContents = { openLocation(it.page, novelContentsAnchor(it.part)) },
                onOpenBookmark = { openLocation(it.pageNumber, it.bookScrollId) },
                onRemove = { scope.launch { bookmarks?.remove(it) } })
        } else if (menu) {
            val currentLocation = position?.takeIf { !loading && !turning && failure == null }
                ?.jumpLocation(reachedSpine)
            val returnTarget = currentLocation?.let(jumpBack::target)?.takeIf {
                it.page in 0 until spineCount && (it.page != spine || it.anchor != null || it.textPosition != null)
            }
            val bookmarkState = bookmarks?.state?.let { state -> ReaderBookmarkState(
                pages = if (bookmarkContext?.visible?.isNotEmpty() == true) setOf(spine) else emptySet(),
                loaded = state.loaded && bookmarkContext != null,
                loading = state.loading || checkingBookmark || loading || turning ||
                    (state.loaded && bookmarkContext == null && bookmarkPositionError == null),
                savingPage = spine.takeIf { state.saving }, message = state.message,
                error = bookmarkPositionError ?: state.error)
            }
            NovelReaderMenu(seriesName, currentChapter.menuIssueLabel, spine, spineCount, position,
                preferences.copy(writingStyle = if (position?.vertical ?: preferences.vertical) 1 else 0),
                enabled = !loading && failure == null && !turning,
                onBack = ::close, onDismiss = { menu = false },
                onWritingStyle = { writingStyle = it; persistOverrides(style = it); view.setVertical(it == 1) },
                onFontSize = { fontSizeOverride = it; persistOverrides(font = it) },
                onJumpToPage = { loadSpine(it, navigation = NovelJumpLanding.Jump) },
                jumpBackPage = returnTarget?.page,
                onJumpBack = {
                    if (returnTarget != null && currentLocation != null) {
                        val precise = returnTarget.textPosition?.let { "{\"text\":${it.text},\"offset\":${it.offset}}" }
                        val last = precise == null && returnTarget.lastScreen
                        if (returnTarget.page == spine) {
                            turning = true
                            moved = true
                            view.restoreReadingPosition(returnTarget.anchor, precise, last) { landed ->
                                if (renderedSpine == spine && !closing) {
                                    jumpBack.returned(currentLocation, landed.jumpLocation(spine))
                                }
                            }
                        } else {
                            loadSpine(returnTarget.page, last = last, anchor = returnTarget.anchor, precise = precise,
                                navigation = NovelJumpLanding.Return(currentLocation))
                        }
                    }
                },
                onBackground = { backgroundOverride = it.name; persistOverrides(background = it) },
                bookmarkState = bookmarkState,
                onOpenContents = { bookmarkPositionError = null; contentsList = true },
                showContents = contents != null,
                onBookmark = {
                    if (bookmarks != null && !checkingBookmark && !bookmarks.state.busy && !loading && !turning) {
                        checkingBookmark = true
                        val targetSpine = spine
                        scope.launch {
                            try {
                                if (!bookmarks.state.loaded) { bookmarkPositionError = null; bookmarks.refresh() }
                                else {
                                    val target = suspendCancellableCoroutine<NovelBookmarkContext?> { continuation ->
                                        view.bookmarkContext(bookmarks.state.items.filter { it.pageNumber == targetSpine }) {
                                            if (continuation.isActive) continuation.resume(it)
                                        }
                                    }
                                    if (target == null) bookmarkPositionError = "Could not locate this page. Reopen the menu to retry."
                                    else if (targetSpine == spine && menu && !closing && !loading) {
                                        bookmarks.toggle(targetSpine, target)
                                    }
                                }
                            } finally { checkingBookmark = false }
                        }
                    }
                })
        }
        illustration?.let { url ->
            ReaderIllustrationViewer(url, imageLoader, Color(colors.background), Color(colors.text),
                illustrationZoom, { illustrationZoom = it }, { illustration = null })
        }
    }
}
