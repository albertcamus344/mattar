package com.mattar.app.pdf

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide once-only initializer for PDFBox Android resources.
 *
 * Replaces duplicate eager `PDFBoxResourceLoader.init(...)` calls in store and engine constructors
 * so PDFBox asset loading is deferred until the first background PDFBox operation.
 */
object PdfBoxRuntime {
    private val initialized = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    internal var initCallCount: Int = 0
        private set

    fun registerContext(context: Context?) {
        val ctx = context ?: return
        if (appContext == null) {
            appContext = ctx.applicationContext ?: ctx
        }
    }

    fun ensureInitialized(context: Context? = null) {
        if (context != null) {
            registerContext(context)
        }
        val ctx = context ?: appContext ?: return
        if (initialized.get()) return
        synchronized(this) {
            if (initialized.get()) return
            val targetContext = ctx.applicationContext ?: ctx
            runCatching {
                PDFBoxResourceLoader.init(targetContext)
                initCallCount += 1
                initialized.set(true)
            }
        }
    }

    internal fun resetForTesting() {
        synchronized(this) {
            initialized.set(false)
            initCallCount = 0
            appContext = null
        }
    }
}
