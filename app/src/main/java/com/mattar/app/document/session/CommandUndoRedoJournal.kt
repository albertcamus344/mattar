package com.mattar.app.document.session

import com.mattar.app.R
import com.mattar.app.data.AtomicMoveFallback
import com.mattar.app.data.replaceFileAtomically
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.model.UiText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CrashRecoveryInfo(
    val documentId: String?,
    val workingPdfPath: String?,
    val editCount: Int,
    val summary: UiText,
    val lastEditLabel: String? = null,
)

/**
 * Manages the bounded in-memory undo and redo stacks with snapshot storage trimming,
 * transactional undo/redo execution, and crash-recovery journal persistence.
 */
class CommandUndoRedoJournal(
    private val sessionDir: File,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val maxSnapshotBytes: Long = DEFAULT_MAX_SNAPSHOT_BYTES,
) {
    private val undoStack = ArrayDeque<EditCommand>()
    private val redoStack = ArrayDeque<EditCommand>()
    private val journalFile = File(sessionDir, "journal.json")
    private var activeDocumentId: String? = null
    private var activeWorkingPdfPath: String? = null
    private var hasUnsavedChanges: Boolean = false

    val canUndo: Boolean
        @Synchronized get() = undoStack.isNotEmpty()
    val canRedo: Boolean
        @Synchronized get() = redoStack.isNotEmpty()
    val undoCount: Int
        @Synchronized get() = undoStack.size

    // Directory creation is deferred until the first journal write to avoid main-thread disk I/O.

    @Synchronized
    fun setSessionContext(documentId: String?, workingPdfPath: String?) {
        activeDocumentId = documentId
        activeWorkingPdfPath = workingPdfPath
    }

    /**
     * Marks the current working state as saved so startup crash recovery will not prompt
     * for edits that have already been persisted to the document.
     */
    @Synchronized
    fun clearRecoveryPointer() {
        hasUnsavedChanges = false
        persistJournalLocked()
    }

    @Synchronized
    fun pushCommand(command: EditCommand) {
        undoStack.addLast(command)

        // A new command clears the redo stack
        clearRedoStackInternal()

        // Enforce step count limit
        while (undoStack.size > maxSteps) {
            val evicted = undoStack.removeFirst()
            cleanupEvictedCommand(evicted)
        }

        // Enforce snapshot byte limit
        trimSnapshotStorage()

        hasUnsavedChanges = true
        persistJournalLocked()
    }

    /**
     * Transactional undo: runs [EditCommand.undo] on [workingPdfFile] first, and only moves
     * the command from [undoStack] to [redoStack] if [EditCommand.undo] succeeds.
     */
    suspend fun undo(workingPdfFile: File): EditCommand? {
        val cmd = synchronized(this) { undoStack.lastOrNull() } ?: return null
        val ok = runSuspendCatching { cmd.undo(workingPdfFile) }.getOrDefault(false)
        if (!ok) return null
        synchronized(this) {
            if (undoStack.lastOrNull()?.id == cmd.id) {
                undoStack.removeLast()
                redoStack.addLast(cmd)
                hasUnsavedChanges = true
                persistJournalLocked()
            }
        }
        return cmd
    }

    /**
     * Transactional redo: runs [EditCommand.execute] on [workingPdfFile] first, and only moves
     * the command from [redoStack] to [undoStack] if [EditCommand.execute] succeeds.
     */
    suspend fun redo(workingPdfFile: File): EditCommand? {
        val cmd = synchronized(this) { redoStack.lastOrNull() } ?: return null
        val ok = runSuspendCatching { cmd.execute(workingPdfFile) }.getOrDefault(false)
        if (!ok) return null
        synchronized(this) {
            if (redoStack.lastOrNull()?.id == cmd.id) {
                redoStack.removeLast()
                undoStack.addLast(cmd)
                hasUnsavedChanges = true
                persistJournalLocked()
            }
        }
        return cmd
    }

    @Synchronized
    fun clear() {
        undoStack.forEach { cleanupEvictedCommand(it) }
        undoStack.clear()
        clearRedoStackInternal()
        hasUnsavedChanges = false
        activeDocumentId = null
        activeWorkingPdfPath = null
        journalFile.delete()
    }

    /**
     * Total bytes used on disk in [sessionDir] (excluding `working.pdf`) plus any in-memory
     * command payloads not backed by a file in [sessionDir].
     */
    @Synchronized
    fun totalUndoStorageBytes(): Long {
        val diskBytes = sessionDir.listFiles()
            ?.filter { it.name != "working.pdf" }
            ?.sumOf { it.length() } ?: 0L
        return if (diskBytes > 0L) {
            diskBytes
        } else {
            undoStack.sumOf { it.payloadBytes } + redoStack.sumOf { it.payloadBytes }
        }
    }

    private fun clearRedoStackInternal() {
        val undoFiles = sessionDir.listFiles()?.filter { it.name != "working.pdf" }.orEmpty()
        redoStack.forEach { cleanupEvictedCommand(it, undoFiles) }
        redoStack.clear()
    }

    private fun cleanupEvictedCommand(command: EditCommand, existingFiles: List<File>? = null) {
        runCatching { command.cleanup() }
        val prefix = command.id
        val files = existingFiles ?: sessionDir.listFiles()?.filter { it.name != "working.pdf" }.orEmpty()
        files.forEach { file ->
            if (file.name.contains(prefix)) {
                runCatching { file.delete() }
            }
        }
    }

    private fun trimSnapshotStorage() {
        if (undoStack.size <= 1) return
        val undoFiles = sessionDir.listFiles()?.filter { it.name != "working.pdf" }?.toMutableList()
        var totalBytes = if (undoFiles != null && undoFiles.isNotEmpty()) {
            undoFiles.sumOf { it.length() }
        } else {
            undoStack.sumOf { it.payloadBytes } + redoStack.sumOf { it.payloadBytes }
        }
        while (totalBytes > maxSnapshotBytes && undoStack.size > 1) {
            val oldest = undoStack.removeFirst()
            runCatching { oldest.cleanup() }
            val prefix = oldest.id
            if (undoFiles != null && undoFiles.isNotEmpty()) {
                val iter = undoFiles.iterator()
                while (iter.hasNext()) {
                    val file = iter.next()
                    if (file.name.contains(prefix)) {
                        totalBytes -= file.length()
                        runCatching { file.delete() }
                        iter.remove()
                    }
                }
            } else {
                totalBytes -= oldest.payloadBytes
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Journal Persistence & Crash Recovery
    // ---------------------------------------------------------------------------------------------

    private fun persistJournalLocked() {
        runCatching {
            val root = JSONObject().apply {
                put("updatedAt", System.currentTimeMillis())
                put("hasUnsavedChanges", hasUnsavedChanges)
                activeDocumentId?.let { put("documentId", it) }
                activeWorkingPdfPath?.let { put("workingPdfPath", it) }
                put("undoCount", undoStack.size)
                put("undoStack", commandStackToJsonArray(undoStack))
                put("redoStack", commandStackToJsonArray(redoStack))
            }

            sessionDir.mkdirs()
            val temp = File(sessionDir, ".journal.tmp.${java.util.UUID.randomUUID()}")
            temp.writeText(root.toString(2) + "\n")
            replaceFileAtomically(temp, journalFile, AtomicMoveFallback.ANY_EXCEPTION)
        }
    }

    private fun commandStackToJsonArray(stack: Iterable<EditCommand>): JSONArray = JSONArray().apply {
        for (cmd in stack) {
            put(
                JSONObject().apply {
                    put("id", cmd.id)
                    put("label", cmd.label)
                    put("pageIndex", cmd.pageIndex ?: -1)
                    put("timestamp", cmd.timestamp)
                },
            )
        }
    }

    fun readRecoveryInfo(): CrashRecoveryInfo? {
        val text = readJournalTextIfPresent() ?: return null
        return runCatching {
            val json = JSONObject(text)
            if (!json.optBoolean("hasUnsavedChanges", true)) {
                return@runCatching null
            }
            val undoCount = json.optInt("undoCount", 0)
            if (undoCount <= 0) return@runCatching null
            val docId = json.optNonBlankString("documentId")
            val workPath = json.optNonBlankString("workingPdfPath")
            val lastEditLabel = extractLastUndoLabel(json)
            val baseSummary = UiText.plural(R.plurals.vm_unsaved_edit_count, undoCount)
            CrashRecoveryInfo(
                documentId = docId,
                workingPdfPath = workPath,
                editCount = undoCount,
                summary = if (!lastEditLabel.isNullOrBlank()) {
                    UiText.res(R.string.vm_unsaved_edit_summary_with_last, baseSummary, lastEditLabel)
                } else {
                    baseSummary
                },
                lastEditLabel = lastEditLabel,
            )
        }.getOrNull()
    }

    private fun extractLastUndoLabel(json: JSONObject): String? {
        val undoArray = json.optJSONArray("undoStack") ?: return null
        for (idx in undoArray.length() - 1 downTo 0) {
            val label = undoArray.optJSONObject(idx)?.optNonBlankString("label")
            if (label != null) return label
        }
        return null
    }

    private fun JSONObject.optNonBlankString(key: String): String? {
        if (isNull(key)) return null
        return optString(key, "").takeIf { it.isNotBlank() }
    }

    private fun readJournalTextIfPresent(): String? {
        if (!journalFile.exists() || journalFile.length() == 0L) return null
        return runCatching { journalFile.readText() }.getOrNull()
    }

    companion object {
        const val DEFAULT_MAX_STEPS = 100
        const val DEFAULT_MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L // 64 MB
    }
}
