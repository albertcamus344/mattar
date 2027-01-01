package com.mattar.app.document.session

import com.mattar.app.R
import com.mattar.app.data.AtomicMoveFallback
import com.mattar.app.data.replaceFileAtomically
import com.mattar.app.data.runSuspendCatching
import com.mattar.app.model.UiText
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
            val sb = StringBuilder(256)
            sb.append("{\n")
            sb.append("  \"updatedAt\": ").append(System.currentTimeMillis()).append(",\n")
            sb.append("  \"hasUnsavedChanges\": ").append(hasUnsavedChanges).append(",\n")
            activeDocumentId?.let {
                sb.append("  \"documentId\": \"").append(escapeJson(it)).append("\",\n")
            }
            activeWorkingPdfPath?.let {
                sb.append("  \"workingPdfPath\": \"").append(escapeJson(it)).append("\",\n")
            }
            sb.append("  \"undoCount\": ").append(undoStack.size).append(",\n")
            appendCommandArrayJson(sb, "undoStack", undoStack, trailingComma = true)
            appendCommandArrayJson(sb, "redoStack", redoStack, trailingComma = false)
            sb.append("}\n")

            sessionDir.mkdirs()
            val temp = File(sessionDir, ".journal.tmp.${java.util.UUID.randomUUID()}")
            temp.writeText(sb.toString())
            replaceFileAtomically(temp, journalFile, AtomicMoveFallback.ANY_EXCEPTION)
        }
    }

    private fun appendCommandArrayJson(
        sb: StringBuilder,
        key: String,
        stack: Iterable<EditCommand>,
        trailingComma: Boolean,
    ) {
        sb.append("  \"").append(key).append("\": [\n")
        val list = stack.toList()
        list.forEachIndexed { idx, cmd ->
            sb.append("    {\"id\": \"").append(escapeJson(cmd.id))
                .append("\", \"label\": \"").append(escapeJson(cmd.label))
                .append("\", \"pageIndex\": ").append(cmd.pageIndex ?: -1)
                .append(", \"timestamp\": ").append(cmd.timestamp).append("}")
            if (idx < list.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ]").append(if (trailingComma) ",\n" else "\n")
    }

    fun readRecoveryInfo(): CrashRecoveryInfo? {
        val text = readJournalTextIfPresent() ?: return null
        return runCatching {
            val unsavedMatch = HAS_UNSAVED_REGEX.find(text)
            if (unsavedMatch != null && unsavedMatch.groupValues[1] == "false") {
                return@runCatching null
            }
            val undoCount = UNDO_COUNT_REGEX.find(text)
                ?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (undoCount <= 0) return@runCatching null
            val docId = extractJsonString(text, DOCUMENT_ID_REGEX)
            val workPath = extractJsonString(text, WORKING_PDF_PATH_REGEX)
            val lastEditLabel = extractLastUndoLabel(text)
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

    private fun extractLastUndoLabel(json: String): String? {
        val undoStart = json.indexOf("\"undoStack\"")
        if (undoStart < 0) return null
        val redoStart = json.indexOf("\"redoStack\"", startIndex = undoStart)
        val undoSection = if (redoStart > undoStart) {
            json.substring(undoStart, redoStart)
        } else {
            json.substring(undoStart)
        }
        val lastMatch = LABEL_REGEX.findAll(undoSection).lastOrNull() ?: return null
        return unescapeJson(lastMatch.groupValues[1]).takeIf { it.isNotBlank() }
    }

    private fun readJournalTextIfPresent(): String? {
        if (!journalFile.exists() || journalFile.length() == 0L) return null
        return runCatching { journalFile.readText() }.getOrNull()
    }

    private fun extractJsonString(json: String, regex: Regex): String? {
        val match = regex.find(json) ?: return null
        return unescapeJson(match.groupValues[1]).takeIf { it.isNotBlank() }
    }

    private fun escapeJson(s: String): String = buildString(s.length + 8) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
    }

    private fun unescapeJson(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (val next = s[i + 1]) {
                    '\\' -> append('\\')
                    '"' -> append('"')
                    'b' -> append('\b')
                    'f' -> append('\u000C')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'u' -> if (i + 5 < s.length) {
                        val hex = s.substring(i + 2, i + 6).toIntOrNull(16)
                        if (hex != null) {
                            append(hex.toChar())
                            i += 6
                            continue
                        }
                        append("\\u")
                    } else {
                        append("\\u")
                    }
                    else -> append(next)
                }
                i += 2
            } else {
                append(ch)
                i++
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_STEPS = 100
        const val DEFAULT_MAX_SNAPSHOT_BYTES = 64L * 1024L * 1024L // 64 MB
        private val HAS_UNSAVED_REGEX = Regex("\"hasUnsavedChanges\"\\s*:\\s*(true|false)")
        private val UNDO_COUNT_REGEX = Regex("\"undoCount\"\\s*:\\s*(\\d+)")
        private val DOCUMENT_ID_REGEX = Regex("\"documentId\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val WORKING_PDF_PATH_REGEX = Regex("\"workingPdfPath\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val LABEL_REGEX = Regex("\"label\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
    }
}
