package com.mattar.app.data

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal enum class AtomicMoveFallback {
    ATOMIC_MOVE_NOT_SUPPORTED_ONLY,
    ANY_EXCEPTION,
}

internal fun replaceFileAtomically(
    source: File,
    destination: File,
    fallback: AtomicMoveFallback = AtomicMoveFallback.ATOMIC_MOVE_NOT_SUPPORTED_ONLY,
) {
    replaceFileAtomically(
        source = source.toPath(),
        destination = destination.toPath(),
        fallback = fallback,
    )
}

internal fun replaceFileAtomically(
    source: Path,
    destination: Path,
    fallback: AtomicMoveFallback = AtomicMoveFallback.ATOMIC_MOVE_NOT_SUPPORTED_ONLY,
    mover: (Path, Path, Array<out CopyOption>) -> Unit = { src, dst, options ->
        Files.move(src, dst, *options)
    },
) {
    try {
        mover(
            source,
            destination,
            arrayOf(StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING),
        )
    } catch (e: Exception) {
        val shouldFallback = when (fallback) {
            AtomicMoveFallback.ATOMIC_MOVE_NOT_SUPPORTED_ONLY -> e is AtomicMoveNotSupportedException
            AtomicMoveFallback.ANY_EXCEPTION -> true
        }
        if (!shouldFallback) throw e
        mover(source, destination, arrayOf(StandardCopyOption.REPLACE_EXISTING))
    }
}
