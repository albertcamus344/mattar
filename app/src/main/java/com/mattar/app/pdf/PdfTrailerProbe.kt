package com.mattar.app.pdf

import java.io.File
import java.io.RandomAccessFile

internal enum class PdfTrailerProbeResult {
    /**
     * A valid PDF trailer or cross-reference stream chain (including any `/Prev` and `/XRefStm`
     * links) was parsed and confirmed to contain no `/Encrypt` entry.
     */
    UNENCRYPTED,

    /**
     * Either `/Encrypt` was detected or the trailer/cross-reference structure is unreadable,
     * truncated, non-standard, or ambiguous; callers must fall back to PDFBox.
     */
    FALLBACK,
}

/**
 * Constant-size random-access PDF trailer and cross-reference stream probe.
 *
 * Supports both classic `xref` + `trailer << ... >>` tables and PDF 1.5+ `/Type /XRef`
 * cross-reference streams, following `/Prev` and `/XRefStm` chains so incremental updates
 * and hybrid-reference/linearized PDFs cannot mask an inherited `/Encrypt` entry.
 *
 * Security & correctness invariant:
 * - Only returns [PdfTrailerProbeResult.UNENCRYPTED] when a syntactically valid trailer/xref
 *   chain with `/Size` and `/Root` is parsed and has no `/Encrypt` key.
 * - Any ambiguity, truncation, cycle, or `/Encrypt` key returns [PdfTrailerProbeResult.FALLBACK].
 */
internal object PdfTrailerProbe {
    private const val MIN_PDF_BYTES = 32L
    private const val TAIL_PROBE_BYTES = 8192L
    private const val INITIAL_XREF_PROBE_BYTES = 4096L
    private const val MAX_TRAILER_WINDOW_BYTES = 16384L
    private const val MAX_XREF_SECTIONS = 32
    private const val MAX_SUBSECTIONS_PER_PREV_XREF = 256
    private const val MAX_NESTING_DEPTH = 16
    private const val CLASSIC_XREF_ENTRY_BYTES = 20L

    private val PDF_HEADER = "%PDF-".toByteArray(Charsets.US_ASCII)
    private val EOF_MARKER = "%%EOF".toByteArray(Charsets.US_ASCII)
    private val STARTXREF_TOKEN = "startxref".toByteArray(Charsets.US_ASCII)
    private val TRAILER_TOKEN = "trailer".toByteArray(Charsets.US_ASCII)
    private val XREF_TOKEN = "xref".toByteArray(Charsets.US_ASCII)
    private val OBJ_TOKEN = "obj".toByteArray(Charsets.US_ASCII)
    private val STREAM_TOKEN = "stream".toByteArray(Charsets.US_ASCII)

    private data class SectionRequest(
        val offset: Long,
        val endHint: Long?,
    )

    private data class TrailerDictInfo(
        val hasEncrypt: Boolean,
        val hasSize: Boolean,
        val hasRoot: Boolean,
        val typeName: String?,
        val prevOffset: Long?,
        val xrefStmOffset: Long?,
        val endIndex: Int,
    )

    fun probe(file: File): PdfTrailerProbeResult {
        if (!file.exists() || !file.isFile) return PdfTrailerProbeResult.FALLBACK
        return try {
            RandomAccessFile(file, "r").use { raf ->
                probeRandomAccess(raf)
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("PdfTrailerProbe", "Trailer probe fell back to PDFBox", e) }
            PdfTrailerProbeResult.FALLBACK
        }
    }

