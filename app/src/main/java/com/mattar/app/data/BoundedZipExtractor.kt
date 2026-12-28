package com.mattar.app.data

import java.io.OutputStream
import java.util.zip.ZipInputStream

/**
 * Bounded ZIP stream copy helper to defend against ZIP bomb decompression attacks (CWE-409).
 *
 * Counts actual decompressed bytes read from the stream rather than trusting [java.util.zip.ZipEntry.getSize].
 */
object BoundedZipExtractor {
    const val DEFAULT_MAX_ENTRY_COUNT: Int = 1_000
    const val DEFAULT_MAX_ENTRY_BYTES: Long = 32L * 1024L * 1024L // 32 MiB per entry
    const val DEFAULT_MAX_TOTAL_BYTES: Long = 128L * 1024L * 1024L // 128 MiB total
    private const val BUFFER_SIZE: Int = 8 * 1024

    /**
     * Copies the current entry from [zip] into [out] in fixed-size chunks, enforcing
     * [maxEntryBytes] and [remainingTotalBytes] on the actual decompressed byte count.
     *
     * @throws SecurityException immediately when either byte limit is exceeded.
     */
    fun copyEntryBounded(
        zip: ZipInputStream,
        out: OutputStream,
        maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
        remainingTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var entryBytes = 0L
        while (true) {
            val read = zip.read(buffer)
            if (read <= 0) break
            entryBytes += read
            if (entryBytes > maxEntryBytes) {
                throw SecurityException("Archive entry exceeds maximum allowed uncompressed size ($maxEntryBytes bytes)")
            }
            if (entryBytes > remainingTotalBytes) {
                throw SecurityException("Archive exceeds maximum allowed total uncompressed size")
            }
            out.write(buffer, 0, read)
        }
        return entryBytes
    }
}
