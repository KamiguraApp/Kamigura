package li.mof.kamigura.reader

import androidx.compose.ui.geometry.Offset
import li.mof.kamigura.reader.internal.ReaderPageRetryState
import li.mof.kamigura.reader.internal.readerPageRetryTargets
import li.mof.kamigura.reader.internal.retryTargetAt
import org.junit.Assert.*
import org.junit.Test

class ReaderPageRetryTest {
    @Test
    fun longLoadingCanBeCancelledWithoutMakingADuplicateRequest() {
        var clock = 0L
        val state = ReaderPageRetryState { clock }
        assertEquals(5000L, state.loadingDelayRemaining(2, 0))
        clock = 5000
        assertEquals(0L, state.loadingDelayRemaining(2, 0))
        state.allowCancellation(2, 0)
        assertTrue(state.canCancel(2))
        assertTrue(state.hasRetryPlaceholder(2))
        assertTrue(state.activate(2))
        assertTrue(state.failed(2))
        assertEquals(1, state.attempt(2))
        state.onSuccess(2, 0)
        state.onFailure(2, 0)
        assertTrue(state.failed(2))
        assertTrue(state.activate(2))
        assertTrue(state.retrying(2))
        assertEquals(2, state.attempt(2))
        assertEquals(5000L, state.loadingDelayRemaining(2, 2))
    }

    @Test
    fun reconnectionDoesNotRestartTransferOrResetTheContinuousBusyClock() {
        var clock = 0L
        val state = ReaderPageRetryState { clock }
        state.loadingDelayRemaining(1, 0)
        clock = 4000
        state.onNetworkRestored()
        assertEquals(0, state.attempt(1))
        state.onFailure(1, 0, 0)
        assertEquals(1, state.attempt(1))
        assertEquals(1000L, state.loadingDelayRemaining(1, 1))
        repeat(5) { state.onNetworkRestored() }
        assertEquals(1, state.attempt(1))
        clock = 5000
        state.allowCancellation(1, 1)
        val target = readerPageRetryTargets(listOf(1), state::hasRetryPlaceholder, 1080f, 600f, 112f, 48f,
            retrying = state::retrying, canCancel = state::canCancel).single()
        assertTrue(target.enabled)
        assertTrue(target.cancelsLoad)
    }

    @Test
    fun lateLoadingTimersCannotResurrectControlsAfterSuccess() {
        val state = ReaderPageRetryState()
        state.loadingDelayRemaining(1, 0)
        state.onSuccess(1, 0)
        state.allowCancellation(1, 0)
        assertFalse(state.canCancel(1))
        assertFalse(state.hasRetryPlaceholder(1))
    }

    @Test
    fun retryIsPageLocalAndCannotBeStartedTwiceWhileLoading() {
        val state = ReaderPageRetryState()
        state.onFailure(2, 0)
        state.onFailure(3, 0)
        assertTrue(state.retry(2))
        assertFalse(state.retry(2))
        assertEquals(1, state.attempt(2))
        assertEquals(0, state.attempt(3))
        assertTrue(state.failed(3))
        assertTrue(state.needsFreshRequest(2))
        assertTrue(state.hasRetryPlaceholder(2))
        assertTrue(state.retrying(2))
        state.onSuccess(2, 1)
        assertFalse(state.needsFreshRequest(2))
        assertFalse(state.hasRetryPlaceholder(2))
    }

    @Test
    fun failureAndBusyStateSurviveRendererRecreationUntilTheAttemptCompletes() {
        val state = ReaderPageRetryState()
        state.onFailure(7, 0)
        repeat(4) {
            assertTrue(state.failed(7))
            assertTrue(state.hasRetryPlaceholder(7))
            assertFalse(state.needsFreshRequest(7))
            assertEquals(0, state.attempt(7))
        }
        state.retry(7)
        repeat(4) {
            assertFalse(state.failed(7))
            assertTrue(state.retrying(7))
            assertTrue(state.hasRetryPlaceholder(7))
            assertFalse(state.retry(7))
            assertEquals(1, state.attempt(7))
        }
        state.onFailure(7, 1)
        assertTrue(state.failed(7))
        assertFalse(state.retrying(7))
        assertTrue(state.hasRetryPlaceholder(7))
    }

