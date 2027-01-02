#!/usr/bin/env python3
"""Unit tests for scripts/check_android_strings.py."""

from __future__ import annotations

import pathlib
import sys
import tempfile
import unittest

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_android_strings as guardrail  # noqa: E402


class CheckAndroidStringsTest(unittest.TestCase):
    def test_catches_single_line_and_multiline_and_conditional_compose_text(self) -> None:
        src = """
        package com.mattar.app.example
        import androidx.compose.material3.Text

        fun Demo(flag: Boolean, count: Int) {
            Text("Save document")
            Text(
                text = "Export PDF",
                maxLines = 1,
            )
            Text(if (flag) "Saving" else "Save")
            Text(
                text = if (count > 0) {
                    "Selected $count"
                } else {
                    "Pages"
                },
            )
        }
        """
        errors = guardrail.check_kotlin_source("Demo.kt", src)
        self.assertEqual(len(errors), 6, errors)
        self.assertTrue(any("Save document" in e for e in errors))
        self.assertTrue(any("Export PDF" in e for e in errors))
        self.assertTrue(any("Saving" in e for e in errors))
        self.assertTrue(any("Selected $count" in e for e in errors))
        self.assertTrue(any("Pages" in e for e in errors))

    def test_allows_string_resources_symbols_interpolations_and_helper_calls(self) -> None:
        src = """
        package com.mattar.app.example
        import androidx.compose.material3.Text
        import androidx.compose.ui.res.stringResource

        fun Demo(docName: String, page: Int) {
            Text(stringResource(R.string.common_save))
            Text(docName.removeSuffix(".pdf"))
            Text("$page")
            Text("•")
            Text("×")
            Text("${page + 1}")
        }
        """
        errors = guardrail.check_kotlin_source("Demo.kt", src)
        self.assertEqual(errors, [])

    def test_ignores_non_compose_text_constructors(self) -> None:
        src = """
        package com.mattar.app.model

        enum class Tool(val label: String) {
            Text("Text"),
        }
        """
        errors = guardrail.check_kotlin_source("EditorModels.kt", src)
        self.assertEqual(errors, [])

    def test_catches_inline_english_plural_branches(self) -> None:
        src = """
        package com.mattar.app.example

        fun label(count: Int): String {
            val s = if (count == 1) "" else "s"
            val p = if (count == 1) "1 page" else "$count pages"
            return "$s $p"
        }
        """
        errors = guardrail.check_kotlin_source("Plurals.kt", src)
        self.assertEqual(len(errors), 2, errors)

    def test_catches_paren_s_and_es_in_code_but_ignores_comments(self) -> None:
        src = """
        package com.mattar.app.example

        // Subtle dim scrim outside detected page(s)
        /* Also ignore match(es) inside block comments */
        fun bad(): Pair<String, String> {
            val a = "Selected 2 page(s)"
            val b = "Found 3 match(es)"
            return a to b
        }
        """
        errors = guardrail.check_kotlin_source("ParenS.kt", src)
        self.assertEqual(len(errors), 2, errors)

    def test_honors_inline_ignore_directive(self) -> None:
        src = """
        package com.mattar.app.example
        import androidx.compose.material3.Text

        fun Demo() {
            Text("Debug only") // string-guardrail-ignore
        }
        """
        errors = guardrail.check_kotlin_source("Ignored.kt", src)
        self.assertEqual(errors, [])

    def test_catches_hardcoded_content_description_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.material3.Icon
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.semantics.contentDescription
        import androidx.compose.ui.semantics.semantics

        fun Demo(expanded: Boolean, label: String) {
            Icon(imageVector = icon, contentDescription = "Close dialog")
            Icon(
                imageVector = icon,
                contentDescription = if (expanded) "Collapse menu" else "Expand menu",
            )
            Modifier.semantics { contentDescription = "Font size: $label" }
        }
        """
        errors = guardrail.check_kotlin_source("CdBad.kt", bad_src)
        self.assertEqual(len(errors), 4, errors)
        self.assertTrue(any("Close dialog" in e for e in errors))
        self.assertTrue(any("Collapse menu" in e for e in errors))
        self.assertTrue(any("Expand menu" in e for e in errors))
        self.assertTrue(any("Font size: $label" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.material3.Icon
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.res.stringResource
        import androidx.compose.ui.semantics.contentDescription
        import androidx.compose.ui.semantics.semantics

        fun Demo(expanded: Boolean) {
            Icon(imageVector = icon, contentDescription = null)
            Icon(imageVector = icon, contentDescription = stringResource(R.string.common_close))
            Icon(
                imageVector = icon,
                contentDescription = stringResource(
                    if (expanded) R.string.menu_collapse else R.string.menu_expand,
                ),
            )
            val cd = stringResource(R.string.font_size)
            Modifier.semantics { contentDescription = cd }
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("CdGood.kt", good_src), [])

    def test_catches_hardcoded_named_ui_params_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable

        @Composable
        fun Demo() {
            SheetHeader(
                title = "Export PDF",
                subtitle = "Choose a format",
            )
            SearchField(placeholder = "Search documents")
            EmptyState(actionLabel = "Scan document")
        }
        """
        errors = guardrail.check_kotlin_source("NamedBad.kt", bad_src)
        self.assertEqual(len(errors), 4, errors)
        self.assertTrue(any("title" in e and "Export PDF" in e for e in errors))
        self.assertTrue(any("subtitle" in e and "Choose a format" in e for e in errors))
        self.assertTrue(any("placeholder" in e and "Search documents" in e for e in errors))
        self.assertTrue(any("actionLabel" in e and "Scan document" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.stringResource

        @Composable
        fun Demo() {
            val title = stringResource(R.string.export_title)
            SheetHeader(
                title = title,
                subtitle = stringResource(R.string.export_subtitle),
            )
            SearchField(placeholder = stringResource(R.string.search_placeholder))
            EmptyState(actionLabel = stringResource(R.string.scan_document))
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("NamedGood.kt", good_src), [])

    def test_catches_hardcoded_show_snackbar_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.material3.SnackbarHostState

        suspend fun Demo(host: SnackbarHostState, page: Int) {
            host.showSnackbar("Couldn't load the selected images.")
            host.showSnackbar(
                message = "Page $page deleted",
                actionLabel = "Undo",
            )
        }
        """
        errors = guardrail.check_kotlin_source("SnackBad.kt", bad_src)
        self.assertEqual(len(errors), 3, errors)
        self.assertTrue(any("Couldn't load the selected images." in e for e in errors))
        self.assertTrue(any("Page $page deleted" in e for e in errors))
        self.assertTrue(any("Undo" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import android.content.Context
        import androidx.compose.material3.SnackbarHostState

        suspend fun Demo(context: Context, host: SnackbarHostState, page: Int) {
            host.showSnackbar(context.getString(R.string.scanner_load_failed))
            host.showSnackbar(
                message = context.getString(R.string.scanner_page_deleted, page),
                actionLabel = context.getString(R.string.common_undo),
            )
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("SnackGood.kt", good_src), [])

    def test_catches_hardcoded_notify_and_error_callbacks_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable

        @Composable
        fun Demo(vm: Any, ok: Boolean, onError: (String) -> Unit, latestOnError: (String) -> Unit) {
            vm.notify("Copied text")
            vm.notify(
                message = "Couldn't print PDF",
                actionLabel = "Retry",
                postSystemNotificationTitle = "Print failed",
            )
            notify(if (ok) "Saved changes" else "Save failed")
            onError("Couldn't save file to storage")
            latestOnError("Couldn't save files to selected folder")
        }
        """
        errors = guardrail.check_kotlin_source("NotifyBad.kt", bad_src)
        self.assertEqual(len(errors), 8, errors)
        self.assertTrue(any("notify" in e and "Copied text" in e for e in errors))
        self.assertTrue(any("notify" in e and "Couldn't print PDF" in e for e in errors))
        self.assertTrue(any("notify" in e and "Retry" in e for e in errors))
        self.assertTrue(any("notify" in e and "Print failed" in e for e in errors))
        self.assertTrue(any("notify" in e and "Saved changes" in e for e in errors))
        self.assertTrue(any("notify" in e and "Save failed" in e for e in errors))
        self.assertTrue(any("onError" in e and "Couldn't save file to storage" in e for e in errors))
        self.assertTrue(
            any("latestOnError" in e and "Couldn't save files to selected folder" in e for e in errors)
        )

        good_src = """
        package com.mattar.app.example
        import android.content.Context
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.stringResource

        fun notify(message: String = "Default declaration") {}

        @Composable
        fun Demo(
            context: Context,
            vm: Any,
            lock: Object,
            onError: (String) -> Unit,
            latestOnError: (String) -> Unit,
        ) {
            vm.notify(UiText.StringResource(R.string.viewer_copied_text))
            vm.notify(
                message = context.getString(R.string.viewer_print_prepare_failed),
                actionLabel = context.getString(R.string.common_retry),
            )
            onError(stringResource(R.string.file_sharing_save_file_failed))
            latestOnError(context.getString(R.string.file_sharing_save_folder_failed))
            lock.notify()
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("NotifyGood.kt", good_src), [])

    def test_catches_inline_stroke_plural_and_paren_s(self) -> None:
        src = """
        package com.mattar.app.example

        fun label(count: Int): Pair<String, String> {
            val a = if (count == 1) "1 stroke" else "$count strokes"
            val b = "Removed 2 stroke(s)"
            return a to b
        }
        """
        errors = guardrail.check_kotlin_source("StrokePlurals.kt", src)
        self.assertEqual(len(errors), 2, errors)

    def test_catches_hardcoded_accessibility_semantics_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.semantics.CustomAccessibilityAction
        import androidx.compose.ui.semantics.contentDescription
        import androidx.compose.ui.semantics.customActions
        import androidx.compose.ui.semantics.onClick
        import androidx.compose.ui.semantics.semantics
        import androidx.compose.ui.semantics.stateDescription

        fun Demo(expanded: Boolean, label: String) {
            Modifier.semantics {
                this.contentDescription = "Decrease $label"
                stateDescription = if (expanded) "Expanded" else "Collapsed"
                onClick(label = "Go to page") { true }
                customActions = listOf(
                    CustomAccessibilityAction(label = "Focus camera") { true },
                    CustomAccessibilityAction("Reset zoom") { true },
                )
            }
            Modifier.springClick(
                onClickLabel = if (expanded) "Switch to manual mode" else "Enable auto-scan",
                onClick = {},
            )
        }
        """
        errors = guardrail.check_kotlin_source("A11yBad.kt", bad_src)
        self.assertEqual(len(errors), 8, errors)
        self.assertTrue(any("contentDescription" in e and "Decrease $label" in e for e in errors))
        self.assertTrue(any("stateDescription" in e and "Expanded" in e for e in errors))
        self.assertTrue(any("stateDescription" in e and "Collapsed" in e for e in errors))
        self.assertTrue(any("onClick(label)" in e and "Go to page" in e for e in errors))
        self.assertTrue(any("CustomAccessibilityAction" in e and "Focus camera" in e for e in errors))
        self.assertTrue(any("CustomAccessibilityAction" in e and "Reset zoom" in e for e in errors))
        self.assertTrue(any("onClickLabel" in e and "Switch to manual mode" in e for e in errors))
        self.assertTrue(any("onClickLabel" in e and "Enable auto-scan" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.res.stringResource
        import androidx.compose.ui.semantics.CustomAccessibilityAction
        import androidx.compose.ui.semantics.contentDescription
        import androidx.compose.ui.semantics.customActions
        import androidx.compose.ui.semantics.onClick
        import androidx.compose.ui.semantics.semantics
        import androidx.compose.ui.semantics.stateDescription

        fun Demo(expanded: Boolean, label: String, onClick: (String) -> Unit) {
            val decreaseCd = stringResource(R.string.viewer_format_stepper_decrease_cd, label)
            val stateDesc = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
            val goToPage = stringResource(R.string.viewer_go_to_page_title)
            val focusCamera = stringResource(R.string.scanner_focus_camera)
            val clickLabel = stringResource(R.string.scanner_capture_page_cd)
            Modifier.semantics {
                this.contentDescription = decreaseCd
                stateDescription = stateDesc
                onClick(label = goToPage) { true }
                customActions = listOf(
                    CustomAccessibilityAction(label = focusCamera) { true },
                    CustomAccessibilityAction(goToPage) { true },
                )
            }
            Modifier.springClick(
                onClickLabel = clickLabel,
                onClick = { onClick("non_label_callback_id") },
            )
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("A11yGood.kt", good_src), [])

    def test_catches_hardcoded_ui_composable_labels_and_allows_animation_debug_labels(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable

        @Composable
        fun Demo(flag: Boolean, page: Int) {
            MattarFilterChip(selected = false, onClick = {}, label = "All pages")
            MattarDestructiveDialogButton(label = "Delete", onClick = {})
            MattarPrimaryDialogButton(label = if (flag) "Apply" else "Done", onClick = {})
            MattarSheetPrimaryButton(label = "Place custom stamp", onClick = {})
            PillActionItem(label = "Style", onClick = {})
            QuickCreateAction(label = "Scan", onClick = {})
            LabeledSpacingStepper(label = "Letter")
            FilterChip(selected = true, onClick = {}, label = "Current page ($page)")
        }
        """
        errors = guardrail.check_kotlin_source("UiLabelBad.kt", bad_src)
        self.assertEqual(len(errors), 9, errors)
        self.assertTrue(any("MattarFilterChip(label)" in e and "All pages" in e for e in errors))
        self.assertTrue(any("MattarDestructiveDialogButton(label)" in e and "Delete" in e for e in errors))
        self.assertTrue(any("MattarPrimaryDialogButton(label)" in e and "Apply" in e for e in errors))
        self.assertTrue(any("MattarPrimaryDialogButton(label)" in e and "Done" in e for e in errors))
        self.assertTrue(any("MattarSheetPrimaryButton(label)" in e and "Place custom stamp" in e for e in errors))
        self.assertTrue(any("PillActionItem(label)" in e and "Style" in e for e in errors))
        self.assertTrue(any("QuickCreateAction(label)" in e and "Scan" in e for e in errors))
        self.assertTrue(any("LabeledSpacingStepper(label)" in e and "Letter" in e for e in errors))
        self.assertTrue(any("FilterChip(label)" in e and "Current page ($page)" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.animation.AnimatedContent
        import androidx.compose.animation.Crossfade
        import androidx.compose.animation.core.animateColor
        import androidx.compose.animation.core.animateFloat
        import androidx.compose.animation.core.animateFloatAsState
        import androidx.compose.animation.core.rememberInfiniteTransition
        import androidx.compose.animation.core.updateTransition
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.stringResource

        @Composable
        fun Demo(flag: Boolean, page: Int) {
            val scale = animateFloatAsState(targetValue = 1f, label = "button_scale")
            val infinite = rememberInfiniteTransition(label = "pulse_transition")
            val alpha = infinite.animateFloat(initialValue = 0f, targetValue = 1f, label = "pulse_alpha")
            val transition = updateTransition(targetState = flag, label = "mode_transition")
            val color = transition.animateColor(label = "mode_color") { it }
            AnimatedContent(targetState = flag, label = "view_mode_transition") {}
            Crossfade(targetState = flag, label = "toolbar_crossfade") {}

            MattarFilterChip(selected = false, onClick = {}, label = stringResource(R.string.tools_pages_all))
            MattarFilterChip(selected = false, onClick = {}, label = "${page + 1}")
            MattarDestructiveDialogButton(label = stringResource(R.string.action_delete), onClick = {})
            PillActionItem(label = stringResource(R.string.viewer_action_style), onClick = {})
            QuickCreateAction(label = stringResource(R.string.create_quick_scan), onClick = {})
            LabeledSpacingStepper(label = stringResource(R.string.viewer_format_spacing_letter))
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("UiLabelGood.kt", good_src), [])

    def test_catches_hardcoded_pane_title_and_allows_resources_and_variables(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.semantics.paneTitle
        import androidx.compose.ui.semantics.semantics

        @Composable
        fun Demo(isSingle: Boolean, count: Int) {
            MattarModalBottomSheet(
                onDismissRequest = {},
                paneTitle = "View settings",
            ) {}
            MattarAlertDialog(
                onDismissRequest = {},
                paneTitle = if (isSingle) "Remove document" else "Remove $count documents",
            ) {}
            Modifier.semantics {
                paneTitle = "Search"
                this.paneTitle = "Document Properties"
            }
        }
        """
        errors = guardrail.check_kotlin_source("PaneTitleBad.kt", bad_src)
        self.assertEqual(len(errors), 5, errors)
        self.assertTrue(any("paneTitle" in e and "View settings" in e for e in errors))
        self.assertTrue(any("paneTitle" in e and "Remove document" in e for e in errors))
        self.assertTrue(any("paneTitle" in e and "Remove $count documents" in e for e in errors))
        self.assertTrue(any("paneTitle" in e and "Search" in e for e in errors))
        self.assertTrue(any("paneTitle" in e and "Document Properties" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.res.pluralStringResource
        import androidx.compose.ui.res.stringResource
        import androidx.compose.ui.semantics.paneTitle
        import androidx.compose.ui.semantics.semantics

        @Composable
        fun Demo(count: Int, sheetTitle: String) {
            val searchTitle = stringResource(R.string.open_search_cd)
            MattarModalBottomSheet(
                onDismissRequest = {},
                paneTitle = stringResource(R.string.viewer_view_settings_title),
            ) {}
            MattarAlertDialog(
                onDismissRequest = {},
                paneTitle = pluralStringResource(R.plurals.components_remove_documents_pane_title, count, count),
            ) {}
            Modifier.semantics {
                paneTitle = searchTitle
                this.paneTitle = sheetTitle
            }
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("PaneTitleGood.kt", good_src), [])

    def test_catches_hardcoded_connected_button_group_options_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable

        @Composable
        fun Demo(count: Int) {
            ConnectedButtonGroup(
                options = listOf("Portrait", "Landscape"),
                selectedIndex = 0,
                onSelect = {},
            )
            ConnectedButtonGroup(
                options = listOf("Contents ($count)", "Bookmarks ($count)"),
                selectedIndex = 0,
                onSelect = {},
            )
        }
        """
        errors = guardrail.check_kotlin_source("ConnectedBad.kt", bad_src)
        self.assertEqual(len(errors), 4, errors)
        self.assertTrue(any("ConnectedButtonGroup(options)" in e and "Portrait" in e for e in errors))
        self.assertTrue(any("ConnectedButtonGroup(options)" in e and "Landscape" in e for e in errors))
        self.assertTrue(any("ConnectedButtonGroup(options)" in e and "Contents ($count)" in e for e in errors))
        self.assertTrue(any("ConnectedButtonGroup(options)" in e and "Bookmarks ($count)" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.pluralStringResource
        import androidx.compose.ui.res.stringResource

        @Composable
        fun Demo(count: Int, dynamicOptions: List<String>) {
            ConnectedButtonGroup(
                options = listOf(
                    stringResource(R.string.create_orientation_portrait),
                    stringResource(R.string.create_orientation_landscape),
                ),
                selectedIndex = 0,
                onSelect = {},
            )
            ConnectedButtonGroup(
                options = listOf(
                    pluralStringResource(R.plurals.components_remove_documents_pane_title, count, count),
                ),
                selectedIndex = 0,
                onSelect = {},
            )
            ConnectedButtonGroup(
                options = dynamicOptions,
                selectedIndex = 0,
                onSelect = {},
            )
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("ConnectedGood.kt", good_src), [])

    def test_catches_hardcoded_with_busy_and_status_label_and_allows_resources(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.runtime.Composable

        suspend fun runJobs(count: Int, flag: Boolean) {
            withBusy("Importing PDF…") {}
            withBusy(status = "Merging $count PDFs…") {}
            withBusy(if (flag) "Creating PDF…" else "Extracting pages…") {}
            withBusyBlocking("Saving PDF…") {}
            withBusyBlocking(status = "Processing PDF…") {}
        }

        @Composable
        fun ProgressDemo(isExporting: Boolean) {
            ToolboxSheetProgressSection(statusLabel = "Compressing PDF…")
            ToolboxSheetProgressSection(
                statusLabel = if (isExporting) "Exporting text…" else "Converting…",
            )
        }
        """
        errors = guardrail.check_kotlin_source("BusyAndStatusBad.kt", bad_src)
        self.assertEqual(len(errors), 9, errors)
        self.assertTrue(any("withBusy" in e and "Importing PDF…" in e for e in errors))
        self.assertTrue(any("withBusy" in e and "Merging $count PDFs…" in e for e in errors))
        self.assertTrue(any("withBusy" in e and "Creating PDF…" in e for e in errors))
        self.assertTrue(any("withBusy" in e and "Extracting pages…" in e for e in errors))
        self.assertTrue(any("withBusyBlocking" in e and "Saving PDF…" in e for e in errors))
        self.assertTrue(any("withBusyBlocking" in e and "Processing PDF…" in e for e in errors))
        self.assertTrue(any("statusLabel" in e and "Compressing PDF…" in e for e in errors))
        self.assertTrue(any("statusLabel" in e and "Exporting text…" in e for e in errors))
        self.assertTrue(any("statusLabel" in e and "Converting…" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import android.content.Context
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.stringResource

        internal suspend fun <T> withBusy(status: String = "Default declaration", block: suspend () -> T): T = block()
        private inline fun <T> withBusyBlocking(status: String = "Default declaration", block: () -> T): T = block()

        // withBusy("Ignored in comment")
        /* statusLabel = "Ignored in block comment" */
        suspend fun runJobs(app: Context, count: Int) {
            withBusy(app.getString(R.string.vm_busy_importing_pdf)) {}
            withBusy(status = app.resources.getQuantityString(R.plurals.vm_busy_merging_pdfs, count, count)) {}
            withBusy("...") {}
            withBusyBlocking(app.getString(R.string.vm_busy_saving_pdf)) {}
            withBusyBlocking("Debug") {} // string-guardrail-ignore
        }

        @Composable
        fun ProgressDemo(label: String, pct: Int) {
            val statusLabel = stringResource(R.string.tools_compress_submitting)
            ToolboxSheetProgressSection(statusLabel = statusLabel)
            ToolboxSheetProgressSection(statusLabel = stringResource(R.string.tools_convert_submitting))
            ToolboxSheetProgressSection(statusLabel = "$pct%")
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("BusyAndStatusGood.kt", good_src), [])

    def test_catches_hardcoded_on_notify_close_cd_error_message_and_positional_icon(self) -> None:
        bad_src = """
        package com.mattar.app.example
        import androidx.compose.material3.Icon
        import androidx.compose.runtime.Composable

        @Composable
        fun Demo(onNotify: (String) -> Unit, icon: Any) {
            onNotify("Copied 12 characters to clipboard")
            MattarSheetHeader(
                title = title,
                onDismiss = {},
                closeContentDescription = "Close signatures",
            )
            Result(errorMessage = "Document has no pages.")
            Icon(icon, "Rotate selected pages clockwise")
            Icon(icon, if (true) "Undo" else "Redo")
        }
        """
        errors = guardrail.check_kotlin_source("NewRulesBad.kt", bad_src)
        self.assertEqual(len(errors), 6, errors)
        self.assertTrue(any("onNotify" in e and "Copied 12 characters" in e for e in errors))
        self.assertTrue(any("closeContentDescription" in e and "Close signatures" in e for e in errors))
        self.assertTrue(any("errorMessage" in e and "Document has no pages." in e for e in errors))
        self.assertTrue(any("Icon contentDescription" in e and "Rotate selected pages clockwise" in e for e in errors))
        self.assertTrue(any("Icon contentDescription" in e and "Undo" in e for e in errors))
        self.assertTrue(any("Icon contentDescription" in e and "Redo" in e for e in errors))

        good_src = """
        package com.mattar.app.example
        import android.content.Context
        import androidx.compose.material3.Icon
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.res.stringResource

        @Composable
        fun Demo(context: Context, onNotify: (String) -> Unit, icon: Any) {
            onNotify(context.resources.getQuantityString(R.plurals.tools_ocr_copied_characters, 12, 12))
            MattarSheetHeader(
                title = title,
                onDismiss = {},
                closeContentDescription = stringResource(R.string.viewer_close_signatures_cd),
            )
            Icon(icon, null)
            Icon(icon, stringResource(R.string.common_undo))
        }
        """
        self.assertEqual(guardrail.check_kotlin_source("NewRulesGood.kt", good_src), [])

    def test_strings_xml_validation(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            xml_path = pathlib.Path(tmp) / "strings.xml"
            xml_path.write_text(
                """<?xml version="1.0" encoding="utf-8"?>
                <resources xmlns:tools="http://schemas.android.com/tools">
                    <!-- Batch 99: Example comment -->
                    <!-- Viewer section (Phase 2) -->
                    <string name="dup">One</string>
                    <string name="dup">Two</string>
                    <string name="bad_fmt">%s of %d</string>
                    <string name="good_fmt">%1$s of %2$d</string>
                    <string name="filler_1">Couldn\\'t open right now.</string>
                    <string name="filler_2">Try again in a moment.</string>
                    <string name="filler_3">Failed. No changes were saved.</string>
                    <string name="filler_4">Failed. No changes were applied.</string>
                    <string name="bad_plural_ignore" tools:ignore="PluralsCandidate">%1$d pages</string>
                    <string name="scanner_page_deleted" tools:ignore="PluralsCandidate">Page %1$d deleted</string>
                </resources>
                """,
                encoding="utf-8",
            )
            errors = guardrail.check_strings_xml(xml_path)
            self.assertEqual(len(errors), 9, errors)
            self.assertTrue(any("Batch 99" in e for e in errors))
            self.assertTrue(any("Phase 2" in e for e in errors))
            self.assertTrue(any('Duplicate <string name="dup">' in e for e in errors))
            self.assertTrue(any('name="bad_fmt"' in e for e in errors))
            self.assertTrue(any('name="filler_1"' in e and "right now" in e for e in errors))
            self.assertTrue(any('name="filler_2"' in e and "in a moment" in e for e in errors))
            self.assertTrue(any('name="filler_3"' in e and "No changes were saved." in e for e in errors))
            self.assertTrue(any('name="filler_4"' in e and "No changes were applied." in e for e in errors))
            self.assertTrue(any('name="bad_plural_ignore"' in e and "PluralsCandidate" in e for e in errors))
            self.assertFalse(any('name="scanner_page_deleted"' in e for e in errors))


if __name__ == "__main__":
    unittest.main()
