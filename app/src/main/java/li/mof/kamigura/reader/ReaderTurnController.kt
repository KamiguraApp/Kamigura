package li.mof.kamigura.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import eu.wewox.pagecurl.ExperimentalPageCurlApi
import eu.wewox.pagecurl.config.PageCurlConfig
import eu.wewox.pagecurl.page.PageCurlState
import eu.wewox.pagecurl.page.PageCurlTurnDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import li.mof.kamigura.FileDimensionDto
import li.mof.kamigura.reader.internal.ReaderChapterBoundary
import li.mof.kamigura.reader.internal.ReaderChapterEntry
import li.mof.kamigura.reader.internal.ReaderChapterNeighbors
import li.mof.kamigura.reader.internal.ReaderPageLayout
import li.mof.kamigura.reader.internal.pageIsWide
import li.mof.kamigura.reader.internal.readerPageLayout

internal const val ReaderSpreadCurlVisualCurrent = 1

@Stable
internal class ReaderTurnState {
    var activeTransition by mutableStateOf<ReaderPageTransition?>(null)
    var transitionProgress by mutableFloatStateOf(0f)
    var transitionSettling by mutableStateOf(false)
    var activeCurlDirection by mutableStateOf<ReaderTurnDirection?>(null)
    var activeCurlTargetPage by mutableStateOf<Int?>(null)
    var curlDragStartPointer by mutableStateOf<Offset?>(null)
    var curlDragProgress by mutableFloatStateOf(0f)
    var queuedTurn by mutableStateOf<PendingReaderTurn?>(null)
    var dragBoundaryDirection by mutableStateOf<ReaderTurnDirection?>(null)
    var chapterBoundary by mutableStateOf<ReaderChapterBoundary?>(null)
    var boundaryDragDirection by mutableStateOf<ReaderTurnDirection?>(null)
    var boundaryDragProgress by mutableFloatStateOf(0f)
    private var pendingZoomLandingDirection by mutableStateOf<ReaderTurnDirection?>(null)

    fun resetForChapter() {
        resetSlide()
        resetCurlRoute()
        queuedTurn = null
        chapterBoundary = null
        resetChapterBoundaryDrag()
    }

    fun resetSlide() {
        activeTransition = null
        transitionProgress = 0f
        transitionSettling = false
    }

    fun finishCurl() {
        activeCurlDirection = null
        activeCurlTargetPage = null
    }

    fun resetCurlRoute() {
        releaseCurlDrag()
        activeCurlTargetPage = null
    }

    fun releaseCurlDrag() {
        // Keep the target visible under the flap until the PageCurl settle animation ends.
        activeCurlDirection = null
        curlDragStartPointer = null
        curlDragProgress = 0f
        dragBoundaryDirection = null
    }

    fun resetChapterBoundaryDrag() {
        boundaryDragDirection = null
        boundaryDragProgress = 0f
    }

    fun rememberZoomLanding(direction: ReaderTurnDirection) {
        pendingZoomLandingDirection = direction
    }

    fun consumeZoomLanding(): ReaderTurnDirection? =
        pendingZoomLandingDirection.also { pendingZoomLandingDirection = null }
}