    private fun probeRandomAccess(raf: RandomAccessFile): PdfTrailerProbeResult {
        val fileLength = raf.length()
        if (fileLength < MIN_PDF_BYTES) return PdfTrailerProbeResult.FALLBACK

        // Standard PDFs begin with "%PDF-" at byte 0. Non-zero header offsets shift startxref
        // offsets and are treated as non-standard (fall back to PDFBox).
        val header = ByteArray(PDF_HEADER.size)
        raf.seek(0L)
        if (readFullyAtMost(raf, header) < PDF_HEADER.size || !matchesAt(header, 0, PDF_HEADER)) {
            return PdfTrailerProbeResult.FALLBACK
        }

        // Read the file tail to locate the final %%EOF and preceding startxref <offset>.
        val tailLen = minOf(fileLength, TAIL_PROBE_BYTES).toInt()
        val tailStart = fileLength - tailLen
        val tailBytes = ByteArray(tailLen)
        raf.seek(tailStart)
        val tailRead = readFullyAtMost(raf, tailBytes)
        if (tailRead <= 0) return PdfTrailerProbeResult.FALLBACK

        val eofIndex = lastIndexOfBytes(tailBytes, tailRead, EOF_MARKER)
        if (eofIndex < 0) return PdfTrailerProbeResult.FALLBACK

        val startxrefLocal = lastStandaloneTokenBefore(tailBytes, eofIndex, STARTXREF_TOKEN)
        if (startxrefLocal < 0) return PdfTrailerProbeResult.FALLBACK

        val startxrefFileOffset = tailStart + startxrefLocal
        val xrefOffset = parseStartXrefOffset(tailBytes, startxrefLocal + STARTXREF_TOKEN.size, eofIndex)
            ?: return PdfTrailerProbeResult.FALLBACK
        if (xrefOffset !in 0L until startxrefFileOffset) {
            return PdfTrailerProbeResult.FALLBACK
        }

        val queue = ArrayDeque<SectionRequest>()
        queue.addLast(SectionRequest(offset = xrefOffset, endHint = startxrefFileOffset))
        val visited = HashSet<Long>()
        var sawRoot = false

        while (queue.isNotEmpty()) {
            if (visited.size >= MAX_XREF_SECTIONS) return PdfTrailerProbeResult.FALLBACK
            val req = queue.removeFirst()
            if (!visited.add(req.offset)) return PdfTrailerProbeResult.FALLBACK
            if (req.offset !in 0L until fileLength) return PdfTrailerProbeResult.FALLBACK

            val dict = probeSection(raf, fileLength, req.offset, req.endHint)
                ?: return PdfTrailerProbeResult.FALLBACK
            if (dict.hasEncrypt || !dict.hasSize) {
                return PdfTrailerProbeResult.FALLBACK
            }
            if (dict.hasRoot) {
                sawRoot = true
            }
            dict.xrefStmOffset?.let { stmOffset ->
                if (stmOffset !in 0L until fileLength) return PdfTrailerProbeResult.FALLBACK
                queue.addLast(SectionRequest(offset = stmOffset, endHint = null))
            }
            dict.prevOffset?.let { prevOffset ->
                if (prevOffset !in 0L until fileLength) return PdfTrailerProbeResult.FALLBACK
                queue.addLast(SectionRequest(offset = prevOffset, endHint = null))
            }
        }

        return if (sawRoot) PdfTrailerProbeResult.UNENCRYPTED else PdfTrailerProbeResult.FALLBACK
    }

    private fun probeSection(
        raf: RandomAccessFile,
        fileLength: Long,
        offset: Long,
        endHint: Long?,
    ): TrailerDictInfo? {
        val initialLen = minOf(fileLength - offset, INITIAL_XREF_PROBE_BYTES).toInt()
        if (initialLen <= 0) return null
        val initialBuf = ByteArray(initialLen)
        raf.seek(offset)
        val initialRead = readFullyAtMost(raf, initialBuf)
        if (initialRead <= 0) return null

        val startPos = skipWhitespaceAndComments(initialBuf, 0, initialRead)
        if (startPos >= initialRead) return null

        if (isTokenAt(initialBuf, startPos, initialRead, XREF_TOKEN)) {
            return probeClassicXref(raf, fileLength, offset, startPos + XREF_TOKEN.size, endHint)
        }
        return probeXrefStream(raf, fileLength, offset, initialBuf, initialRead, startPos)
    }

