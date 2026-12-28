package com.mattar.app.features.create.scanner

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * Single-flight, conflating render queue for Studio preview updates.
 *
 * Guarantees at most one render job executes at any instant on [workerDispatcher].
 * While a render is in flight (or waiting through the optional debounce window),
 * any newer [submit] overwrites the single pending slot so stale intermediate slider
 * ticks are dropped automatically rather than spawning overlapping native calls.
 */
internal class ScanRenderQueue<Req, Res>(
    scope: CoroutineScope,
    private val workerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMs: Long = 55L,
    private val render: suspend (Req) -> Res,
    private val onResult: suspend (request: Req, result: Res, hasMorePending: Boolean) -> Unit,
    private val onError: suspend (request: Req, error: Throwable) -> Unit = { _, _ -> },
) {
    private data class PendingEnvelope<Req>(
        val request: Req,
        val debounce: Boolean,
    )

    private val pendingRef = AtomicReference<PendingEnvelope<Req>?>(null)
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)

    private val workerJob: Job = scope.launch(workerDispatcher) {
        while (isActive) {
            if (wakeChannel.receiveCatching().isClosed) break
            while (isActive) {
                val peek = pendingRef.get() ?: break
                if (peek.debounce && debounceMs > 0L) {
                    delay(debounceMs)
                }
                val claimed = pendingRef.getAndSet(null) ?: break
                try {
                    val result = render(claimed.request)
                    val hasMore = pendingRef.get() != null
                    onResult(claimed.request, result, hasMore)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    onError(claimed.request, t)
                }
            }
        }
    }

    /**
     * Replaces any unstarted pending request with [request] and wakes the single worker.
     */
    fun submit(request: Req, debounce: Boolean = true) {
        pendingRef.set(PendingEnvelope(request = request, debounce = debounce))
        wakeChannel.trySend(Unit)
    }

    /**
     * Clears any unstarted pending request without interrupting an in-flight native call.
     */
    fun cancelPending() {
        pendingRef.set(null)
    }

    fun close() {
        pendingRef.set(null)
        workerJob.cancel()
        wakeChannel.close()
    }
}
