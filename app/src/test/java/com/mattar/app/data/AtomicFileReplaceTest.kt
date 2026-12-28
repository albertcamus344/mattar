package com.mattar.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AtomicFileReplaceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun replaceFileAtomically_movesFileAndOverwritesDestination() {
        val source = tempFolder.newFile("src.bin").apply { writeText("new-content") }
        val dest = tempFolder.newFile("dst.bin").apply { writeText("old-content") }

        replaceFileAtomically(source, dest)

        assertFalse(source.exists())
        assertTrue(dest.exists())
        assertEquals("new-content", dest.readText())
    }

    @Test
    fun narrowMode_fallsBackOnAtomicMoveNotSupportedException() {
        val source = tempFolder.newFile("src_narrow.bin").apply { writeText("payload") }.toPath()
        val dest = tempFolder.newFile("dst_narrow.bin").apply { writeText("stale") }.toPath()
        val recordedOptions = mutableListOf<List<CopyOption>>()

        replaceFileAtomically(
            source = source,
            destination = dest,
            fallback = AtomicMoveFallback.ATOMIC_MOVE_NOT_SUPPORTED_ONLY,
        ) { src, dst, options ->
            recordedOptions.add(options.toList())
            if (options.contains(StandardCopyOption.ATOMIC_MOVE)) {
                throw AtomicMoveNotSupportedException(src.toString(), dst.toString(), "unsupported")
            }
            Files.move(src, dst, *options)
        }

        assertEquals(2, recordedOptions.size)
        assertEquals(
            listOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
            recordedOptions[0],
        )
        assertEquals(listOf(StandardCopyOption.REPLACE_EXISTING), recordedOptions[1])
        assertEquals("payload", dest.toFile().readText())
    }

    @Test
    fun narrowMode_propagatesOtherExceptionsWithoutRetrying() {
        val source = tempFolder.newFile("src_err.bin").toPath()
        val dest = tempFolder.newFile("dst_err.bin").toPath()
        var attempts = 0

        try {
            replaceFileAtomically(
                source = source,
                destination = dest,
                fallback = AtomicMoveFallback.ATOMIC_MOVE_NOT_SUPPORTED_ONLY,
            ) { _, _, _ ->
                attempts++
                throw IOException("disk error")
            }
            fail("Expected IOException to propagate in narrow fallback mode")
        } catch (e: IOException) {
            assertEquals("disk error", e.message)
        }
        assertEquals(1, attempts)
    }

    @Test
    fun broadMode_fallsBackOnNonAtomicExceptions() {
        val source = tempFolder.newFile("src_broad.bin").apply { writeText("broad-payload") }.toPath()
        val dest = tempFolder.newFile("dst_broad.bin").apply { writeText("old") }.toPath()
        var attempts = 0

        replaceFileAtomically(
            source = source,
            destination = dest,
            fallback = AtomicMoveFallback.ANY_EXCEPTION,
        ) { src, dst, options ->
            attempts++
            if (attempts == 1) {
                throw IOException("transient atomic move failure")
            }
            Files.move(src, dst, *options)
        }

        assertEquals(2, attempts)
        assertFalse(source.toFile().exists())
        assertEquals("broad-payload", dest.toFile().readText())
    }
}
