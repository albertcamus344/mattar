# Repository Guidelines

Mattar is an Android PDF viewer and editor (`com.mattar.app`) built with Kotlin, Jetpack Compose, and a Rust library (`rust/mattar-core`).

## Module Layout

- **Rust workspace (`rust/`):**
  - `rust/mattar-core/`: PDF COS parsing and decryption (`pdf/`), scene representation (`scene/mod.rs`), paragraph/column layout, shaping, font subsetting (`text/`), binary display list (`display_list.rs`), scanner image processing (`scanner/`), and edit session API (`session/`).
  - `rust/mattar-ffi-uniffi/`: UniFFI bridge (`mattar_ffi`) exposing `MattarDocumentHandle` and scanner functions for Android and Apple.
  - `rust/mattar-wasm/`: WebAssembly wrapper (`WasmPdfSession`).
  - `rust/scripts/`: `build_android.sh`, `build_wasm.sh`, `build_apple_xcframework.sh`, `check_android_apk_alignment.sh`, `check_android_aab_alignment.sh`, `test_editing_engine.sh`, and Python corpus benchmark scripts.
- **Android app (`app/src/main/java/com/mattar/app/`):**
  - `navigation/`: `AppNavigation.kt`, `ExternalShareImportSheet.kt`.
  - `designsystem/`: `theme/` and `components/` (`MattarSwitch.kt`, `FeedbackComponents.kt`, `NavigationChrome.kt`, etc.).
  - `features/`: `AppViewModel.kt`, `AppUiState.kt`, `FileSharing.kt`, `PlainLanguageErrorMapper.kt`, `home/`, `library/`, `create/` (+ `scanner/` with `ScanRenderQueue.kt`), `tools/`, `search/`, `settings/`, `viewer/` (`DocumentActionSheets.kt`, `EditorSheets.kt`, `ViewerScreen.kt`, `editor/`, `viewport/`).
  - `pdf/`: `scene/` (`RustPdfBridge.kt`, `DisplayListCodec.kt`, `SceneContract.kt`), `LivePdfGlyphSession.kt`, `PdfDocumentSession.kt`, `TiledPageRenderCache.kt`, `PdfDocumentOperations.kt`, `PdfImageTransformOps.kt`, `PdfBoxContentEngine.kt`, `PdfBoxPageOps.kt`, `PdfPasswordHelper.kt`, `PdfSigningSupport.kt`, `PdfPrintSupport.kt`, `PdfTrailerProbe.kt`.
  - `data/`, `document/`, `pipelines/`, `model/`: `DocumentStore`, `DocumentSearchIndex`, `ReadingPositionStore`, `SignatureStore`, `UserPreferencesStore`, `CommandUndoRedoJournal`, `PdfNotificationHelper`, `CompressionPipeline`, `FormatConverter`, `OcrPipeline`, and domain models.
- **Repository scripts (`scripts/`):** `check_android_strings.py`, `test_check_android_strings.py`, `check_code_guardrails.py`, `test_check_code_guardrails.py`, `check_workflow_shell.py`, and `test_check_workflow_shell.py`.
- **Assets:** `assets/fonts/`, `assets/models/`, `assets/sample/`.

## Build, Test, and Lint Commands

- **Git hooks:** `./gradlew installGitHooks` (or `git config core.hooksPath .githooks`).
- **Native Rust libraries & UniFFI Kotlin bindings:** `bash rust/scripts/build_android.sh` (set `ANDROID_NDK_HOME` if not auto-detected).
- **Rust checks:**
  - `cargo fmt --manifest-path rust/Cargo.toml --all -- --check`
  - `cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets --locked -- -D warnings`
  - `MATTAR_PDFIUM_LIB=/path/to/libpdfium.so MATTAR_VISUAL_ENFORCE=1 bash rust/scripts/test_editing_engine.sh`
  - `cargo check --manifest-path rust/Cargo.toml -p mattar-wasm --target wasm32-unknown-unknown`
