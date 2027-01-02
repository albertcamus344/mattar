package com.mattar.app

import com.mattar.app.model.AppTab
import com.mattar.app.model.EditorMode
import com.mattar.app.navigation.editorRoute
import com.mattar.app.navigation.parseEditorMode
import com.mattar.app.navigation.route
import com.mattar.app.navigation.tabForRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationRouteTest {
    @Test
    fun appTabRoute_returnsCorrectRouteStrings() {
        assertEquals("home", AppTab.Home.route())
        assertEquals("create", AppTab.Create.route())
        assertEquals("files", AppTab.Files.route())
        assertEquals("tools", AppTab.Tools.route())
    }

    @Test
    fun tabForRoute_resolvesCorrectTab() {
        assertEquals(AppTab.Home, tabForRoute("home"))
        assertEquals(AppTab.Create, tabForRoute("create"))
        assertEquals(AppTab.Files, tabForRoute("files"))
        assertEquals(AppTab.Tools, tabForRoute("tools"))
    }

    @Test
    fun tabForRoute_defaultsToHome_forUnknownOrNullRoute() {
        assertEquals(AppTab.Home, tabForRoute(null))
        assertEquals(AppTab.Home, tabForRoute(""))
        assertEquals(AppTab.Home, tabForRoute("unknown_tab"))
        assertEquals(AppTab.Home, tabForRoute("editor/doc1/Edit"))
    }

    @Test
    fun editorRoute_generatesTypeSafeRoute() {
        val routeEdit = editorRoute("doc_123", EditorMode.Edit)
        assertEquals("editor/doc_123/Edit", routeEdit)

        val routeOrganize = editorRoute("doc_abc", EditorMode.Organize)
        assertEquals("editor/doc_abc/Organize", routeOrganize)

        val routeSign = editorRoute("doc_sign", EditorMode.Sign)
        assertEquals("editor/doc_sign/Sign", routeSign)

        val routeAnnotate = editorRoute("doc_ann", EditorMode.Annotate)
        assertEquals("editor/doc_ann/Annotate", routeAnnotate)

        val routeRead = editorRoute("doc_read", EditorMode.Read)
        assertEquals("editor/doc_read/Read", routeRead)
    }

    @Test
    fun editorRoute_defaultModeIsEdit() {
        assertEquals("editor/doc_999/Edit", editorRoute("doc_999"))
    }

    @Test
    fun editorRoute_parsesArgumentsCorrectly() {
        val route = editorRoute("doc_test", EditorMode.Organize)
        val parts = route.split("/")
        assertEquals(3, parts.size)
        assertEquals("editor", parts[0])
        assertEquals("doc_test", parts[1])
        assertEquals(EditorMode.Organize, parseEditorMode(parts[2]))
    }

    @Test
    fun parseEditorMode_resolvesValidModesAndFallsBackToEdit() {
        for (mode in EditorMode.entries) {
            assertEquals(mode, parseEditorMode(mode.name))
        }
        assertEquals(EditorMode.Edit, parseEditorMode(null))
        assertEquals(EditorMode.Edit, parseEditorMode(""))
        assertEquals(EditorMode.Edit, parseEditorMode("UnknownModeXYZ"))
    }

    @Test
    fun editorRoute_includesInitialPageOnlyWhenPositive() {
        assertEquals("editor/doc_1/Edit", editorRoute("doc_1", EditorMode.Edit, initialPage = 0))
        assertEquals("editor/doc_1/Read", editorRoute("doc_1", EditorMode.Read, initialPage = -1))
        assertEquals("editor/doc_1/Read?initialPage=4", editorRoute("doc_1", EditorMode.Read, initialPage = 4))
    }
}
