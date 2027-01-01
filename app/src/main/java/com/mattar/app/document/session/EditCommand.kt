package com.mattar.app.document.session

import com.mattar.app.data.replaceFileAtomically
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.pdf.EditorRefreshDomain
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

/**
 * An atomic editing command applied to a working copy PDF file.
 * Implementations support forward execution and inverse undo via incremental revision slices
 * ([IncrementalPdfEditCommand]) or whole-file snapshots ([SnapshotEditCommand]).
 */
interface EditCommand {
    val id: String
    val label: String
    val description: String get() = label
    val pageIndex: Int?
    val editedPages: Set<Int>? get() = pageIndex?.let(::setOf)
    val affectedDomains: Set<EditorRefreshDomain>
        get() = if (isTextOnly) {
            setOf(EditorRefreshDomain.TEXT, EditorRefreshDomain.VECTORS)
        } else {
            EditorRefreshDomain.ALL
        }
    val timestamp: Long

    val isTextOnly: Boolean get() = false
    val payloadBytes: Long get() = 0L

    fun cleanup() {}

    /**
     * Applies the forward mutation to [workingPdfFile].
     * @return true if mutation succeeded, false otherwise.
     */
    suspend fun execute(workingPdfFile: File): Boolean

    /**
     * Reverses the mutation on [workingPdfFile], restoring the exact state prior to this command.
     * @return true if rollback succeeded, false otherwise.
     */
    suspend fun undo(workingPdfFile: File): Boolean
}

/**
 * A Rust incremental save keeps the previous PDF as a byte prefix. Retain just its appended
 * revision so undo restores the whole original graph, including fonts and nested Forms.
 */
internal class IncrementalPdfEditCommand(
    override val label: String,
    override val pageIndex: Int,
    override val id: String,
    private val baseLength: Long,
    private val revisionFile: File,
    override val timestamp: Long = System.currentTimeMillis(),
) : EditCommand {
    override val isTextOnly = true
    override val payloadBytes: Long
        get() = revisionFile.length()

    override suspend fun execute(workingPdfFile: File): Boolean = runSuspendCatching {
        check(workingPdfFile.length() == baseLength && revisionFile.length() > 0L)
        replacePdfAtomically(workingPdfFile) { output ->
            workingPdfFile.inputStream().use { it.copyTo(output) }
            revisionFile.inputStream().use { it.copyTo(output) }
        }
    }.isSuccess

    override suspend fun undo(workingPdfFile: File): Boolean = runSuspendCatching {
        check(revisionFile.length() > 0L && workingPdfFile.length() == baseLength + revisionFile.length())
        FileInputStream(workingPdfFile).use { input ->
            input.channel.position(baseLength)
            check(input.buffered().sameBytesAs(revisionFile))
            input.channel.position(0)
            replacePdfAtomically(workingPdfFile) { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var remaining = baseLength
                while (remaining > 0L) {
                    val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    check(read > 0)
                    output.write(buffer, 0, read)
                    remaining -= read
                }
            }
        }
    }.isSuccess

    private fun java.io.BufferedInputStream.sameBytesAs(file: File): Boolean =
        file.inputStream().buffered().use { expected ->
            val bufA = ByteArray(8192)
            val bufB = ByteArray(8192)
            var readA = read(bufA)
            while (readA != -1) {
                var offset = 0
                while (offset < readA) {
                    val readB = expected.read(bufB, offset, readA - offset)
                    if (readB == -1) return@use false
                    offset += readB
                }
                for (i in 0 until readA) {
                    if (bufA[i] != bufB[i]) return@use false
                }
                readA = read(bufA)
            }
            expected.read() == -1
        }

    override fun cleanup() {
        revisionFile.delete()
    }
}

internal fun movePdfRevision(source: File, destination: File) {
    replaceFileAtomically(source, destination)
}

internal fun linkOrCopyPdfSnapshot(
    source: File,
    destination: File,
    createLink: (Path, Path) -> Unit = { link, target -> Files.createLink(link, target) },
) {
    val sourcePath = source.toPath().toAbsolutePath().normalize()
    val destinationPath = destination.toPath().toAbsolutePath().normalize()
    if (sourcePath == destinationPath) return
    destination.parentFile?.mkdirs()
    Files.deleteIfExists(destinationPath)
    if (runCatching { createLink(destinationPath, sourcePath) }.isFailure) {
        source.copyTo(destination, overwrite = true)
    }
}