    private fun probeClassicXref(
        raf: RandomAccessFile,
        fileLength: Long,
        xrefOffset: Long,
        afterXrefRelative: Int,
        endHint: Long?,
    ): TrailerDictInfo? {
        if (endHint != null && endHint > xrefOffset) {
            val windowLen = minOf(endHint - xrefOffset, MAX_TRAILER_WINDOW_BYTES).toInt()
            val windowStart = endHint - windowLen
            val windowBuf = ByteArray(windowLen)
            raf.seek(windowStart)
            val windowRead = readFullyAtMost(raf, windowBuf)
            if (windowRead <= 0) return null
            val trailerIdx = lastStandaloneTokenBefore(windowBuf, windowRead, TRAILER_TOKEN)
            if (trailerIdx < 0) return null
            val dictStart = skipWhitespaceAndComments(windowBuf, trailerIdx + TRAILER_TOKEN.size, windowRead)
            return parseTrailerDictionary(windowBuf, dictStart, windowRead)
        }

        // For /Prev classic xref tables we have no endHint; skip 20-byte subsection entries
        // in O(number of subsections) seeks until we reach the `trailer` keyword.
        var filePos = xrefOffset + afterXrefRelative
        val scratch = ByteArray(256)
        repeat(MAX_SUBSECTIONS_PER_PREV_XREF) {
            if (filePos >= fileLength) return null
            val toRead = minOf(fileLength - filePos, scratch.size.toLong()).toInt()
            raf.seek(filePos)
            val read = readFullyAtMost(raf, scratch, toRead)
            if (read <= 0) return null

            val pos = skipWhitespaceAndComments(scratch, 0, read)
            if (pos >= read) {
                filePos += read
                return@repeat
            }
            if (isTokenAt(scratch, pos, read, TRAILER_TOKEN)) {
                val trailerFileOffset = filePos + pos + TRAILER_TOKEN.size
                val dictLen = minOf(fileLength - trailerFileOffset, MAX_TRAILER_WINDOW_BYTES).toInt()
                if (dictLen <= 0) return null
                val dictBuf = ByteArray(dictLen)
                raf.seek(trailerFileOffset)
                val dictRead = readFullyAtMost(raf, dictBuf)
                if (dictRead <= 0) return null
                val dictStart = skipWhitespaceAndComments(dictBuf, 0, dictRead)
                return parseTrailerDictionary(dictBuf, dictStart, dictRead)
            }

            // Expect classic xref subsection header: `<firstObj> <count><eol>`
            val firstObjEnd = readUnsignedLongEnd(scratch, pos, read) ?: return null
            val countStart = skipInlineWhitespace(scratch, firstObjEnd, read)
            if (countStart == firstObjEnd) return null
            val countResult = parseUnsignedLong(scratch, countStart, read) ?: return null
            val eolEnd = skipToAfterEol(scratch, countResult.endIndex, read) ?: return null
            val entryBytes = runCatching {
                Math.multiplyExact(countResult.value, CLASSIC_XREF_ENTRY_BYTES)
            }.getOrNull() ?: return null
            val nextFilePos = filePos + eolEnd + entryBytes
            if (nextFilePos <= filePos || nextFilePos >= fileLength) return null
            filePos = nextFilePos
        }
        return null
    }

    private fun probeXrefStream(
        raf: RandomAccessFile,
        fileLength: Long,
        offset: Long,
        initialBuf: ByteArray,
        initialRead: Int,
        startPos: Int,
    ): TrailerDictInfo? {
        val parsed = tryParseXrefStreamFromBuffer(initialBuf, initialRead, startPos)
        if (parsed != null) return parsed

        // Retry with a larger window if the XRef stream dictionary exceeded INITIAL_XREF_PROBE_BYTES.
        val maxLen = minOf(fileLength - offset, MAX_TRAILER_WINDOW_BYTES).toInt()
        if (maxLen <= initialRead) return null
        val largerBuf = ByteArray(maxLen)
        raf.seek(offset)
        val largerRead = readFullyAtMost(raf, largerBuf)
        if (largerRead <= initialRead) return null
        val largerStart = skipWhitespaceAndComments(largerBuf, 0, largerRead)
        return tryParseXrefStreamFromBuffer(largerBuf, largerRead, largerStart)
    }

    private fun tryParseXrefStreamFromBuffer(
        buf: ByteArray,
        len: Int,
        startPos: Int,
    ): TrailerDictInfo? {
        // Expect indirect object header: `<objNum> <genNum> obj << ... >> stream`
        val objNumEnd = readUnsignedLongEnd(buf, startPos, len) ?: return null
        val genStart = skipWhitespaceAndComments(buf, objNumEnd, len)
        if (genStart == objNumEnd) return null
        val genEnd = readUnsignedLongEnd(buf, genStart, len) ?: return null
        val objKwStart = skipWhitespaceAndComments(buf, genEnd, len)
        if (objKwStart == genEnd || !isTokenAt(buf, objKwStart, len, OBJ_TOKEN)) return null

        val dictStart = skipWhitespaceAndComments(buf, objKwStart + OBJ_TOKEN.size, len)
        val dict = parseTrailerDictionary(buf, dictStart, len) ?: return null
        if (dict.typeName != "XRef") return null

        val afterDict = skipWhitespaceAndComments(buf, dict.endIndex, len)
        if (!isTokenAt(buf, afterDict, len, STREAM_TOKEN)) return null
        return dict
    }