- **Android checks:**
  - `./gradlew :app:spotlessCheck` / `./gradlew :app:spotlessApply`
  - `./gradlew :app:testDebugUnitTest`
  - `MATTAR_REQUIRE_NATIVE_E2E=1 ./gradlew :app:testDebugUnitTest` (requires host `rust/target/debug/libmattar_ffi.so`)
  - `./gradlew :app:lintDebug` (`abortOnError = true`, `warningsAsErrors = true`)
  - `./gradlew :app:assembleDebug` / `./gradlew :app:connectedDebugAndroidTest`
- **Script checks:**
  - `PYTHONDONTWRITEBYTECODE=1 python3 -W error -m py_compile scripts/*.py rust/scripts/*.py`
  - `python3 -m unittest discover -s rust/scripts -p "test_*.py" -v`
  - `python3 -m unittest discover -s scripts -p "test_*.py" -v`
  - `python3 scripts/check_android_strings.py`
  - `python3 scripts/check_code_guardrails.py`
  - `python3 scripts/check_workflow_shell.py`
  - `bash -n .githooks/pre-commit rust/scripts/*.sh`
  - `shellcheck --severity=warning .githooks/pre-commit rust/scripts/*.sh`
- **16 KB alignment checks:**
  - `bash rust/scripts/check_android_apk_alignment.sh app/build/outputs/apk/debug/app-debug.apk`
  - `bash rust/scripts/check_android_aab_alignment.sh app/build/outputs/bundle/release/app-release.aab`
- **Toolchain:** Rust `1.100.1` (`rust-toolchain.toml` pins `clippy` and `rustfmt`), JDK 21 (Java 17 compile target), Android SDK 36.1 (`targetSdk 36`, `minSdk 26`), NDK r26+, `cargo-ndk`. Install the pinned toolchain explicitly (`rustup toolchain install 1.100.1 --no-self-update`) before adding cross-compilation targets via `rustup target add`:
  - Android: `rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`
  - WebAssembly: `rustup target add wasm32-unknown-unknown`
  - Apple: `rustup target add aarch64-apple-ios aarch64-apple-ios-sim x86_64-apple-ios aarch64-apple-darwin x86_64-apple-darwin`

## Conventions

- **Text engine boundary:** Route PDF text extraction, hit-testing, live glyph layout, reflow, insertion, and text saves through `rust/mattar-core` (`RustPdfBridge.kt`, `LivePdfGlyphSession.kt`). Keep PDFBox in non-text utilities (`PdfDocumentOperations.kt`, `PdfBoxContentEngine.kt`, `PdfBoxPageOps.kt`, `PdfImageTransformOps.kt`).
- **Kotlin style:** Spotless (`ktlint` + root `.editorconfig`), Kotlin `allWarningsAsErrors = true`, strict Android Lint (`app/lint.xml`), 4-space indentation, reuse `designsystem/theme/` tokens.
- **Rust safety:** Keep `unsafe` confined to audited sites (`scene/mod.rs`, `scanner/mod.rs`, `scanner/warp.rs`, and `Mmap::map` in `mattar-ffi-uniffi/src/lib.rs`). Return `PdfError` for untrusted PDF input and preserve parser/decompression bounds.
- **Android native packaging:** Preserve `-C link-arg=-Wl,-z,max-page-size=16384` in `RUSTFLAGS` for NDK builds and keep `uniffi.mattar_ffi.**` / `com.sun.jna.**` rules in `app/proguard-rules.pro`.
- **Naming & tests:** Place tests alongside matching packages in `rust/mattar-core/tests/` or `app/src/test/java/com/mattar/app/` (`*Test.kt`) using neutral domain names. Avoid committing signing keys, `local.properties`, generated `jniLibs/*.so`, generated `uniffi/` sources, or debug screenshots; keep local test PDFs in ignored `corpus-local/`.
- **Commits:** Use concise imperative prefixes (`feat:`, `fix:`, `chore:`, `docs:`).
