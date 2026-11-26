package li.mof.kamigura.reader.internal

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.hypot
import li.mof.kamigura.reader.ReaderTurnDirection
import li.mof.kamigura.reader.readerTurnDirectionForDrag
import li.mof.kamigura.reader.readerTurnForDrag
import li.mof.kamigura.reader.readerTurnProgressForDrag

internal data class ReaderGestureConfig(
    val rightToLeft: Boolean,
    val turnVisualDistancePx: Float,
    // Curl starts the fold from the tapped corner.
    val onNextSpread: (Offset) -> Unit = {},
    val onPreviousSpread: (Offset) -> Unit = {},
    val onNextSingle: () -> Unit = {},
    val onPreviousSingle: () -> Unit = {},
    val onCenterTap: () -> Unit = {},
    val retryTargets: List<ReaderPageRetryTarget> = emptyList(),
    val onRetryPage: (Int) -> Unit = {},
    val zoomPanEnabled: Boolean = false,
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f,
    val panMaxX: Float = 0f,
    val panMaxY: Float = 0f,
    val onPan: (Float, Float) -> Unit = { _, _ -> },
    val onTurnDragStart: (ReaderTurnDirection, Offset) -> Unit = { _, _ -> },
    val onTurnDrag: (ReaderTurnDirection, Float, Offset) -> Unit = { _, _, _ -> },
    val onTurnDragEnd: (Float) -> Unit = {},
    val onTurnDragCancel: () -> Unit = {},
    val directionLockEnabled: Boolean = false,
    val closeSwipeEnabled: Boolean = false,
    val closeVisualDistancePx: Float = 1f,
    val onCloseDrag: (Float) -> Unit = {},
    val onCloseDragEnd: (Boolean) -> Unit = {},
    val onCloseDragCancel: () -> Unit = {},
    val onDoubleTap: (Offset) -> Unit = {},
    val onTransform: (Float, Offset, Offset) -> Unit = { _, _, _ -> },
    val interceptTap: ((Offset, () -> Unit) -> Unit)? = null
)

@Composable
internal fun ReaderTapLayer(gestures: ReaderGestureConfig) {
    val latest = rememberUpdatedState(gestures)
    val density = LocalDensity.current
    Box(
        Modifier
            .fillMaxSize()
            .readerPinchZoom(latest)
            .readerGestures(latest)
    ) {
        // These targets expose accessibility actions only. readerGestures still owns all
        // pointer input, including drags starting on Retry; its picture belongs to the page.
        gestures.retryTargets.forEach { target ->
            Box(Modifier
                .offset { IntOffset(target.bounds.left.toInt(), target.bounds.top.toInt()) }
                .size(with(density) { target.bounds.width.toDp() }, with(density) { target.bounds.height.toDp() })
                .semantics {
                    role = Role.Button
                    val action = if (target.cancelsLoad) "Cancel" else "Retry"
                    contentDescription = "$action page ${target.page + 1}"
                    if (target.enabled) {
                        onClick(action) { latest.value.onRetryPage(target.page); true }
                    } else {
                        disabled()
                        stateDescription = "Retrying"
                    }
                })
        }
    }
}

private fun Modifier.readerPinchZoom(gestures: State<ReaderGestureConfig>): Modifier {
    val current by gestures
    return pointerInput(Unit) {
        awaitEachGesture {
            var lastCentroid: Offset? = null
            var lastSpan = 0f

            while (true) {
                val event = awaitPointerEvent()
                val pressedChanges = event.changes.filter { it.pressed }
                if (pressedChanges.isEmpty()) break
                if (pressedChanges.size < 2) {
                    lastCentroid = null
                    lastSpan = 0f
                    continue
                }

                var centroidX = 0f
                var centroidY = 0f
                pressedChanges.forEach { change ->
                    centroidX += change.position.x
                    centroidY += change.position.y
                }
                val centroid = Offset(
                    x = centroidX / pressedChanges.size,
                    y = centroidY / pressedChanges.size
                )
                val span = pressedChanges
                    .map { (it.position - centroid).getDistance() }
                    .average()
                    .toFloat()

                val previousCentroid = lastCentroid
                if (previousCentroid != null && lastSpan > 0f && span > 0f) {
                    current.onTransform(span / lastSpan, centroid - previousCentroid, centroid)
                    pressedChanges.forEach { it.consume() }
                }

                lastCentroid = centroid
                lastSpan = span
            }
        }
    }
}

