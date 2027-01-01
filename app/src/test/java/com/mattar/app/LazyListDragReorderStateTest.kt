package com.mattar.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mattar.app.designsystem.components.LazyListDragReorderState
import com.mattar.app.designsystem.components.dragReorderContainer
import com.mattar.app.designsystem.components.dragReorderItem
import com.mattar.app.designsystem.components.rememberLazyListDragReorderState
import com.mattar.app.designsystem.theme.MattarTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LazyListDragReorderStateTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun verticalList_dragStartSwapAndSettle_reordersItemsAndClearsState() {
        val items = mutableStateListOf("a", "b", "c")
        lateinit var state: LazyListDragReorderState<String>

        composeRule.setContent {
            MattarTheme {
                val listState = rememberLazyListState()
                state = rememberLazyListDragReorderState(
                    listState = listState,
                    itemKeys = { items.toList() },
                    onMove = { from, to ->
                        val moved = items.removeAt(from)
                        items.add(to, moved)
                    },
                    isVertical = true,
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .width(200.dp)
                        .height(300.dp)
                        .testTag("test_vertical_reorder")
                        .dragReorderContainer(state),
                ) {
                    itemsIndexed(items, key = { _, item -> item }) { _, item ->
                        Box(
                            modifier = Modifier
                                .size(width = 200.dp, height = 60.dp)
                                .dragReorderItem(this, state, key = item, dragScale = 1.02f),
                        ) {
                            Text(item)
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val firstItem = state.listState.layoutInfo.visibleItemsInfo.first()
        val secondItem = state.listState.layoutInfo.visibleItemsInfo[1]

        // Start drag inside item 0 ("a"), drag to item 1 ("b") to swap, then settle
        composeRule.runOnUiThread {
            state.onDragStart(Offset(x = 20f, y = firstItem.offset + firstItem.size / 2f))
            assertEquals("a", state.draggedKey)
            assertTrue(state.isDragging("a"))
            assertFalse(state.isDragging("b"))

            val deltaY = (secondItem.offset + secondItem.size / 2f) - (firstItem.offset + firstItem.size / 2f)
            assertTrue(state.onDragDelta(Offset(x = 0f, y = deltaY)))
            assertEquals(listOf("b", "a", "c"), items.toList())

            state.settleActiveDrag()
        }
        assertNull(state.draggedKey)
        composeRule.waitUntil(timeoutMillis = 3_000L) { state.settlingKey == null }
        assertNull(state.settlingKey)
    }

    @Test
    fun horizontalList_disabledState_ignoresDragStartAndSwaps() {
        val items = mutableStateListOf(1L, 2L, 3L)
        lateinit var state: LazyListDragReorderState<Long>

        composeRule.setContent {
            MattarTheme {
                val listState = rememberLazyListState()
                state = rememberLazyListDragReorderState(
                    listState = listState,
                    itemKeys = { items.map { it } },
                    onMove = { from, to ->
                        val moved = items.removeAt(from)
                        items.add(to, moved)
                    },
                    isVertical = false,
                    enabled = false,
                )
                LazyRow(
                    state = listState,
                    modifier = Modifier
                        .width(300.dp)
                        .height(100.dp)
                        .dragReorderContainer(state),
                ) {
                    itemsIndexed(items, key = { _, id -> id }) { _, id ->
                        Box(
                            modifier = Modifier
                                .size(width = 80.dp, height = 80.dp)
                                .dragReorderItem(this, state, key = id, dragScale = 1.04f),
                        ) {
                            Text("$id")
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val firstItem = state.listState.layoutInfo.visibleItemsInfo.first()
        composeRule.runOnIdle {
            state.onDragStart(Offset(x = firstItem.offset + firstItem.size / 2f, y = 20f))
        }
        assertNull(state.draggedKey)
        assertEquals(listOf(1L, 2L, 3L), items.toList())
    }
}