internal class ReaderChapterTurns(
    private val state: ReaderTurnState,
    private val page: () -> Int,
    private val currentChapter: () -> ReaderChapterEntry,
    private val neighbors: () -> ReaderChapterNeighbors,
    private val isSwitching: () -> Boolean,
    private val onComplete: (exitAfter: Boolean) -> Unit,
    private val onReset: (exitAfter: Boolean) -> Unit,
    private val onSwitch: (ReaderChapterEntry, openAtLastPage: Boolean) -> Unit,
    private val onReturn: () -> Unit,
    private val rtl: Boolean,
    private val minimumFlingVelocity: Float
) {
    fun runPastEdge(direction: ReaderTurnDirection, completeWhenPastEnd: Boolean) {
        val chapters = neighbors()
        val neighbor = when (direction) {
            ReaderTurnDirection.Next -> {
                if (!completeWhenPastEnd) return
                onComplete(chapters.next == null)
                chapters.next
            }
            ReaderTurnDirection.Previous -> {
                if (page() != 0) return
                onReset(chapters.previous == null)
                chapters.previous
            }
        }
        if (neighbor != null) state.chapterBoundary = ReaderChapterBoundary(direction, currentChapter(), neighbor)
    }

    fun continueFromBoundary() {
        val boundary = state.chapterBoundary ?: return
        onSwitch(boundary.neighbor, boundary.direction == ReaderTurnDirection.Previous)
    }

    fun turnBoundary(direction: ReaderTurnDirection) {
        val boundary = state.chapterBoundary ?: return
        if (direction == boundary.direction) {
            continueFromBoundary()
        } else if (!isSwitching()) {
            state.chapterBoundary = null
            state.resetChapterBoundaryDrag()
            onReturn()
        }
    }

    fun updateBoundaryDrag(direction: ReaderTurnDirection, progress: Float) {
        state.boundaryDragDirection = direction
        state.boundaryDragProgress = progress
    }

    fun settleBoundaryDrag(velocityX: Float) {
        val direction = state.boundaryDragDirection
        if (direction != null && shouldCommitReaderTurn(
                progress = state.boundaryDragProgress,
                velocityX = velocityX,
                direction = direction,
                rightToLeft = rtl,
                minimumFlingVelocity = minimumFlingVelocity
            )) {
            turnBoundary(direction)
        }
        state.resetChapterBoundaryDrag()
    }
}

