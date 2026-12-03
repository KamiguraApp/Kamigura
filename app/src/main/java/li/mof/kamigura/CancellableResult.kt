package li.mof.kamigura

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching] but never swallows a [CancellationException], so a cancelled coroutine
 * keeps unwinding instead of being logged and treated as a normal failure.
 */
internal inline fun <T> runCatchingCancellable(block: () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }
}
