package com.mattar.app.data

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import com.mattar.app.model.SavedSignature
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class SignatureStore(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    maxCacheBytes: Int = DEFAULT_CACHE_BYTES,
) {
    private val sigDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.filesDir, "signatures")
    }
    private val tempDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.cacheDir, "sig_temp")
    }

    private val bitmapCache = object : LruCache<String, Bitmap>(maxCacheBytes.coerceAtLeast(256 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            value.allocationByteCount.coerceAtLeast(1)
    }

    @Volatile
    private var dirsReady: Boolean = false

    @Volatile
    private var bootstrapped: Boolean = false

    private val _signaturesFlow = MutableStateFlow<List<SavedSignature>>(emptyList())
    val signaturesFlow: StateFlow<List<SavedSignature>> = _signaturesFlow.asStateFlow()

    private fun ensureDirectoriesLocked() {
        if (dirsReady) return
        sigDir.mkdirs()
        tempDir.mkdirs()
        dirsReady = true
    }

    /**
     * Idempotent background bootstrap: ensures storage directories exist, sweeps any leftover
     * temporary files once, and populates [signaturesFlow].
     */
    @Synchronized
    fun bootstrap(forceReload: Boolean = false): List<SavedSignature> {
        ensureDirectoriesLocked()
        if (!bootstrapped) {
            sweepTemporaryFiles()
            refreshFlow()
            bootstrapped = true
        } else if (forceReload) {
            refreshFlow()
        }
        return _signaturesFlow.value
    }

    @Synchronized
    fun refresh() {
        ensureDirectoriesLocked()
        refreshFlow()
        bootstrapped = true
    }

    private fun refreshFlow() {
        _signaturesFlow.value = listSignaturesInternal()
    }

    private fun sweepTemporaryFiles() {
        runCatching {
            sigDir.listFiles { f -> f.name.startsWith(".tmp_") }?.forEach { runCatching { it.delete() } }
            tempDir.listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    @Synchronized
    fun listSignatures(): List<SavedSignature> {
        ensureDirectoriesLocked()
        return listSignaturesInternal()
    }

    private fun listSignaturesInternal(): List<SavedSignature> {
        val files = sigDir.listFiles { f ->
            f.isFile && f.extension.equals("png", ignoreCase = true) && !f.name.startsWith(".")
        } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.map { file ->
            SavedSignature(
                id = file.nameWithoutExtension,
                filePath = file.absolutePath,
                createdAt = file.lastModified(),
                isInitials = file.name.contains("initials", ignoreCase = true),
            )
        }
    }

    internal var compressBitmap: (Bitmap, FileOutputStream) -> Boolean = { bitmap, out ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    }

    @Synchronized
    fun saveSignature(bitmap: Bitmap, isInitials: Boolean = false): SavedSignature? {
        ensureDirectoriesLocked()
        val id = UUID.randomUUID().toString() + if (isInitials) "_initials" else ""
        val temp = File(sigDir, ".tmp_sig_$id.png")
        val destination = File(sigDir, "$id.png")
        return runCatching {
            val compressed = FileOutputStream(temp).use { out ->
                compressBitmap(bitmap, out)
            }
            if (!compressed || !temp.exists() || temp.length() <= 0L) {
                return@runCatching null
            }
            replaceFileAtomically(temp, destination, AtomicMoveFallback.ANY_EXCEPTION)
            val sig = SavedSignature(
                id = id,
                filePath = destination.absolutePath,
                createdAt = destination.lastModified(),
                isInitials = isInitials,
            )
            bitmapCache.remove(id)
            bitmapCache.put(id, bitmap)
            refreshFlow()
            bootstrapped = true
            sig
        }.getOrNull().also {
            if (temp.exists()) temp.delete()
        }
    }

    fun getCachedBitmap(id: String): Bitmap? = bitmapCache.get(id)

    suspend fun loadBitmapAsync(sig: SavedSignature): Bitmap? {
        bitmapCache.get(sig.id)?.let { return it }
        return withContext(ioDispatcher) {
            bitmapCache.get(sig.id)?.let { return@withContext it }
            val decoded = loadBitmap(sig)
            if (decoded != null) {
                bitmapCache.put(sig.id, decoded)
            }
            decoded
        }
    }

    fun loadBitmap(sig: SavedSignature): Bitmap? {
        val file = File(sig.filePath)
        if (!file.isFile) return null
        return runSuspendCatching {
            BoundedBitmapDecoder.decodeFile(
                file = file,
                maxLongEdge = BoundedBitmapDecoder.SIGNATURE_MAX_LONG_EDGE,
                preferredConfig = Bitmap.Config.ARGB_8888,
            )
        }.getOrNull()
    }

    @Synchronized
    fun deleteSignature(sig: SavedSignature) {
        ensureDirectoriesLocked()
        bitmapCache.remove(sig.id)
        runCatching { File(sig.filePath).delete() }
        refreshFlow()
    }

    @Synchronized
    fun deleteSignatureById(id: String): Boolean {
        ensureDirectoriesLocked()
        bitmapCache.remove(id)
        val target = File(sigDir, "$id.png")
        val deleted = if (target.exists()) runCatching { target.delete() }.getOrDefault(false) else false
        refreshFlow()
        return deleted
    }

    companion object {
        const val DEFAULT_CACHE_BYTES = 8 * 1024 * 1024 // 8 MiB
    }
}
