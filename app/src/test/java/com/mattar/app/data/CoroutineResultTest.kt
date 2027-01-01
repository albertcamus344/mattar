package com.mattar.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CoroutineResultTest {
    @Test
    fun returnsSuccessForNormalValue() = runBlocking {
        val result = runSuspendCatching { 42 }
        assertTrue(result.isSuccess)
        assertEquals(42, result.getOrNull())
    }

    @Test
    fun returnsFailureForNonCancellationException() = runBlocking {
        val expected = IllegalStateException("boom")
        val result = runSuspendCatching<Int> { throw expected }
        assertTrue(result.isFailure)
        assertSame(expected, result.exceptionOrNull())
    }

    @Test
    fun rethrowsCancellationExceptionInsteadOfWrappingInResultFailure() = runBlocking {
        val cancellation = CancellationException("cancelled")
        try {
            runSuspendCatching<Int> { throw cancellation }
            fail("Expected CancellationException to be rethrown")
        } catch (caught: CancellationException) {
            assertSame(cancellation, caught)
        }
    }
}
