package com.mattar.app.pdf.scene

import java.nio.ByteBuffer

/**
 * Fine-grained invalidation bitmask shared with Rust `mattar-core`.
 */
object DirtyMask {
    const val COLLISION: Int = 1 shl 5
}

/**
 * Save serialization mode for `mattar-core` (`NativePdfSession.compileSave` / `compileSaveDelta`).
 */
enum class SaveMode {
    /** Appends modified COS objects incrementally to preserve existing digital signatures. */
    INCREMENTAL,

    /** Full rewrite with dead font/XObject resource garbage collection. */
    FULL_OPTIMIZE,
}

/**
 * Result of a live scene mutation returned across the Kotlin/UniFFI boundary.
 */
data class SceneMutationResult(
    val revision: Long,
    val pageIndex: Int,
    val dirtyMask: Int,
    val displayList: ByteBuffer?,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val needsStaticRebake: Boolean = false,
)