@OptIn(ExperimentalPageCurlApi::class)
internal class ReaderTurnController(
    private val state: ReaderTurnState,
    private val scope: CoroutineScope,
    private val chapterTurns: ReaderChapterTurns,
    private val page: () -> Int,
    private val pages: Int,
    private val pageDimensions: Map<Int, FileDimensionDto>,
    private val layout: ReaderPageLayout,
    private val portrait: Boolean,
    private val rtl: Boolean,
    private val viewportWidthPx: Float,
    private val showingFinalPage: Boolean,
    private val useCurl: Boolean,
    private val useSpreadCurl: Boolean,
    private val portraitCurlState: PageCurlState,
    private val spreadCurlState: PageCurlState,
    private val animate: Boolean,
    private val minimumFlingVelocity: Float,
    private val isZoomed: () -> Boolean,
    private val onLand: (Int, spreadShift: Boolean) -> Unit
) {
    private val curlState get() = if (useSpreadCurl) spreadCurlState else portraitCurlState

    fun requestTurn(direction: ReaderTurnDirection, step: Int, completeWhenPastEnd: Boolean, tapPosition: Offset? = null) {
        if (curlRouteForTurn(direction, step, completeWhenPastEnd)) {
            requestCurlTurn(direction, step, completeWhenPastEnd, tapPosition)
        } else {
            requestSlideTurn(direction, step, completeWhenPastEnd)
        }
    }

    // Shift still slides over a mounted PageCurl, so the base pages do not have to reload.
    fun requestSingleStep(direction: ReaderTurnDirection, completeWhenPastEnd: Boolean) {
        requestSlideTurn(direction, 1, completeWhenPastEnd, spreadShift = !portrait && !layout.singlePage)
    }

    fun replayQueuedTurn() {
        val pending = state.queuedTurn ?: return
        if (state.activeTransition != null || state.transitionSettling) return
        state.queuedTurn = null
        if (pending.slideOnly) {
            requestSlideTurn(pending.direction, pending.step, pending.completeWhenPastEnd, pending.spreadShift)
        } else {
            requestTurn(pending.direction, pending.step, pending.completeWhenPastEnd)
        }
    }

    private fun turnTarget(direction: ReaderTurnDirection, step: Int, completeWhenPastEnd: Boolean): Int? =
        readerTurnTargetPage(page(), pages, direction, step, completeWhenPastEnd)

    private fun step(direction: ReaderTurnDirection): Int =
        if (direction == ReaderTurnDirection.Next) layout.nextStep else layout.previousStep

    private fun curlTurnStep(direction: ReaderTurnDirection): Int = if (useSpreadCurl) step(direction) else 1

    private fun pageCurlDirection(direction: ReaderTurnDirection): PageCurlTurnDirection =
        when (direction) {
            ReaderTurnDirection.Next -> PageCurlTurnDirection.Forward
            ReaderTurnDirection.Previous -> PageCurlTurnDirection.Backward
        }

    private fun curlPointer(position: Offset): Offset =
        if (rtl) Offset(viewportWidthPx - position.x, position.y) else position

    private fun curlTurnTargetEligible(target: Int): Boolean {
        if (!useSpreadCurl) return true
        // A centred landscape single cannot land on the spine, unlike a wide page or spread.
        val targetLayout = readerPageLayout(target, pages, portrait, pageDimensions)
        return !targetLayout.singlePage || pageDimensions.pageIsWide(target)
    }

    private fun curlRouteForTurn(direction: ReaderTurnDirection, step: Int, completeWhenPastEnd: Boolean): Boolean {
        if (!(useCurl && (useSpreadCurl || step == 1))) return false
        val target = turnTarget(direction, step, completeWhenPastEnd)
        // A boundary turn stays on the curl route for edge resistance.
        return target == null || curlTurnTargetEligible(target)
    }

    private fun requestCurlTurn(direction: ReaderTurnDirection, step: Int, completeWhenPastEnd: Boolean, tapPosition: Offset?) {
        // A slide (spread shift or centred-page fallback) may be covering the curl.
        if (state.transitionSettling || state.activeTransition != null) {
            state.queuedTurn = PendingReaderTurn(direction, step, completeWhenPastEnd)
            return
        }
        val target = turnTarget(direction, step, completeWhenPastEnd)
        if (target == null) {
            chapterTurns.runPastEdge(direction, completeWhenPastEnd)
            return
        }
        state.activeCurlDirection = direction
        state.activeCurlTargetPage = target
        val curlTapPosition = tapPosition?.let(::curlPointer)
        scope.launch {
            when (pageCurlDirection(direction)) {
                PageCurlTurnDirection.Forward -> curlState.next(tapPosition = curlTapPosition)
                PageCurlTurnDirection.Backward -> curlState.prev(tapPosition = curlTapPosition)
            }
            land(direction, target)
            if (useSpreadCurl) curlState.snapTo(ReaderSpreadCurlVisualCurrent)
            state.finishCurl()
        }
    }

    private fun requestSlideTurn(direction: ReaderTurnDirection, step: Int, completeWhenPastEnd: Boolean,
                                 spreadShift: Boolean = false) {
        if (state.transitionSettling || state.activeTransition != null) {
            state.queuedTurn = PendingReaderTurn(direction, step, completeWhenPastEnd, slideOnly = true, spreadShift = spreadShift)
            return
        }
        val target = turnTarget(direction, step, completeWhenPastEnd)
        if (target == null) {
            chapterTurns.runPastEdge(direction, completeWhenPastEnd)
            return
        }
        if (!animate) {
            land(direction, target, spreadShift)
            return
        }
        state.activeTransition = slideTransition(target, direction, step, spreadShift)
        state.transitionProgress = 0f
        settleTransition(commit = true, completeWhenPastEnd = completeWhenPastEnd)
    }

    private fun slideTransition(target: Int, direction: ReaderTurnDirection, step: Int, spreadShift: Boolean = false) =
        ReaderPageTransition(page(), target, direction, readerSlideDistanceFraction(step, portrait, layout.singlePage), spreadShift)

    private fun land(direction: ReaderTurnDirection, target: Int, spreadShift: Boolean = false) {
        if (isZoomed()) state.rememberZoomLanding(direction)
        onLand(target, spreadShift)
    }

    private fun settleTransition(commit: Boolean, completeWhenPastEnd: Boolean) {
        val transition = state.activeTransition
        if (transition == null) {
            val boundaryDirection = state.dragBoundaryDirection
            state.dragBoundaryDirection = null
            if (commit && boundaryDirection != null) {
                chapterTurns.runPastEdge(boundaryDirection, completeWhenPastEnd)
            }
            state.transitionProgress = 0f
            return
        }

        fun landTransition() = land(transition.direction, transition.targetPage, transition.spreadShift)
        if (!animate) {
            if (commit) landTransition()
            state.resetSlide()
            return
        }
        state.transitionSettling = true
        scope.launch {
            Animatable(state.transitionProgress).animateTo(
                targetValue = if (commit) 1f else 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            ) {
                state.transitionProgress = value
            }
            if (commit) {
                landTransition()
                withFrameNanos { }
            }
            state.resetSlide()
        }
    }

    fun beginDrag(pointer: Offset) {
        if (useCurl) {
            state.curlDragStartPointer = pointer
            state.curlDragProgress = 0f
        }
    }

    private fun completesAtEdge(direction: ReaderTurnDirection): Boolean =
        direction == ReaderTurnDirection.Next && showingFinalPage

    fun updateDrag(direction: ReaderTurnDirection, progress: Float, pointer: Offset) {
        if (useCurl) {
            // A drag-driven slide fallback still needs its own drag frames; only a settling
            // slide blocks a new curl here.
            if (state.activeCurlDirection == null && state.transitionSettling) return
            if (updateCurlDrag(direction, pointer)) {
                state.curlDragProgress = progress
                return
            }
        }
        if (state.transitionSettling) return
        if (state.activeTransition?.direction != direction) {
            val step = step(direction)
            val target = turnTarget(direction, step, completesAtEdge(direction))
            state.activeTransition = target?.let { slideTransition(it, direction, step) }
            state.dragBoundaryDirection = if (target == null) direction else null
        }
        state.transitionProgress = progress
    }

    private fun updateCurlDrag(direction: ReaderTurnDirection, pointer: Offset): Boolean {
        if (state.activeCurlDirection == direction) {
            scope.launch { curlState.dragTurnTo(curlPointer(pointer)) }
            return true
        }

        val target = turnTarget(direction, curlTurnStep(direction), completesAtEdge(direction))
        if (target != null && !curlTurnTargetEligible(target)) return false
        state.dragBoundaryDirection = if (target == null) direction else null
        state.activeCurlDirection = direction
        state.activeCurlTargetPage = target
        if (target != null) {
            val start = state.curlDragStartPointer ?: pointer
            val pointerBehavior = if (useSpreadCurl) {
                PageCurlConfig.DragInteraction.PointerBehavior.PageEdge
            } else {
                PageCurlConfig.DragInteraction.PointerBehavior.Default
            }
            scope.launch {
                if (useSpreadCurl) curlState.snapTo(ReaderSpreadCurlVisualCurrent)
                if (curlState.beginTurn(pageCurlDirection(direction), curlPointer(start), pointerBehavior)) {
                    curlState.dragTurnTo(curlPointer(pointer))
                }
            }
        }
        return true
    }

    private fun shouldCommit(progress: Float, velocityX: Float, direction: ReaderTurnDirection?): Boolean =
        shouldCommitReaderTurn(progress, velocityX, direction, rtl, minimumFlingVelocity)

    fun settleDrag(velocityX: Float) {
        val curlDirection = state.activeCurlDirection
        if (useCurl && curlDirection != null) {
            val commit = shouldCommit(state.curlDragProgress, velocityX, curlDirection)
            val boundaryDirection = state.dragBoundaryDirection
            val target = turnTarget(curlDirection, curlTurnStep(curlDirection), completesAtEdge(curlDirection))
            state.releaseCurlDrag()
            state.activeCurlTargetPage = target
            if (commit && boundaryDirection != null) {
                state.activeCurlTargetPage = null
                chapterTurns.runPastEdge(boundaryDirection, completesAtEdge(boundaryDirection))
                return
            }
            scope.launch {
                curlState.settleTurn(commit)
                if (commit) {
                    if (isZoomed()) state.rememberZoomLanding(curlDirection)
                    target?.let { onLand(it, false) }
                }
                if (useSpreadCurl) curlState.snapTo(ReaderSpreadCurlVisualCurrent)
                state.activeCurlTargetPage = null
            }
            return
        }

        val boundary = state.dragBoundaryDirection
        settleTransition(
            commit = shouldCommit(state.transitionProgress, velocityX, state.activeTransition?.direction ?: boundary),
            completeWhenPastEnd = boundary != null && completesAtEdge(boundary)
        )
    }

    fun cancelDrag() {
        if (useCurl && state.activeCurlDirection != null) {
            state.releaseCurlDrag()
            scope.launch {
                curlState.settleTurn(commit = false)
                if (useSpreadCurl) curlState.snapTo(ReaderSpreadCurlVisualCurrent)
                state.activeCurlTargetPage = null
            }
            return
        }
        settleTransition(commit = false, completeWhenPastEnd = false)
    }
}
