package com.mattar.app.features.create.scanner

/**
 * Coordinates CameraX viewfinder session binding, unbinding, and `ImageAnalysis` analyzer
 * attachment across Studio mode transitions, camera retries, sheet disposal, and asynchronous
 * `ProcessCameraProvider` resolution.
 *
 * Keeps generation tokens so:
 * - A superseded provider callback during an active newer session is a safe no-op.
 * - A late provider resolution after the viewfinder leaves composition immediately clears the
 *   analyzer and unbinds instead of leaking a bound camera session under a resumed parent lifecycle.
 */
internal class CameraBindingCoordinator<P, C>(
    private val attachAnalyzer: () -> Unit,
    private val clearAnalyzer: () -> Unit,
    private val unbindAll: (P) -> Unit,
    private val bind: (P) -> C,
    private val afMonitor: CameraAfFocusMonitor? = null,
) {
    sealed interface BindOutcome<out C> {
        data class Bound<C>(val camera: C) : BindOutcome<C>

        data object StaleIgnored : BindOutcome<Nothing>

        data object InactiveUnbound : BindOutcome<Nothing>

        data class Failed(val error: Throwable) : BindOutcome<Nothing>
    }

    private var generation: Long = 0L
    private var activeSession: Boolean = false
    private var provider: P? = null
    private var boundCamera: C? = null

    val currentCamera: C?
        get() = boundCamera

    val isBound: Boolean
        get() = boundCamera != null

    /**
     * Drops any autofocus state carried over from a previous viewfinder session so the next
     * session starts from a clean "unblocked" AF gate.
     */
    private fun resetAfState() {
        runCatching { afMonitor?.reset() }
    }

    /**
     * Begins a viewfinder binding session and returns its generation token.
     */
    fun beginSession(): Long {
        generation += 1L
        activeSession = true
        resetAfState()
        return generation
    }

    /**
     * Called when the asynchronous camera provider resolves for [sessionToken].
     *
     * - If a newer session is active (`activeSession && sessionToken != generation`), returns
     *   [BindOutcome.StaleIgnored] without disturbing the active camera or analyzer.
     * - If no session is active (`!activeSession`), clears the analyzer, unbinds
     *   [resolvedProvider], and returns [BindOutcome.InactiveUnbound].
     * - Otherwise binds [resolvedProvider], attaches the analyzer, and returns [BindOutcome.Bound]
     *   (or [BindOutcome.Failed] after cleanup if binding or analyzer attachment throws).
     */
    fun onProviderReady(sessionToken: Long, resolvedProvider: P): BindOutcome<C> {
        if (activeSession && sessionToken != generation) {
            return BindOutcome.StaleIgnored
        }
        provider = resolvedProvider
        if (!activeSession) {
            runCatching { clearAnalyzer() }
            runCatching { unbindAll(resolvedProvider) }
            boundCamera = null
            return BindOutcome.InactiveUnbound
        }
        var didBind = false
        return runCatching {
            unbindAll(resolvedProvider)
            val cam = bind(resolvedProvider)
            didBind = true
            attachAnalyzer()
            boundCamera = cam
            cam
        }.fold(
            onSuccess = { cam -> BindOutcome.Bound(cam) },
            onFailure = { err ->
                runCatching { clearAnalyzer() }
                if (didBind) {
                    runCatching { unbindAll(resolvedProvider) }
                }
                boundCamera = null
                BindOutcome.Failed(err)
            },
        )
    }

    /**
     * Called when asynchronous camera provider resolution fails for [sessionToken].
     *
     * Stale failures during a newer active session are ignored so they cannot overwrite live
     * camera state or surface outdated errors.
     */
    fun onProviderFailure(sessionToken: Long, error: Throwable): BindOutcome<C> {
        if (activeSession && sessionToken != generation) {
            return BindOutcome.StaleIgnored
        }
        runCatching { clearAnalyzer() }
        boundCamera = null
        if (!activeSession) {
            return BindOutcome.InactiveUnbound
        }
        return BindOutcome.Failed(error)
    }

    /**
     * Releases the active viewfinder session (e.g., entering Studio mode or dismissing the sheet).
     */
    fun releaseSession(sessionToken: Long? = null) {
        if (sessionToken != null && sessionToken != generation) {
            return
        }
        activeSession = false
        generation += 1L
        resetAfState()
        runCatching { clearAnalyzer() }
        val currentProvider = provider
        if (currentProvider != null) {
            runCatching { unbindAll(currentProvider) }
        }
        boundCamera = null
    }
}
