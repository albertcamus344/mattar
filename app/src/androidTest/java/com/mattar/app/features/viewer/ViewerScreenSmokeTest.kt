package com.mattar.app.features.viewer

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StrictMode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mattar.app.MainActivity
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ViewerScreenSmokeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun launchesMainActivityAndComposesViewerScreenForSamplePdf() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                instrumentation.uiAutomation.grantRuntimePermission(
                    targetContext.packageName,
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }
        }

        PDFBoxResourceLoader.init(targetContext)
        val externalCacheDir = requireNotNull(targetContext.externalCacheDir) {
            "External cache directory is unavailable"
        }.apply { mkdirs() }
        val sampleFile = File.createTempFile("mattar-viewer-smoke-", ".pdf", externalCacheDir)
        val previousVmPolicy = StrictMode.getVmPolicy()
        try {
            PDDocument().use { pdf ->
                val page = PDPage()
                pdf.addPage(page)
                PDPageContentStream(pdf, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(72f, 720f)
                    stream.showText("Viewer smoke paragraph")
                    stream.endText()
                }
                pdf.save(sampleFile)
            }

            val sampleUri = Uri.fromFile(sampleFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setClass(targetContext, MainActivity::class.java)
                setDataAndType(sampleUri, "application/pdf")
            }

            StrictMode.setVmPolicy(StrictMode.VmPolicy.LAX)
            ActivityScenario.launch<MainActivity>(intent).use {
                compose.waitUntil(timeoutMillis = 30_000) {
                    compose
                        .onAllNodesWithContentDescription("More document actions")
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                compose.onNodeWithContentDescription("More document actions").assertIsDisplayed()
                compose.onAllNodesWithContentDescription("Find in document").assertCountEquals(1)
                compose.onNodeWithText("Done").assertDoesNotExist()
                compose.onNodeWithText("Couldn't open this document").assertDoesNotExist()
            }
        } finally {
            StrictMode.setVmPolicy(previousVmPolicy)
            sampleFile.delete()
        }
    }
}
