# Architecture

Mattar splits document responsibilities between an Android Jetpack Compose application (`app/`) and a Rust workspace (`rust/`) exposed via UniFFI (Android/Apple) and WebAssembly.

## High-level layers

```text
Compose UI (features/, designsystem/, navigation/)
  -> AppViewModel / AppUiState
    -> Text editing & extraction: LivePdfGlyphSession -> RustPdfBridge -> UniFFI -> mattar-core
    -> Rendering:                 PdfDocumentSession / TiledPageRenderCache (PDFium primary, PDFBox fallback)
    -> Non-text operations:       PdfDocumentOperations, PdfBoxContentEngine, PdfBoxPageOps, PdfImageTransformOps, pipelines/
    -> Document scanning:         CameraX + LiteRT (DocAligner, UVDoc) + NativeScannerBridge -> mattar-core::scanner
    -> Local state & storage:     DocumentStore, DocumentSearchIndex, SignatureStore, UserPreferencesStore, CommandUndoRedoJournal
```

## Android application (`app/src/main/java/com/mattar/app/`)

| Package | Responsibilities |
| --- | --- |
| `navigation/` | `AppNavigation.kt` (bottom bar `< 600.dp`, rail `>= 600.dp`, routes for tabs, search, settings, scanner, and multi-document editor tabs), `ExternalShareImportSheet.kt` (`VIEW`/`SEND`/`SEND_MULTIPLE` PDF and image share-to-PDF imports). |
| `designsystem/` | `theme/` (Material 3 color schemes, dynamic color, typography, motion tokens, page themes) and `components/` (cards, chrome, pickers, `MattarSwitch.kt`, `FeedbackComponents.kt`, `NavigationChrome.kt`). |
| `features/` | `AppViewModel.kt`, `AppUiState.kt`, `FileSharing.kt`, `PlainLanguageErrorMapper.kt`, plus screen packages: `home/`, `library/`, `create/` (+ `scanner/`), `tools/`, `search/`, `settings/`, `viewer/`. |
| `features/viewer/` | `ViewerScreen.kt`, `PdfPageItem.kt`, `EditorSheets.kt`, `DocumentActionSheets.kt`, `EditorOverlays.kt`, `FloatingToolbarPrimitives.kt`, `InPlaceFormEditor.kt`, `IncrementalStrokeBuffer.kt`, `TextMarkupSelection.kt`, `DocumentSearchState.kt`, `ViewerErrorMapper.kt`, `editor/` (`ContentFormatBar.kt`, `LiveTextEditor.kt`, `SmartGuidesOverlay.kt`), `viewport/` (`ContentEditingCoordinator.kt`, `CoordinateTransform.kt`, `FastScrollScrubber.kt`, `GestureController.kt`, `InSessionTextHistory.kt`, `PageOverlayHostScope.kt`, `PdfViewportCanvas.kt`). |
| `pdf/` | `LivePdfGlyphSession.kt`, `scene/` (`RustPdfBridge.kt`, `DisplayListCodec.kt`, `SceneContract.kt`), `PdfDocumentSession.kt`, `TiledPageRenderCache.kt`, `PdfPageRasterizer.kt`, `PdfDocumentOperations.kt`, `PdfBoxContentEngine.kt`, `PdfBoxPageOps.kt`, `PdfImageTransformOps.kt`, `PdfBoxMemory.kt`, `PdfBoxRenderBounds.kt`, `PdfBoxRuntime.kt`, `PdfPasswordHelper.kt`, `PdfSigningSupport.kt`, `PdfPrintSupport.kt`, `PdfTrailerProbe.kt`, `EditorMetadataLoader.kt`, `GrayscaleJpegEncoder.kt`, `TextEditModels.kt`. |
| `pipelines/` | `CompressionPipeline.kt`, `FormatConverter.kt` (`docx`, `csv`, `txt`, `png`, `jpg`, permanent flattened PDF), `OcrPipeline.kt` (offline multi-script ML Kit: Latin, Chinese, Japanese, Korean, Devanagari). |
| `data/` | `DocumentStore.kt`, `DocumentSearchIndex.kt` (SQLite FTS4 + lowercase fallback), `ReadingPositionStore.kt`, `SignatureStore.kt`, `UserPreferencesStore.kt`, `AtomicFileReplace.kt`, `BoundedBitmapDecoder.kt`, `ImportUriValidator.kt`, `SafeFilePaths.kt`. |
| `document/` | `session/` (`CommandUndoRedoJournal.kt`, `EditCommand.kt`), `notifications/PdfNotificationHelper.kt`. |
| `model/` | Domain, geometry, annotation, page template, editor, and preference models. |

### Key Android engine boundaries

- **PDF text operations** go through `rust/mattar-core` via `RustPdfBridge.kt` and `LivePdfGlyphSession.kt`.
- **PDFium rendering** runs in `PdfDocumentSession.kt` (`io.legere:pdfiumandroid:1.0.35`) with PDFBox fallback and viewport-tiled caching in `TiledPageRenderCache.kt`.
- **Non-text PDF mutation** uses PDFBox-Android (`PdfDocumentOperations.kt`, `PdfBoxContentEngine.kt`, `PdfBoxPageOps.kt`, `PdfImageTransformOps.kt`): annotations, AcroForms, page tree operations, image transforms, watermarks/Bates numbering, password protection, redaction overlays/flattening, and detached CMS signing.