    private fun parseTrailerDictionary(buf: ByteArray, start: Int, len: Int): TrailerDictInfo? {
        if (start + 1 >= len || buf[start] != '<'.code.toByte() || buf[start + 1] != '<'.code.toByte()) {
            return null
        }
        val parser = DictParser(buf, start + 2, len)
        return parser.parseTopLevel()
    }

    private class DictParser(
        private val buf: ByteArray,
        private var pos: Int,
        private val len: Int,
    ) {
        fun parseTopLevel(): TrailerDictInfo? {
            var hasEncrypt = false
            var hasSize = false
            var hasRoot = false
            var typeName: String? = null
            var prevOffset: Long? = null
            var xrefStmOffset: Long? = null

            while (true) {
                pos = skipWhitespaceAndComments(buf, pos, len)
                if (pos >= len) return null
                if (pos + 1 < len && buf[pos] == '>'.code.toByte() && buf[pos + 1] == '>'.code.toByte()) {
                    pos += 2
                    return TrailerDictInfo(
                        hasEncrypt = hasEncrypt,
                        hasSize = hasSize,
                        hasRoot = hasRoot,
                        typeName = typeName,
                        prevOffset = prevOffset,
                        xrefStmOffset = xrefStmOffset,
                        endIndex = pos,
                    )
                }

                val key = readName() ?: return null
                pos = skipWhitespaceAndComments(buf, pos, len)
                if (pos >= len) return null

                when (key) {
                    "Encrypt" -> {
                        hasEncrypt = true
                        return TrailerDictInfo(
                            hasEncrypt = true,
                            hasSize = hasSize,
                            hasRoot = hasRoot,
                            typeName = typeName,
                            prevOffset = prevOffset,
                            xrefStmOffset = xrefStmOffset,
                            endIndex = pos,
                        )
                    }
                    "Type" -> {
                        if (buf[pos] == '/'.code.toByte()) {
                            typeName = readName() ?: return null
                        } else if (!skipValue(1)) {
                            return null
                        }
                    }
                    "Size" -> {
                        val sizeVal = readDirectUnsignedLong() ?: return null
                        if (sizeVal > 0L) hasSize = true
                    }
                    "Root" -> {
                        if (!skipValue(1)) return null
                        hasRoot = true
                    }
                    "Prev" -> {
                        prevOffset = readDirectUnsignedLong() ?: return null
                    }
                    "XRefStm" -> {
                        xrefStmOffset = readDirectUnsignedLong() ?: return null
                    }
                    else -> {
                        if (!skipValue(1)) return null
                    }
                }
            }
        }

        private fun readDirectUnsignedLong(): Long? {
            val parsed = parseUnsignedLong(buf, pos, len) ?: return null
            // Ensure this is a direct integer and not an indirect reference like `10 0 R`.
            val after = skipWhitespaceAndComments(buf, parsed.endIndex, len)
            if (after < len) {
                val secondEnd = readUnsignedLongEnd(buf, after, len)
                if (secondEnd != null) {
                    val rPos = skipWhitespaceAndComments(buf, secondEnd, len)
                    if (rPos < len && buf[rPos] == 'R'.code.toByte() && isDelimiterOrWhitespaceAt(buf, rPos + 1, len)) {
                        return null
                    }
                }
            }
            pos = parsed.endIndex
            return parsed.value
        }

        private fun readName(): String? {
            if (pos >= len || buf[pos] != '/'.code.toByte()) return null
            pos++
            val sb = StringBuilder()
            while (pos < len) {
                val b = buf[pos].toInt() and 0xFF
                if (isWhitespace(b) || isDelimiter(b)) break
                if (b == '#'.code && pos + 2 < len) {
                    val hi = hexDigit(buf[pos + 1].toInt() and 0xFF)
                    val lo = hexDigit(buf[pos + 2].toInt() and 0xFF)
                    if (hi >= 0 && lo >= 0) {
                        sb.append(((hi shl 4) or lo).toChar())
                        pos += 3
                        continue
                    }
                }
                sb.append(b.toChar())
                pos++
            }
            return sb.toString()
        }

        private fun skipValue(depth: Int): Boolean {
            if (depth > MAX_NESTING_DEPTH) return false
            pos = skipWhitespaceAndComments(buf, pos, len)
            if (pos >= len) return false

            return when (val b = buf[pos].toInt() and 0xFF) {
                '<'.code -> {
                    if (pos + 1 < len && buf[pos + 1] == '<'.code.toByte()) {
                        skipNestedDict(depth + 1)
                    } else {
                        skipHexString()
                    }
                }
                '['.code -> skipArray(depth + 1)
                '('.code -> skipLiteralString()
                '/'.code -> readName() != null
                else -> skipPrimitiveOrRef()
            }
        }

        private fun skipNestedDict(depth: Int): Boolean {
            if (depth > MAX_NESTING_DEPTH) return false
            pos += 2 // consume "<<"
            while (true) {
                pos = skipWhitespaceAndComments(buf, pos, len)
                if (pos >= len) return false
                if (pos + 1 < len && buf[pos] == '>'.code.toByte() && buf[pos + 1] == '>'.code.toByte()) {
                    pos += 2
                    return true
                }
                if (readName() == null) return false
                if (!skipValue(depth + 1)) return false
            }
        }

        private fun skipArray(depth: Int): Boolean {
            if (depth > MAX_NESTING_DEPTH) return false
            pos++ // consume '['
            while (true) {
                pos = skipWhitespaceAndComments(buf, pos, len)
                if (pos >= len) return false
                if (buf[pos] == ']'.code.toByte()) {
                    pos++
                    return true
                }
                if (!skipValue(depth + 1)) return false
            }
        }

        private fun skipLiteralString(): Boolean {
            pos++ // consume '('
            var parenDepth = 1
            while (pos < len && parenDepth > 0) {
                when (buf[pos].toInt() and 0xFF) {
                    '\\'.code -> {
                        pos += 2 // skip escaped byte
                    }
                    '('.code -> {
                        parenDepth++
                        pos++
                    }
                    ')'.code -> {
                        parenDepth--
                        pos++
                    }
                    else -> pos++
                }
            }
            return parenDepth == 0
        }

        private fun skipHexString(): Boolean {
            pos++ // consume '<'
            while (pos < len) {
                if (buf[pos] == '>'.code.toByte()) {
                    pos++
                    return true
                }
                pos++
            }
            return false
        }

        private fun skipPrimitiveOrRef(): Boolean {
            val tokenStart = pos
            while (pos < len) {
                val b = buf[pos].toInt() and 0xFF
                if (isWhitespace(b) || isDelimiter(b)) break
                pos++
            }
            if (pos == tokenStart) return false

            // If this token is an unsigned integer, check for an indirect reference `<obj> <gen> R`.
            if (isAllDigits(buf, tokenStart, pos)) {
                val saved = pos
                val genStart = skipWhitespaceAndComments(buf, pos, len)
                val genEnd = readUnsignedLongEnd(buf, genStart, len)
                if (genEnd != null) {
                    val rPos = skipWhitespaceAndComments(buf, genEnd, len)
                    if (rPos < len && buf[rPos] == 'R'.code.toByte() && isDelimiterOrWhitespaceAt(buf, rPos + 1, len)) {
                        pos = rPos + 1
                        return true
                    }
                }
                pos = saved
            }
            return true
        }
    }

