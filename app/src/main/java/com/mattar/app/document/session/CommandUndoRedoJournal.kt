package com.mattar.app.document.session

import com.mattar.app.data.AtomicMoveFallback
import com.mattar.app.data.replaceFileAtomically
import java.io.File

data class CrashRecoveryInfo(
    val documentId: String?,
    val workingPdfPath: String?,
    val editCount: Int,
    val summary: String,
)

/**
 * Manages the bounded in-memory undo and redo stacks with typing coalescing,
 * snapshot storage trimming, and transactional undo/redo execution.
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
        val ok = runCatching { cmd.undo(workingPdfFile) }.getOrDefault(false)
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
        val ok = runCatching { cmd.execute(workingPdfFile) }.getOrDefault(false)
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
        if (journalFile.exists()) {
            journalFile.delete()
        }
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
        redoStack.forEach { cleanupEvictedCommand(it) }
        redoStack.clear()
    }

    private fun cleanupEvictedCommand(command: EditCommand) {
        runCatching { command.cleanup() }
        val prefix = command.id
        sessionDir.listFiles()?.forEach { file ->
            if (file.name != "working.pdf" && file.name.contains(prefix)) {
                runCatching { file.delete() }
            }
        }
    }

    private fun trimSnapshotStorage() {
        var totalBytes = totalUndoStorageBytes()
        while (totalBytes > maxSnapshotBytes && undoStack.size > 1) {
            val oldest = undoStack.removeFirst()
            cleanupEvictedCommand(oldest)
            totalBytes = totalUndoStorageBytes()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Journal Persistence & Crash Recovery (Pure Kotlin serialization)
    // ---------------------------------------------------------------------------------------------

    private fun persistJournalLocked() {
        runCatching {
            val sb = StringBuilder()
            sb.append("{\n")
            sb.append("  \"updatedAt\": ").append(System.currentTimeMillis()).append(",\n")
            sb.append("  \"hasUnsavedChanges\": ").append(hasUnsavedChanges).append(",\n")
            val docId = activeDocumentId
            if (docId != null) {
                sb.append("  \"documentId\": \"").append(escapeJson(docId)).append("\",\n")
            }
            val workPath = activeWorkingPdfPath
            if (workPath != null) {
                sb.append("  \"workingPdfPath\": \"").append(escapeJson(workPath)).append("\",\n")
            }
            sb.append("  \"undoCount\": ").append(undoStack.size).append(",\n")
            sb.append("  \"undoStack\": [\n")
            undoStack.forEachIndexed { idx, cmd ->
                sb.append("    {\"id\": \"").append(escapeJson(cmd.id))
                    .append("\", \"label\": \"").append(escapeJson(cmd.label))
                    .append("\", \"pageIndex\": ").append(cmd.pageIndex ?: -1)
                    .append(", \"timestamp\": ").append(cmd.timestamp).append("}")
                if (idx < undoStack.size - 1) sb.append(",")
                sb.append("\n")
            }
            sb.append("  ],\n")
            sb.append("  \"redoStack\": [\n")
            redoStack.forEachIndexed { idx, cmd ->
                sb.append("    {\"id\": \"").append(escapeJson(cmd.id))
                    .append("\", \"label\": \"").append(escapeJson(cmd.label))
                    .append("\", \"pageIndex\": ").append(cmd.pageIndex ?: -1)
                    .append(", \"timestamp\": ").append(cmd.timestamp).append("}")
                if (idx < redoStack.size - 1) sb.append(",")
                sb.append("\n")
            }
            sb.append("  ]\n")
            sb.append("}\n")

            sessionDir.mkdirs()
            val temp = File(sessionDir, ".journal.tmp.${java.util.UUID.randomUUID()}")
            temp.writeText(sb.toString())
            replaceFileAtomically(temp, journalFile, AtomicMoveFallback.ANY_EXCEPTION)
        }
    }

    fun hasPendingCrashRecovery(): Boolean {
        val text = readJournalTextIfPresent() ?: return false
        return hasPendingCrashRecoveryIn(text)
    }

    fun readRecoveryInfo(): CrashRecoveryInfo? {
        val text = readJournalTextIfPresent() ?: return null
        if (!hasPendingCrashRecoveryIn(text)) return null
        return runCatching {
            val undoCount = UNDO_COUNT_REGEX.find(text)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (undoCount <= 0) return@runCatching null
            val docId = extractJsonString(text, "documentId")
            val workPath = extractJsonString(text, "workingPdfPath")
            CrashRecoveryInfo(
                documentId = docId,
                workingPdfPath = workPath,
                editCount = undoCount,
                summary = if (undoCount == 1) "1 unsaved edit" else "$undoCount unsaved edits",
            )
        }.getOrNull()
    }

    private fun readJournalTextIfPresent(): String? {
        if (!journalFile.exists() || journalFile.length() == 0L) return null
        return runCatching { journalFile.readText() }.getOrNull()
    }

    private fun hasPendingCrashRecoveryIn(text: String): Boolean {
        val unsavedMatch = HAS_UNSAVED_REGEX.find(text)
        if (unsavedMatch != null && unsavedMatch.groupValues[1] == "false") {
            return false
        }
        val count = UNDO_COUNT_REGEX.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return count > 0
    }

    private fun extractJsonString(json: String, key: String): String? {
        val regex = when (key) {
            "documentId" -> DOCUMENT_ID_REGEX
            "workingPdfPath" -> WORKING_PDF_PATH_REGEX
            else -> Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        }
        val match = regex.find(json) ?: return null
        return match.groupValues[1]
            .replace("\\\"", "\"")
            .replace("\\n", "\n")
            .replace("\\\\", "\\")
            .takeIf { it.isNotBlank() }
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

    companion object {
        const val DEFAULT_MAX_STEPS = 100
        const val DEFAULT_MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L // 64 MB
        private val HAS_UNSAVED_REGEX = Regex("\"hasUnsavedChanges\"\\s*:\\s*(true|false)")
        private val UNDO_COUNT_REGEX = Regex("\"undoCount\"\\s*:\\s*(\\d+)")
        private val DOCUMENT_ID_REGEX = Regex("\"documentId\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val WORKING_PDF_PATH_REGEX = Regex("\"workingPdfPath\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    }
}