internal fun restorePdfSnapshotAtomically(
    snapshot: File,
    destination: File,
    createLink: (Path, Path) -> Unit = { link, target -> Files.createLink(link, target) },
) {
    val parentDir = destination.absoluteFile.parentFile
        ?: throw IllegalStateException("Missing parent directory for ${destination.path}")
    parentDir.mkdirs()
    val temporary = File(parentDir, ".mattar_restore_${UUID.randomUUID()}.pdf")
    try {
        linkOrCopyPdfSnapshot(snapshot, temporary, createLink)
        movePdfRevision(temporary, destination)
    } finally {
        Files.deleteIfExists(temporary.toPath())
    }
}

private fun replacePdfAtomically(destination: File, write: (FileOutputStream) -> Unit) {
    val temporary = Files.createTempFile(destination.absoluteFile.toPath().parent, ".mattar_revision_", ".pdf")
    try {
        FileOutputStream(temporary.toFile()).use { output ->
            write(output)
            output.fd.sync()
        }
        movePdfRevision(temporary.toFile(), destination)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

/**
 * Whole-file snapshot command for document mutations that can rewrite the existing PDF.
 */
class SnapshotEditCommand(
    override val label: String,
    override val pageIndex: Int?,
    private val snapshotDir: File,
    private val forwardMutation: (suspend (File) -> Boolean)? = null,
    initialBeforeSnapshot: File? = null,
    initialAfterSnapshot: File? = null,
    override val isTextOnly: Boolean = false,
    override val editedPages: Set<Int>? = pageIndex?.let(::setOf),
    override val affectedDomains: Set<EditorRefreshDomain> = if (isTextOnly) {
        setOf(EditorRefreshDomain.TEXT, EditorRefreshDomain.VECTORS)
    } else {
        EditorRefreshDomain.ALL
    },
    override val id: String = UUID.randomUUID().toString(),
    override val timestamp: Long = System.currentTimeMillis(),
) : EditCommand {
    private var beforeSnapshot: File? = initialBeforeSnapshot
    private var afterSnapshot: File? = initialAfterSnapshot

    override val payloadBytes: Long
        get() = (beforeSnapshot?.length() ?: 0L) + (afterSnapshot?.length() ?: 0L)

    override suspend fun execute(workingPdfFile: File): Boolean {
        val redoFile = afterSnapshot
        if (redoFile != null && redoFile.exists()) {
            return runSuspendCatching {
                restorePdfSnapshotAtomically(redoFile, workingPdfFile)
                true
            }.getOrDefault(false)
        }
        val mutator = forwardMutation ?: return false
        snapshotDir.mkdirs()
        val beforeFile = File(snapshotDir, "snapshot_before_$id.pdf")
        runSuspendCatching { workingPdfFile.copyTo(beforeFile, overwrite = true) }.getOrElse { return false }
        val ok = try {
            runSuspendCatching { mutator(workingPdfFile) }.getOrDefault(false)
        } catch (e: CancellationException) {
            runCatching { beforeFile.delete() }
            throw e
        }
        if (!ok) {
            runCatching { beforeFile.delete() }
            return false
        }
        beforeSnapshot = beforeFile
        afterSnapshot = null
        return true
    }

    override suspend fun undo(workingPdfFile: File): Boolean {
        val beforeFile = beforeSnapshot ?: return false
        if (!beforeFile.exists()) return false
        return runSuspendCatching {
            val afterFile = afterSnapshot ?: File(snapshotDir, "snapshot_after_$id.pdf")
            if (!afterFile.exists()) {
                linkOrCopyPdfSnapshot(workingPdfFile, afterFile)
                afterSnapshot = afterFile
            }
            restorePdfSnapshotAtomically(beforeFile, workingPdfFile)
            true
        }.getOrDefault(false)
    }

    override fun cleanup() {
        runCatching { beforeSnapshot?.delete() }
        runCatching { afterSnapshot?.delete() }
    }
}