    private data class ParsedLong(val value: Long, val endIndex: Int)

    private fun parseStartXrefOffset(buf: ByteArray, start: Int, limit: Int): Long? {
        val numStart = skipWhitespaceAndComments(buf, start, limit)
        val parsed = parseUnsignedLong(buf, numStart, limit) ?: return null
        val after = skipWhitespaceAndComments(buf, parsed.endIndex, limit)
        if (after != limit) return null
        return parsed.value
    }

    private fun readUnsignedLongEnd(buf: ByteArray, start: Int, limit: Int): Int? {
        if (start >= limit) return null
        var i = start
        while (i < limit && (buf[i].toInt() and 0xFF) in '0'.code..'9'.code) {
            i++
        }
        if (i == start || i - start > 18) return null
        if (!isDelimiterOrWhitespaceAt(buf, i, limit)) return null
        return i
    }

    private fun parseUnsignedLong(buf: ByteArray, start: Int, limit: Int): ParsedLong? {
        val end = readUnsignedLongEnd(buf, start, limit) ?: return null
        var value = 0L
        for (i in start until end) {
            value = value * 10L + ((buf[i].toInt() and 0xFF) - '0'.code)
        }
        return ParsedLong(value, end)
    }

    private fun isAllDigits(buf: ByteArray, start: Int, end: Int): Boolean {
        if (start >= end || end - start > 18) return false
        for (i in start until end) {
            if ((buf[i].toInt() and 0xFF) !in '0'.code..'9'.code) return false
        }
        return true
    }

