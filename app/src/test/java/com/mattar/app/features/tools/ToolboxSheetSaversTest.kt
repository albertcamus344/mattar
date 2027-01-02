package com.mattar.app.features.tools

import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.SaverScope
import com.mattar.app.pdf.BatesPosition
import com.mattar.app.pipelines.CompressionLevel
import com.mattar.app.pipelines.PageSizePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ToolboxSheetSaversTest {
    private val saverScope = SaverScope { true }

    @Test
    fun cropRectMapSaver_roundTripsAllEntriesAndIgnoresMalformedRows() {
        val original = mapOf(
            0 to CropRectState(0.1f, 0.2f, 0.9f, 0.8f),
            3 to CropRectState(0.05f, 0.15f, 0.75f, 0.95f),
        )
        val saved = with(CropRectMapSaver) { saverScope.save(original) }
        assertNotNull(saved)
        val restored = CropRectMapSaver.restore(saved!!)
        assertEquals(original, restored)

        val malformed = arrayListOf("bad", "1|a|b|c|d", "2|0.1|0.2|0.8|0.9")
        val partialRestored = CropRectMapSaver.restore(malformed)
        assertEquals(mapOf(2 to CropRectState(0.1f, 0.2f, 0.8f, 0.9f)), partialRestored)
    }

    @Test
    fun intSnapshotStateListAndIntSetSavers_roundTripValues() {
        val list = mutableStateListOf(0, 2, 5)
        val savedList = with(IntSnapshotStateListSaver) { saverScope.save(list) }!!
        val restoredList = IntSnapshotStateListSaver.restore(savedList)!!
        assertEquals(listOf(0, 2, 5), restoredList.toList())

        val set = setOf(1, 4, 7)
        val savedSet = with(IntSetSaver) { saverScope.save(set) }!!
        val restoredSet = IntSetSaver.restore(savedSet)
        assertEquals(set, restoredSet)
    }

    @Test
    fun uriQueueAndMergeDocIdQueueSavers_preserveOrder() {
        val uris = mutableStateListOf(
            Uri.parse("content://media/external/images/1"),
            Uri.parse("content://media/external/images/2"),
        )
        val savedUris = with(UriQueueSaver) { saverScope.save(uris) }!!
        val restoredUris = UriQueueSaver.restore(savedUris)!!
        assertEquals(uris.toList(), restoredUris.toList())

        val docIds = mutableStateListOf("doc-b", "doc-a", "doc-c")
        val savedIds = with(MergeDocIdQueueSaver) { saverScope.save(docIds) }!!
        val restoredIds = MergeDocIdQueueSaver.restore(savedIds)!!
        assertEquals(listOf("doc-b", "doc-a", "doc-c"), restoredIds.toList())
    }

    @Test
    fun enumNameSaver_roundTripsKnownValuesAndFallsBackOnUnknown() {
        val compressionSaver = enumNameSaver(CompressionLevel.entries, CompressionLevel.BALANCED)
        val savedCompression = with(compressionSaver) { saverScope.save(CompressionLevel.STRONG) }!!
        assertEquals(CompressionLevel.STRONG, compressionSaver.restore(savedCompression))
        assertEquals(CompressionLevel.BALANCED, compressionSaver.restore("REMOVED_LEVEL"))

        val pageSizeSaver = enumNameSaver(PageSizePreset.entries, PageSizePreset.A4)
        val savedPreset = with(pageSizeSaver) { saverScope.save(PageSizePreset.LETTER) }!!
        assertEquals(PageSizePreset.LETTER, pageSizeSaver.restore(savedPreset))

        val batesSaver = enumNameSaver(BatesPosition.entries, BatesPosition.BottomRight)
        val savedBates = with(batesSaver) { saverScope.save(BatesPosition.TopCenter) }!!
        assertEquals(BatesPosition.TopCenter, batesSaver.restore(savedBates))
    }
}
