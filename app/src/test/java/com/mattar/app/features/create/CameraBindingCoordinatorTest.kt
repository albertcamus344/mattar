package com.mattar.app.features.create

import com.mattar.app.features.create.scanner.CameraBindingCoordinator
import com.mattar.app.features.create.scanner.CameraBindingCoordinator.BindOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraBindingCoordinatorTest {
    private class FakeProvider(val name: String = "provider") {
        var unbindCount = 0
        var bindCount = 0
    }

    @Test
    fun bindsOnViewfinderEntryUnbindsOnStudioEntryAndRebindsOnReturn() {
        val provider = FakeProvider()
        var attachAnalyzerCalls = 0
        var clearAnalyzerCalls = 0
        var analyzerAttached = false
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = {
                attachAnalyzerCalls += 1
                analyzerAttached = true
            },
            clearAnalyzer = {
                clearAnalyzerCalls += 1
                analyzerAttached = false
            },
            unbindAll = { it.unbindCount += 1 },
            bind = { p ->
                p.bindCount += 1
                "camera-${p.bindCount}"
            },
        )

        // 1. Enter viewfinder -> beginSession, bind & attach analyzer
        val token1 = coordinator.beginSession()
        val bind1 = coordinator.onProviderReady(token1, provider)
        assertEquals(BindOutcome.Bound("camera-1"), bind1)
        assertTrue(coordinator.isBound)
        assertEquals("camera-1", coordinator.currentCamera)
        assertTrue(analyzerAttached)
        assertEquals(1, attachAnalyzerCalls)
        assertEquals(1, provider.unbindCount)
        assertEquals(1, provider.bindCount)

        // 2. Enter Studio -> releaseSession unbinds CameraX and clears analyzer
        coordinator.releaseSession(token1)
        assertFalse(coordinator.isBound)
        assertNull(coordinator.currentCamera)
        assertFalse(analyzerAttached)
        assertEquals(2, provider.unbindCount)
        assertEquals(1, clearAnalyzerCalls)

        // 3. Return to viewfinder -> new session binds cleanly and re-attaches analyzer
        val token2 = coordinator.beginSession()
        val bind2 = coordinator.onProviderReady(token2, provider)
        assertEquals(BindOutcome.Bound("camera-2"), bind2)
        assertTrue(coordinator.isBound)
        assertEquals("camera-2", coordinator.currentCamera)
        assertTrue(analyzerAttached)
        assertEquals(2, attachAnalyzerCalls)
        assertEquals(2, provider.bindCount)

        // 4. Dismiss sheet -> unconditional releaseSession unbinds and clears analyzer
        coordinator.releaseSession()
        assertFalse(coordinator.isBound)
        assertNull(coordinator.currentCamera)
        assertFalse(analyzerAttached)
        assertEquals(4, provider.unbindCount)
        assertEquals(2, clearAnalyzerCalls)
    }

    @Test
    fun lateAsyncProviderCompletionAfterDisposalUnbindsAndClearsAnalyzer() {
        val provider = FakeProvider()
        var attachAnalyzerCalls = 0
        var clearAnalyzerCalls = 0
        var analyzerAttached = false
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = {
                attachAnalyzerCalls += 1
                analyzerAttached = true
            },
            clearAnalyzer = {
                clearAnalyzerCalls += 1
                analyzerAttached = false
            },
            unbindAll = { it.unbindCount += 1 },
            bind = { p ->
                p.bindCount += 1
                "camera-${p.bindCount}"
            },
        )

        val token = coordinator.beginSession()
        // Sheet dismissed or Studio entered before ProcessCameraProvider future resolves
        coordinator.releaseSession(token)
        assertFalse(coordinator.isBound)
        assertEquals(1, clearAnalyzerCalls)
        assertEquals(0, provider.unbindCount)

        // Late async provider completion arrives -> must clear analyzer, unbind provider, and NOT bind
        val lateResult = coordinator.onProviderReady(token, provider)
        assertEquals(BindOutcome.InactiveUnbound, lateResult)
        assertFalse(coordinator.isBound)
        assertNull(coordinator.currentCamera)
        assertFalse(analyzerAttached)
        assertEquals(0, attachAnalyzerCalls)
        assertEquals(2, clearAnalyzerCalls)
        assertEquals(1, provider.unbindCount)
        assertEquals("Late completion must never bind to lifecycle", 0, provider.bindCount)
    }

    @Test
    fun staleProviderCallbackDuringActiveNewerSessionIsSafeNoOp() {
        val provider = FakeProvider()
        var attachAnalyzerCalls = 0
        var clearAnalyzerCalls = 0
        var analyzerAttached = false
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = {
                attachAnalyzerCalls += 1
                analyzerAttached = true
            },
            clearAnalyzer = {
                clearAnalyzerCalls += 1
                analyzerAttached = false
            },
            unbindAll = { it.unbindCount += 1 },
            bind = { p ->
                p.bindCount += 1
                "camera-${p.bindCount}"
            },
        )

        // Rapid toggle: session 1 starts, then session 2 supersedes and binds
        val token1 = coordinator.beginSession()
        val token2 = coordinator.beginSession()
        val bind2 = coordinator.onProviderReady(token2, provider)
        assertEquals(BindOutcome.Bound("camera-1"), bind2)
        assertTrue(coordinator.isBound)
        assertEquals("camera-1", coordinator.currentCamera)
        assertTrue(analyzerAttached)
        assertEquals(1, attachAnalyzerCalls)
        assertEquals(0, clearAnalyzerCalls)
        assertEquals(1, provider.unbindCount)
        assertEquals(1, provider.bindCount)

        // Late callback for superseded session 1 arrives -> must be a complete no-op
        val staleResult = coordinator.onProviderReady(token1, provider)
        assertEquals(BindOutcome.StaleIgnored, staleResult)
        assertTrue(coordinator.isBound)
        assertEquals("camera-1", coordinator.currentCamera)
        assertTrue(analyzerAttached)
        assertEquals(1, attachAnalyzerCalls)
        assertEquals(0, clearAnalyzerCalls)
        assertEquals(1, provider.unbindCount)
        assertEquals(1, provider.bindCount)
    }

    @Test
    fun staleProviderFailureDuringActiveNewerSessionIsSafeNoOp() {
        val provider = FakeProvider()
        var clearAnalyzerCalls = 0
        var analyzerAttached = false
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = { analyzerAttached = true },
            clearAnalyzer = {
                clearAnalyzerCalls += 1
                analyzerAttached = false
            },
            unbindAll = { it.unbindCount += 1 },
            bind = { p ->
                p.bindCount += 1
                "camera-${p.bindCount}"
            },
        )

        val token1 = coordinator.beginSession()
        val token2 = coordinator.beginSession()
        assertEquals(BindOutcome.Bound("camera-1"), coordinator.onProviderReady(token2, provider))
        assertTrue(coordinator.isBound)
        assertTrue(analyzerAttached)

        // Outdated future failure from session 1 must not disturb active session 2
        val staleFailure = coordinator.onProviderFailure(token1, IllegalStateException("Stale failure"))
        assertEquals(BindOutcome.StaleIgnored, staleFailure)
        assertTrue(coordinator.isBound)
        assertEquals("camera-1", coordinator.currentCamera)
        assertTrue(analyzerAttached)
        assertEquals(0, clearAnalyzerCalls)
    }

    @Test
    fun consecutiveRebindsWhileViewfinderStaysActiveReattachAnalyzerEveryTime() {
        val provider = FakeProvider()
        val events = mutableListOf<String>()
        var analyzerAttached = false
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = {
                analyzerAttached = true
                events += "attach"
            },
            clearAnalyzer = {
                analyzerAttached = false
                events += "clear"
            },
            unbindAll = {
                it.unbindCount += 1
                events += "unbind"
            },
            bind = { p ->
                p.bindCount += 1
                events += "bind-${p.bindCount}"
                "camera-${p.bindCount}"
            },
        )

        // Initial bind
        val token1 = coordinator.beginSession()
        assertEquals(BindOutcome.Bound("camera-1"), coordinator.onProviderReady(token1, provider))
        assertTrue(coordinator.isBound)
        assertTrue(analyzerAttached)

        // Simulate cameraBindAttempt increment or PreviewView recreation while viewfinder stays active
        coordinator.releaseSession(token1)
        assertFalse(coordinator.isBound)
        assertFalse(analyzerAttached)

        val token2 = coordinator.beginSession()
        assertEquals(BindOutcome.Bound("camera-2"), coordinator.onProviderReady(token2, provider))
        assertTrue(coordinator.isBound)
        assertEquals("camera-2", coordinator.currentCamera)
        assertTrue(analyzerAttached)

        // Second consecutive rebind
        coordinator.releaseSession(token2)
        val token3 = coordinator.beginSession()
        assertEquals(BindOutcome.Bound("camera-3"), coordinator.onProviderReady(token3, provider))
        assertTrue(coordinator.isBound)
        assertEquals("camera-3", coordinator.currentCamera)
        assertTrue(analyzerAttached)

        assertEquals(
            listOf(
                "unbind",
                "bind-1",
                "attach",
                "clear",
                "unbind",
                "unbind",
                "bind-2",
                "attach",
                "clear",
                "unbind",
                "unbind",
                "bind-3",
                "attach",
            ),
            events,
        )
    }

    @Test
    fun bindFailureLeavesCoordinatorUnboundClearsAnalyzerAndReturnsFailed() {
        val provider = FakeProvider()
        var attachAnalyzerCalls = 0
        var clearAnalyzerCalls = 0
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = { attachAnalyzerCalls += 1 },
            clearAnalyzer = { clearAnalyzerCalls += 1 },
            unbindAll = { it.unbindCount += 1 },
            bind = { throw IllegalStateException("Camera hardware busy") },
        )

        val token = coordinator.beginSession()
        val result = coordinator.onProviderReady(token, provider)
        assertTrue(result is BindOutcome.Failed)
        assertEquals("Camera hardware busy", (result as BindOutcome.Failed).error.message)
        assertFalse(coordinator.isBound)
        assertNull(coordinator.currentCamera)
        assertEquals(0, attachAnalyzerCalls)
        assertEquals(1, clearAnalyzerCalls)
        assertEquals(1, provider.unbindCount)
    }

    @Test
    fun attachAnalyzerFailureAfterBindUnbindsAndReturnsFailed() {
        val provider = FakeProvider()
        var clearAnalyzerCalls = 0
        val coordinator = CameraBindingCoordinator<FakeProvider, String>(
            attachAnalyzer = { throw IllegalStateException("Analyzer executor closed") },
            clearAnalyzer = { clearAnalyzerCalls += 1 },
            unbindAll = { it.unbindCount += 1 },
            bind = { p ->
                p.bindCount += 1
                "camera-${p.bindCount}"
            },
        )

        val token = coordinator.beginSession()
        val result = coordinator.onProviderReady(token, provider)
        assertTrue(result is BindOutcome.Failed)
        assertEquals("Analyzer executor closed", (result as BindOutcome.Failed).error.message)
        assertFalse(coordinator.isBound)
        assertNull(coordinator.currentCamera)
        assertEquals(1, clearAnalyzerCalls)
        assertEquals(2, provider.unbindCount)
    }
}
