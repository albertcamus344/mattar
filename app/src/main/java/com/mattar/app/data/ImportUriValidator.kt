package com.mattar.app.data

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Validates external URIs before opening streams or file descriptors under the app's UID
 * to prevent arbitrary private-file read via exported intents (CWE-926 / CWE-552).
 */
object ImportUriValidator {
    private const val TAG = "ImportUriValidator"

    fun isAllowedExternalUri(context: Context, uri: Uri?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        return when (scheme) {
            "content" -> isAllowedContentUri(context, uri)
            "file" -> isAllowedFileUri(context, uri)
            else -> false
        }
    }

    private fun isAllowedContentUri(context: Context, uri: Uri): Boolean {
        return try {
            val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return false
            val encodedAuthority = uri.encodedAuthority.orEmpty()
            if (
                uri.userInfo != null ||
                uri.encodedUserInfo != null ||
                authority.contains('@') ||
                encodedAuthority.contains('@') ||
                encodedAuthority.contains("%40", ignoreCase = true)
            ) {
                return false
            }

            val ownPackage = context.packageName
            val ownAuthority = "$ownPackage.fileprovider"
            if (authority.equals(ownAuthority, ignoreCase = true)) {
                return false
            }

            val packageManager = context.packageManager
            val ownPackageInfo = getOwnPackageInfoWithProviders(packageManager, ownPackage)
            val ownDeclaredAuthorities = ownPackageInfo?.providers
                ?.asSequence()
                ?.mapNotNull { it.authority }
                ?.flatMap { it.split(';').asSequence() }
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptySequence()
            if (ownDeclaredAuthorities.any { it.equals(authority, ignoreCase = true) }) {
                return false
            }

            val providerInfo = packageManager.resolveContentProvider(authority, 0)
            if (providerInfo != null) {
                val providerPkg = providerInfo.packageName
                val providerUid = providerInfo.applicationInfo?.uid
                if (providerPkg.equals(ownPackage, ignoreCase = true) || providerUid == Process.myUid()) {
                    return false
                }
            }
            true
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to validate content URI", e) }
            false
        }
    }

    private fun getOwnPackageInfoWithProviders(
        packageManager: PackageManager,
        packageName: String,
    ): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, PackageManager.GET_PROVIDERS)
        }
    }

    private fun isAllowedFileUri(context: Context, uri: Uri): Boolean {
        val rawPath = uri.path
        if (rawPath.isNullOrBlank() || rawPath.contains('\u0000')) {
            return false
        }
        return try {
            val canonicalTarget = File(rawPath).canonicalFile.toPath()
            val privateRoots = buildPrivateRootPaths(context)
            privateRoots.none { privateRoot -> canonicalTarget.startsWith(privateRoot) }
        } catch (e: IOException) {
            // Fail closed on IOException / SecurityException / InvalidPathException
            runCatching { Log.w(TAG, "Failed to canonicalize file URI", e) }
            false
        } catch (e: SecurityException) {
            runCatching { Log.w(TAG, "SecurityException validating file URI", e) }
            false
        } catch (e: InvalidPathException) {
            runCatching { Log.w(TAG, "Invalid file URI path", e) }
            false
        }
    }

    private fun buildPrivateRootPaths(context: Context): List<Path> {
        val candidates = listOfNotNull(
            runCatching { context.dataDir }.getOrNull(),
            runCatching { context.filesDir }.getOrNull(),
            runCatching { context.filesDir?.parentFile }.getOrNull(),
            runCatching { context.cacheDir }.getOrNull(),
            runCatching { context.noBackupFilesDir }.getOrNull(),
        )
        return candidates.mapNotNull { dir ->
            runCatching { dir.canonicalFile.toPath() }.getOrNull()
        }.distinct()
    }
}