    @Test
    fun busyHitTargetRetainsItsBoundsButIsDisabled() {
        val state = ReaderPageRetryState()
        state.onFailure(1, 0)
        state.retry(1)
        val target = readerPageRetryTargets(listOf(1, 2), state::hasRetryPlaceholder,
            1080f, 600f, 112f, 48f, retrying = state::retrying).single()
        assertFalse(target.enabled)
        assertEquals(1, target.page)
        assertEquals(Offset(270f, 300f), target.bounds.center)
        val overlapping = target.copy(page = 2, enabled = true)
        assertSame(target, listOf(target, overlapping).retryTargetAt(target.bounds.center))
    }

    @Test
    fun supersededCallbacksCannotHideOrCreateNewFailures() {
        val state = ReaderPageRetryState()
        state.onFailure(4, 0)
        state.retry(4)
        state.onFailure(4, 1)
        state.onSuccess(4, 0)
        assertTrue(state.failed(4))
        state.onSuccess(4, 1)
        state.onFailure(4, 0)
        assertFalse(state.failed(4))
    }

    @Test
    fun failureStaysUntilRetryOrSuccessIncludingLaterDecodeFailures() {
        val state = ReaderPageRetryState()
        state.onSuccess(0, 0)
        state.onFailure(0, 0)
        assertTrue(state.failed(0))
        state.retry(0)
        state.onFailure(0, 1)
        assertTrue(state.failed(0))
    }

    @Test
    fun remainingVisibleDoesNotLoopButReturningRetries() {
        val state = ReaderPageRetryState()
        state.updateVisiblePages(setOf(1, 2))
        state.onFailure(2, 0)
        state.updateVisiblePages(setOf(1, 2))
        assertEquals(0, state.attempt(2))
        state.updateVisiblePages(setOf(3, 4))
        state.updateVisiblePages(setOf(1, 2))
        assertEquals(1, state.attempt(2))
        assertEquals(0, state.attempt(1))
    }

    @Test
    fun networkRestorationRetriesOnlyFailuresAndDoesNotLoopWhileLoading() {
        val state = ReaderPageRetryState()
        state.onFailure(1, 0)
        state.onFailure(5, 0)
        state.onSuccess(3, 0)
        state.onNetworkRestored()
        state.onNetworkRestored()
        assertEquals(1, state.attempt(1))
        assertEquals(1, state.attempt(5))
        assertEquals(0, state.attempt(3))
    }

    @Test
    fun requestFailingAfterReconnectionGetsOneFreshAttempt() {
        val state = ReaderPageRetryState()
        val startedGeneration = state.networkGeneration
        state.onNetworkRestored()
        state.onFailure(2, 0, startedGeneration)
        assertEquals(1, state.attempt(2))
        state.onFailure(2, 0, startedGeneration)
        assertEquals(1, state.attempt(2))
        state.onFailure(2, 1, state.networkGeneration)
        assertTrue(state.failed(2))
        assertEquals(1, state.attempt(2))
    }

    @Test
    fun spreadHitTargetsFollowPhysicalOrderAndExcludeHealthyPage() {
        val targets = readerPageRetryTargets(listOf(2, 1), { it == 1 }, 1080f, 600f, 112f, 48f)
        assertEquals(1, targets.size)
        assertSame(targets.single(), targets.retryTargetAt(Offset(810f, 300f)))
        assertNull(targets.retryTargetAt(Offset(270f, 300f)))
        assertNull(targets.retryTargetAt(Offset(750f, 300f)))
        assertNull(targets.retryTargetAt(Offset(810f, 325f)))
    }

    @Test
    fun singlePageTargetIsCenteredAndClampedToItsSlot() {
        val targets = readerPageRetryTargets(listOf(0), { true }, 80f, 40f, 112f, 48f)
        assertEquals(80f, targets.single().bounds.width, 0f)
        assertEquals(40f, targets.single().bounds.height, 0f)
        assertSame(targets.single(), targets.retryTargetAt(Offset(40f, 20f)))
        assertTrue(readerPageRetryTargets(emptyList(), { true }, 80f, 40f, 112f, 48f).isEmpty())
    }
}
