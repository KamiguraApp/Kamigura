package li.mof.kamigura.reader

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTurnStateTest {
    @Test fun releasingCurlDragKeepsTheIncomingPageUntilSettleEnds() {
        val state = ReaderTurnState().apply {
            activeCurlDirection = ReaderTurnDirection.Next
            activeCurlTargetPage = 3
            curlDragStartPointer = Offset(12f, 34f)
            curlDragProgress = 0.5f
            dragBoundaryDirection = ReaderTurnDirection.Next
        }
        state.releaseCurlDrag()
        assertEquals(3, state.activeCurlTargetPage)
        assertNull(state.activeCurlDirection)
        assertNull(state.curlDragStartPointer)
        assertEquals(0f, state.curlDragProgress, 0f)
        assertNull(state.dragBoundaryDirection)
        state.finishCurl()
        assertNull(state.activeCurlTargetPage)
    }

    @Test fun changingCurlRouteDoesNotDropASlideOrItsQueuedTurn() {
        val slide = ReaderPageTransition(3, 4, ReaderTurnDirection.Next, spreadShift = true)
        val pending = PendingReaderTurn(ReaderTurnDirection.Previous, 2, false)
        val state = ReaderTurnState().apply {
            activeTransition = slide
            transitionProgress = 0.5f
            transitionSettling = true
            queuedTurn = pending
            activeCurlTargetPage = 5
        }
        state.resetCurlRoute()
        assertEquals(slide, state.activeTransition)
        assertEquals(pending, state.queuedTurn)
        assertEquals(0.5f, state.transitionProgress, 0f)
        assertTrue(state.transitionSettling)
        assertNull(state.activeCurlTargetPage)
    }

    @Test fun changingChaptersClearsQueuedTurnsAndBothKindsOfDrag() {
        val state = ReaderTurnState().apply {
            activeTransition = ReaderPageTransition(1, 3, ReaderTurnDirection.Next)
            transitionProgress = 0.5f
            transitionSettling = true
            queuedTurn = PendingReaderTurn(ReaderTurnDirection.Next, 2, true)
            activeCurlDirection = ReaderTurnDirection.Next
            activeCurlTargetPage = 5
            curlDragStartPointer = Offset(12f, 34f)
            boundaryDragDirection = ReaderTurnDirection.Previous
            boundaryDragProgress = 0.5f
        }
        state.resetForChapter()
        assertNull(state.activeTransition)
        assertEquals(0f, state.transitionProgress, 0f)
        assertFalse(state.transitionSettling)
        assertNull(state.queuedTurn)
        assertNull(state.activeCurlDirection)
        assertNull(state.activeCurlTargetPage)
        assertNull(state.curlDragStartPointer)
        assertNull(state.boundaryDragDirection)
        assertEquals(0f, state.boundaryDragProgress, 0f)
    }
}