    private fun skipWhitespaceAndComments(buf: ByteArray, start: Int, limit: Int): Int {
        var i = start
        while (i < limit) {
            val b = buf[i].toInt() and 0xFF
            if (isWhitespace(b)) {
                i++
            } else if (b == '%'.code) {
                i++
                while (i < limit) {
                    val c = buf[i].toInt() and 0xFF
                    if (c == '\n'.code || c == '\r'.code) break
                    i++
                }
            } else {
                break
            }
        }
        return i
    }

    private fun skipInlineWhitespace(buf: ByteArray, start: Int, limit: Int): Int {
        var i = start
        while (i < limit) {
            val b = buf[i].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code) i++ else break
        }
        return i
    }

    private fun skipToAfterEol(buf: ByteArray, start: Int, limit: Int): Int? {
        var i = skipInlineWhitespace(buf, start, limit)
        if (i >= limit) return null
        return when (buf[i].toInt() and 0xFF) {
            '\r'.code -> if (i + 1 < limit && buf[i + 1] == '\n'.code.toByte()) i + 2 else i + 1
            '\n'.code -> i + 1
            else -> null
        }
    }

    private fun isTokenAt(buf: ByteArray, pos: Int, limit: Int, token: ByteArray): Boolean {
        if (pos < 0 || pos + token.size > limit) return false
        if (!matchesAt(buf, pos, token)) return false
        val afterPos = pos + token.size
        return isDelimiterOrWhitespaceAt(buf, afterPos, limit)
    }

    private fun lastStandaloneTokenBefore(buf: ByteArray, limit: Int, token: ByteArray): Int {
        var idx = lastIndexOfBytes(buf, limit, token)
        while (idx >= 0) {
            val beforeOk = idx == 0 || isDelimiterOrWhitespace(buf[idx - 1].toInt() and 0xFF)
            val afterPos = idx + token.size
            val afterOk = isDelimiterOrWhitespaceAt(buf, afterPos, limit)
            if (beforeOk && afterOk) return idx
            idx = lastIndexOfBytes(buf, idx, token)
        }
        return -1
    }

    private fun lastIndexOfBytes(buf: ByteArray, limit: Int, needle: ByteArray): Int {
        if (needle.isEmpty() || limit < needle.size) return -1
        for (i in (limit - needle.size) downTo 0) {
            if (matchesAt(buf, i, needle)) return i
        }
        return -1
    }

    private fun matchesAt(buf: ByteArray, offset: Int, needle: ByteArray): Boolean {
        for (j in needle.indices) {
            if (buf[offset + j] != needle[j]) return false
        }
        return true
    }

    private fun readFullyAtMost(raf: RandomAccessFile, buffer: ByteArray, maxBytes: Int = buffer.size): Int {
        var total = 0
        while (total < maxBytes) {
            val n = raf.read(buffer, total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun isWhitespace(b: Int): Boolean =
        b == 0x00 || b == 0x09 || b == 0x0A || b == 0x0C || b == 0x0D || b == 0x20

    private fun isDelimiter(b: Int): Boolean =
        b == '('.code || b == ')'.code || b == '<'.code || b == '>'.code ||
            b == '['.code || b == ']'.code || b == '{'.code || b == '}'.code ||
            b == '/'.code || b == '%'.code

    private fun isDelimiterOrWhitespace(b: Int): Boolean = isWhitespace(b) || isDelimiter(b)

    private fun isDelimiterOrWhitespaceAt(buf: ByteArray, pos: Int, limit: Int): Boolean =
        pos >= limit || isDelimiterOrWhitespace(buf[pos].toInt() and 0xFF)

    private fun hexDigit(b: Int): Int = when (b) {
        in '0'.code..'9'.code -> b - '0'.code
        in 'a'.code..'f'.code -> b - 'a'.code + 10
        in 'A'.code..'F'.code -> b - 'A'.code + 10
        else -> -1
    }
}