private fun Modifier.readerGestures(gestures: State<ReaderGestureConfig>): Modifier {
    val current by gestures
    // Read the current config without restarting pointerInput in the middle of a gesture.
    return pointerInput(Unit) {
        var totalDragX = 0f
        var gestureDragX = 0f
        var gestureDragY = 0f
        var dragMode = ReaderDragMode.Pending
        var closeDragOffsetY = 0f
        var activePanX = 0f
        var activePanY = 0f
        var dragStartedAtNegativePanEdge = false
        var dragStartedAtPositivePanEdge = false
        var gestureStartPosition = Offset.Zero
        var velocityTracker = VelocityTracker()
        var lockedTurnDirection: ReaderTurnDirection? = null
        val panEdgeTolerancePx = 1f
        val horizontalIntentSlopPx = 8f
        val directionLockSlopPx = 4f
        val verticalCloseIntentSlopPx = 12f
        val tapMoveSlopPx = directionLockSlopPx
        val doubleTapSlopPx = 64f
        val longPressTimeoutMillis = 500L
        val doubleTapTimeoutMillis = 300L
        var pendingCenterTap: ReaderPendingCenterTap? = null

        fun closeMaxDragPx(): Float = current.closeVisualDistancePx.coerceAtLeast(1f)

        fun closeCommitDistancePx(): Float = closeMaxDragPx() * 0.18f

        fun resetDragState() {
            totalDragX = 0f
            gestureDragX = 0f
            gestureDragY = 0f
            dragMode = ReaderDragMode.Pending
            closeDragOffsetY = 0f
            activePanX = current.panOffsetX
            activePanY = current.panOffsetY
            dragStartedAtNegativePanEdge = activePanX <= -current.panMaxX + panEdgeTolerancePx
            dragStartedAtPositivePanEdge = activePanX >= current.panMaxX - panEdgeTolerancePx
            lockedTurnDirection = null
        }

        fun finishDrag() {
            when (dragMode) {
                ReaderDragMode.VerticalClose -> {
                    current.onCloseDragEnd(closeDragOffsetY >= closeCommitDistancePx())
                }
                ReaderDragMode.HorizontalTurn,
                ReaderDragMode.ZoomEdgeTurn -> current.onTurnDragEnd(velocityTracker.calculateVelocity().x)
                ReaderDragMode.Pending -> Unit
            }
        }

        fun cancelDrag() {
            when (dragMode) {
                ReaderDragMode.VerticalClose -> current.onCloseDragCancel()
                ReaderDragMode.HorizontalTurn,
                ReaderDragMode.ZoomEdgeTurn -> current.onTurnDragCancel()
                ReaderDragMode.Pending -> Unit
            }
        }

        fun tapZone(position: Offset): ReaderTapZone {
            val thirdWidth = size.width / 3f
            return when {
                position.x < thirdWidth -> ReaderTapZone.Left
                position.x >= thirdWidth * 2f -> ReaderTapZone.Right
                else -> ReaderTapZone.Center
            }
        }

        fun tap(position: Offset, fallback: () -> Unit) {
            val interceptor = current.interceptTap
            if (interceptor == null) fallback() else interceptor(position, fallback)
        }

        fun edgeTap(leftEdge: Boolean, position: Offset) = tap(position) {
            val config = current
            if (!config.zoomPanEnabled) {
                if (leftEdge == config.rightToLeft) config.onNextSpread(position) else config.onPreviousSpread(position)
            }
        }

        fun edgeLongPress(leftEdge: Boolean) {
            val config = current
            if (!config.zoomPanEnabled) {
                if (leftEdge == config.rightToLeft) config.onNextSingle() else config.onPreviousSingle()
            }
        }

        fun flushPendingCenterTap() {
            pendingCenterTap?.let { pending ->
                pendingCenterTap = null
                tap(pending.position) { current.onCenterTap() }
            }
        }

        fun dropPendingCenterTap() {
            pendingCenterTap = null
        }

        fun handleTap(position: Offset, uptimeMillis: Long) {
            val retry = current.retryTargets.firstOrNull { it.bounds.contains(position) }
            if (retry != null) {
                if (retry.enabled) current.onRetryPage(retry.page)
                flushPendingCenterTap()
                return
            }
            when (tapZone(position)) {
                ReaderTapZone.Left -> {
                    flushPendingCenterTap()
                    edgeTap(leftEdge = true, position)
                }
                ReaderTapZone.Right -> {
                    flushPendingCenterTap()
                    edgeTap(leftEdge = false, position)
                }
                ReaderTapZone.Center -> {
                    val pending = pendingCenterTap
                    if (
                        pending != null &&
                        uptimeMillis - pending.uptimeMillis <= doubleTapTimeoutMillis &&
                        (position - pending.position).getDistance() <= doubleTapSlopPx
                    ) {
                        pendingCenterTap = null
                        current.onDoubleTap(position)
                    } else {
                        pendingCenterTap = ReaderPendingCenterTap(position, uptimeMillis)
                    }
                }
            }
        }

        fun handleLongPress(position: Offset) {
            flushPendingCenterTap()
            when (tapZone(position)) {
                ReaderTapZone.Left -> edgeLongPress(leftEdge = true)
                ReaderTapZone.Right -> edgeLongPress(leftEdge = false)
                ReaderTapZone.Center -> Unit
            }
        }

        fun turnDirectionForDrag(): ReaderTurnDirection {
            val direction = readerTurnDirectionForDrag(
                dragX = totalDragX,
                rightToLeft = current.rightToLeft,
                lockedDirection = lockedTurnDirection,
                directionLockEnabled = current.directionLockEnabled
            )
            if (current.directionLockEnabled) {
                lockedTurnDirection = direction
            }
            return direction
        }

        fun turnProgressForDrag(direction: ReaderTurnDirection): Float =
            readerTurnProgressForDrag(
                dragX = totalDragX,
                rightToLeft = current.rightToLeft,
                direction = direction,
                visualDistancePx = current.turnVisualDistancePx,
                directionLockEnabled = current.directionLockEnabled
            )

        fun handleDrag(change: PointerInputChange, dragAmount: Offset) {
            gestureDragX += dragAmount.x
            gestureDragY += dragAmount.y
            if (current.zoomPanEnabled) {
                if (dragMode == ReaderDragMode.ZoomEdgeTurn) {
                    totalDragX += dragAmount.x
                    val direction = turnDirectionForDrag()
                    current.onTurnDrag(
                        direction,
                        turnProgressForDrag(direction),
                        change.position
                    )
                    change.consume()
                    return
                }

                val stillAtStartedNegativeEdge =
                    current.panMaxX > 0f &&
                        dragStartedAtNegativePanEdge &&
                        activePanX <= -current.panMaxX + panEdgeTolerancePx
                val stillAtStartedPositiveEdge =
                    current.panMaxX > 0f &&
                        dragStartedAtPositivePanEdge &&
                        activePanX >= current.panMaxX - panEdgeTolerancePx
                val draggingOutFromStartEdge =
                    (stillAtStartedNegativeEdge && dragAmount.x < 0f) ||
                        (stillAtStartedPositiveEdge && dragAmount.x > 0f)
                val horizontalIntent =
                    abs(gestureDragX) >= horizontalIntentSlopPx &&
                        abs(gestureDragX) > abs(gestureDragY) * 1.2f
                if (!draggingOutFromStartEdge || !horizontalIntent) {
                    activePanX = (activePanX + dragAmount.x).coerceIn(-current.panMaxX, current.panMaxX)
                    activePanY = (activePanY + dragAmount.y).coerceIn(-current.panMaxY, current.panMaxY)
                    current.onPan(activePanX, activePanY)
                    change.consume()
                    return
                }

                totalDragX = gestureDragX
                dragMode = ReaderDragMode.ZoomEdgeTurn
                val direction = readerTurnForDrag(totalDragX, current.rightToLeft)
                lockedTurnDirection = if (current.directionLockEnabled) direction else null
                current.onTurnDragStart(direction, gestureStartPosition)
                current.onTurnDrag(
                    direction,
                    turnProgressForDrag(direction),
                    change.position
                )
                change.consume()
                return
            }

            if (dragMode == ReaderDragMode.VerticalClose) {
                closeDragOffsetY = gestureDragY.coerceIn(0f, closeMaxDragPx())
                current.onCloseDrag(closeDragOffsetY)
                change.consume()
                return
            }

            if (dragMode == ReaderDragMode.HorizontalTurn) {
                totalDragX += dragAmount.x
                val direction = turnDirectionForDrag()
                current.onTurnDrag(
                    direction,
                    turnProgressForDrag(direction),
                    change.position
                )
                change.consume()
                return
            }

            val absGestureX = abs(gestureDragX)
            val hasDirectionIntent = hypot(gestureDragX, gestureDragY) >= directionLockSlopPx
            val downwardCloseIntent =
                current.closeSwipeEnabled &&
                    gestureDragY >= verticalCloseIntentSlopPx &&
                    gestureDragY > absGestureX * 1.4f
            // A downward-leaning drag that hasn't yet reached the close slop: the turn lock
            // fires at only 4px, well below the 12px close slop, so a slow downward swipe
            // would otherwise be captured as a page turn before it could ever register as a
            // close. Stay Pending while it still leans vertical so the close gesture has a
            // chance to engage; it falls through to a turn once it leans horizontal.
            val downwardLeaning =
                current.closeSwipeEnabled &&
                    gestureDragY > 0f &&
                    gestureDragY > absGestureX * 1.4f
            if (!hasDirectionIntent || (downwardLeaning && !downwardCloseIntent)) {
                change.consume()
                return
            }

            when {
                downwardCloseIntent -> {
                    dragMode = ReaderDragMode.VerticalClose
                    closeDragOffsetY = gestureDragY.coerceIn(0f, closeMaxDragPx())
                    current.onCloseDrag(closeDragOffsetY)
                }
                else -> {
                    totalDragX = gestureDragX
                    dragMode = ReaderDragMode.HorizontalTurn
                    val direction = readerTurnForDrag(totalDragX, current.rightToLeft)
                    lockedTurnDirection = if (current.directionLockEnabled) direction else null
                    current.onTurnDragStart(direction, gestureStartPosition)
                    current.onTurnDrag(
                        direction,
                        turnProgressForDrag(direction),
                        change.position
                    )
                }
            }
            change.consume()
        }

        awaitEachGesture {
            val down = if (pendingCenterTap != null) {
                withTimeoutOrNull(doubleTapTimeoutMillis) {
                    awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                } ?: run {
                    flushPendingCenterTap()
                    return@awaitEachGesture
                }
            } else {
                awaitFirstDown(
                    requireUnconsumed = false,
                    pass = PointerEventPass.Initial
                )
            }
            pendingCenterTap?.let { pending ->
                if ((down.position - pending.position).getDistance() > doubleTapSlopPx) {
                    flushPendingCenterTap()
                }
            }
            resetDragState()
            gestureStartPosition = down.position
            velocityTracker = VelocityTracker()
            velocityTracker.addPosition(down.uptimeMillis, down.position)
            var previousPosition = down.position
            val pointerId = down.id
            var lastEventUptimeMillis = down.uptimeMillis
            var tapCandidate = true
            var longPressFired = false

            while (true) {
                val timeUntilLongPressMillis = longPressTimeoutMillis -
                    (lastEventUptimeMillis - down.uptimeMillis)
                val event = if (tapCandidate && !longPressFired && timeUntilLongPressMillis > 0L) {
                    withTimeoutOrNull(timeUntilLongPressMillis) {
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                } else {
                    awaitPointerEvent(PointerEventPass.Initial)
                }
                if (event == null) {
                    if (tapCandidate && !longPressFired) {
                        handleLongPress(down.position)
                        longPressFired = true
                        tapCandidate = false
                        continue
                    } else {
                        finishDrag()
                        break
                    }
                }
                val pressedChanges = event.changes.filter { it.pressed }
                if (pressedChanges.size > 1) {
                    dropPendingCenterTap()
                    cancelDrag()
                    break
                }

                val change = event.changes.firstOrNull { it.id == pointerId }
                if (change == null || !change.pressed) {
                    val release = event.changes.firstOrNull { it.id == pointerId }
                    if (tapCandidate && !longPressFired) {
                        handleTap(
                            position = release?.position ?: previousPosition,
                            uptimeMillis = release?.uptimeMillis ?: lastEventUptimeMillis
                        )
                    } else {
                        finishDrag()
                    }
                    break
                }
                lastEventUptimeMillis = change.uptimeMillis
                velocityTracker.addPosition(change.uptimeMillis, change.position)

                val dragAmount = change.position - previousPosition
                previousPosition = change.position
                if (longPressFired) {
                    change.consume()
                    continue
                }
                if (dragAmount != Offset.Zero) {
                    if (tapCandidate && (change.position - down.position).getDistance() >= tapMoveSlopPx) {
                        tapCandidate = false
                        dropPendingCenterTap()
                    }
                    if (tapCandidate) {
                        change.consume()
                    }
                    handleDrag(change, dragAmount)
                }
            }
        }
    }
}