## Rust workspace (`rust/`)

| Crate | Purpose |
| --- | --- |
| `rust/mattar-core/` | Pure Rust PDF parser/decryptor/scene/compiler, text shaping/reflow/font subsetting, `MTRD` v2 display-list encoder, scanner image pipeline, and session API. |
| `rust/mattar-ffi-uniffi/` | UniFFI `0.28` bindings (`cdylib` + `staticlib`) producing `libmattar_ffi.so` for Android, staticlibs/XCFramework for Apple, and generated Kotlin/Swift bindings. |
| `rust/mattar-wasm/` | `wasm-bindgen` wrapper (`WasmPdfSession`) targeting `wasm32-unknown-unknown`. |

### `mattar-core` modules

| Path | Role |
| --- | --- |
| `src/pdf/cos.rs` | Bounded COS parser, xref/object-stream reader, stream decompression. |
| `src/pdf/decrypt.rs` | Empty-password Standard Security Handler decryption (V1/V2/V4/V5, R2–R6). |
| `src/pdf/color.rs` | PDF color space conversions. |
| `src/pdf/parser.rs` | Content-stream interpreter building `PageScene` trees with operator spans and graphics state. |
| `src/pdf/compiler.rs` | Incremental (`SaveMode::Incremental`) and full-rewrite (`SaveMode::FullOptimize`) compilation plus 1-page underlay/overlay preview generation. |
| `src/scene/mod.rs` | Scene graph types, hit-testing, text/vector nodes, edits, and redaction spans. |
| `src/text/` | `cmap.rs`, `encoding.rs`, `flow.rs`, `font.rs`, `list_marker.rs`, `sfnt_cache.rs`, `shaper.rs`, `std14.rs`, `subset_font.rs`, `type1.rs`. |
| `src/display_list.rs` | `MTRD` v2 binary display-list encoder. |
| `src/scanner/` | `clean.rs`, `detect.rs`, `dewarp.rs`, `filters.rs`, `geometry.rs`, `inpaint.rs`, `quad.rs`, `warp.rs`, and bounded background worker pool (up to 3 threads). |
| `src/session/` | Stateful `PdfSession` API (`mod.rs`) and unit tests (`tests.rs`). |

## Core data flows

### Opening and editing text

1. `DocumentStore` opens a local workspace copy (or creates a starter/blank/template PDF).
2. `PdfDocumentSession` renders page bitmaps via PDFium (falling back to PDFBox if needed), while `RustPdfBridge` lists text and vector nodes from `mattar-core`.
3. Entering in-place text edit calls `LivePdfGlyphSession`, which promotes the target node, requests 1-page underlay (and optional transparent overlay) preview PDFs from `build_layer_preview_pdfs` hiding the active text run with `3 Tr`, and decodes `MTRD` v2 glyph outline frames via `DisplayListCodec.kt`.
4. Paragraph edits reflow inside column bounds via `text/flow.rs` and report collisions before applying. Only BMP Latin, Greek, and Cyrillic text is editable; other scripts and supplementary Unicode stay read-only.
5. Commits update `CommandUndoRedoJournal` and write via `SaveMode::Incremental` or `SaveMode::FullOptimize` (redaction always upgrades to `FullOptimize`; small files or fallback cases may also rewrite).

### Document scanning

1. `CameraScannerSheet.kt` binds CameraX preview and capture (`features/create/scanner/`).
2. `LitertDocumentDetector.kt` runs `assets/models/docaligner_fastvit_t8.tflite` to propose page corners.
3. `LitertUvdocDewarper.kt` runs `assets/models/uvdoc_grid_fp16.tflite` when perspective/curl dewarping is enabled.
4. `NativeScannerBridge.kt` calls `mattar-core::scanner` for quad refinement, warping, finger/shadow cleanup, and filters (`Original`, `EnhancedColor`, `BwDocument`, `Grayscale`, `Whiteboard`, `WarmPaper`), using `ScanRenderQueue.kt` for background preview rendering.

### Storage, search, and saving

- `DocumentStore.kt` stores PDFs inside app files (including custom folders and a 30-day Trash) and writes metadata atomically via `AtomicFileReplace.kt`, coordinating across tasks with a canonical-path lock and generation counter (`MainActivity.onResume()` triggers refresh when changed).
- `DocumentSearchIndex.kt` indexes extracted document text in SQLite FTS4 with a lowercase substring fallback, keyed by `(docId, lastModified, sizeBytes)`.
- New editor-first documents (blank/template pages) open directly in the viewer and invoke Android's `CreateDocument` picker when saved, linking the returned URI for subsequent saves. Finished tool outputs and scans prompt for an output file or folder (`CreateDocument` / `OpenDocumentTree`) on creation.
- `autoSaveEnabled` defaults to `true` (2,000 ms debounce when enabled); crash recovery offers Restore or Discard on startup if unsaved edits exist.
