package com.mattar.app.testing

import android.os.Looper
import kotlinx.coroutines.yield
import org.junit.Assert.assertTrue
import org.robolectric.Shadows
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/**
 * Bounded condition-polling helper for tests coordinating background `Dispatchers.IO` work
 * with Robolectric's main looper without calling `Thread.sleep`.
 */
fun awaitCondition(
    timeoutMs: Long = 10_000L,
    idleMainLooper: Boolean = false,
    message: String = "Condition not met within ${timeoutMs}ms",
    predicate: () -> Boolean,
) {
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadlineNanos) {
        if (idleMainLooper) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        if (predicate()) return
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5L))
    }
    if (idleMainLooper) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
    assertTrue(message, predicate())
}

/**
 * Suspending variant of [awaitCondition] for `runBlocking` tests that launch child collectors
 * (for example `snackbarEvents.collect`) on the calling dispatcher and need cooperative [yield]
 * between checks so emitted events are processed before assertions run.
 */
suspend fun awaitConditionSuspending(
    timeoutMs: Long = 10_000L,
    idleMainLooper: Boolean = false,
    message: String = "Condition not met within ${timeoutMs}ms",
    predicate: () -> Boolean,
) {
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadlineNanos) {
        if (idleMainLooper) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        yield()
        if (predicate()) {
            if (idleMainLooper) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
            yield()
            return
        }
        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5L))
    }
    if (idleMainLooper) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
    yield()
    assertTrue(message, predicate())
}
