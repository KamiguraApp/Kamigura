package li.mof.kamigura

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class CancellableResultTest {
    @Test fun keepsValuesAndOrdinaryFailures() {
        val failure = IllegalStateException("Fixture failure")
        assertEquals(5, runCatchingCancellable { 5 }.getOrThrow())
        assertSame(failure, runCatchingCancellable { throw failure }.exceptionOrNull())
    }

    @Test fun propagatesCancellationInsteadOfReturningFailure() {
        val cancellation = CancellationException("Fixture cancelled")
        try {
            runCatchingCancellable { throw cancellation }
            fail("Expected cancellation to propagate")
        } catch (actual: CancellationException) {
            assertSame(cancellation, actual)
        }
    }
}
