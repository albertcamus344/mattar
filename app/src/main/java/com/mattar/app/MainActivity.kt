package com.mattar.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.view.View
import android.view.animation.AnimationUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.mattar.app.data.ImportUriValidator
import com.mattar.app.data.SharedImageImportStaging
import com.mattar.app.features.AppViewModel
import com.mattar.app.navigation.MattarApp

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        splashScreen.setOnExitAnimationListener { splashScreenView ->
            val emphasizedDecelerate = AnimationUtils.loadInterpolator(
                this,
                R.interpolator.emphasized_decelerate,
            )
            val windowFade = ObjectAnimator.ofFloat(
                splashScreenView.view,
                View.ALPHA,
                1.0f,
                0.0f,
            )
            val animators = mutableListOf<Animator>(windowFade)
            runCatching { splashScreenView.iconView }.getOrNull()?.let { iconView ->
                animators += ObjectAnimator.ofFloat(iconView, View.SCALE_X, 1.0f, 1.36f)
                animators += ObjectAnimator.ofFloat(iconView, View.SCALE_Y, 1.0f, 1.36f)
            }
            AnimatorSet().apply {
                playTogether(animators)
                interpolator = emphasizedDecelerate
                duration = 340L
                addListener(
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            splashScreenView.remove()
                        }
                    },
                )
                start()
            }
        }
        enableEdgeToEdge()
        setContent {
            MattarApp(vm = vm)
        }
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            handleIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.refreshIfStoreChanged()
    }

    override fun onStop() {
        super.onStop()
        vm.flushAutoSaveIfDirty()
    }

    private fun handleIntent(intent: Intent?) {
        val uris = extractIncomingUris(intent)
            .filter { uri -> ImportUriValidator.isAllowedExternalUri(this, uri) }
        if (uris.isEmpty()) return
        val classification = SharedImageImportStaging.classifyIncomingUris(this, intent, uris)
        if (classification.imageUris.isNotEmpty()) {
            val skippedNonImages = classification.pdfUris.size + classification.unsupportedCount
            vm.handleIncomingSharedImageUris(
                uris = classification.imageUris,
                skippedNonImageCount = skippedNonImages,
            )
            return
        }
        val pdfUris = classification.pdfUris
        if (pdfUris.isNotEmpty()) {
            val flags = intent?.flags ?: 0
            val writableByUri = pdfUris.associateWith { uri ->
                takePersistableUriPermissionAndCheckWritable(this, uri, flags)
            }
            vm.handleIncomingExternalUris(pdfUris, writableByUri)
        }
    }

    companion object {
        internal fun takePersistableUriPermissionAndCheckWritable(
            context: Context,
            uri: Uri,
            intentFlags: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        ): Boolean {
            val hasWriteGrant = (intentFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
            val hasPersistableGrant = (intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0
            if (hasPersistableGrant) {
                val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    if (hasWriteGrant) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
                val tookRw = runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, rwFlags)
                }.isSuccess
                if (!tookRw) {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    }
                }
            }
            val persistedWrite = runCatching {
                context.contentResolver.persistedUriPermissions.any { perm ->
                    perm.uri == uri && perm.isWritePermission
                }
            }.getOrDefault(false)
            if (!hasWriteGrant && !persistedWrite) return false

            val supportsWriteFlag = runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(DocumentsContract.Document.COLUMN_FLAGS),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                        if (idx >= 0 && !cursor.isNull(idx)) {
                            val docFlags = cursor.getInt(idx)
                            (docFlags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) != 0
                        } else {
                            true
                        }
                    } else {
                        true
                    }
                } ?: true
            }.getOrDefault(true)
            return supportsWriteFlag
        }

        internal fun extractIncomingUris(intent: Intent?): List<Uri> {
            if (intent == null) return emptyList()
            val extracted = when (intent.action) {
                Intent.ACTION_VIEW -> {
                    listOfNotNull(intent.data).ifEmpty { extractClipDataUris(intent) }
                }
                Intent.ACTION_SEND -> {
                    val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    listOfNotNull(stream).ifEmpty { extractClipDataUris(intent) }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val streams = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    streams.orEmpty().filterNotNull().ifEmpty { extractClipDataUris(intent) }
                }
                else -> emptyList()
            }
            return extracted.distinct()
        }

        private fun extractClipDataUris(intent: Intent): List<Uri> {
            val clipData = intent.clipData ?: return emptyList()
            val uris = ArrayList<Uri>(clipData.itemCount)
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i)?.uri?.let { uris.add(it) }
            }
            return uris
        }
    }
}
