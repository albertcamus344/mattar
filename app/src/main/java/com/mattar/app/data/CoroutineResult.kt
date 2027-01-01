package com.mattar.app.data

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching], but immediately rethrows [CancellationException] so coroutine cancellation
 * is never swallowed as a normal [Result.failure].
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }
