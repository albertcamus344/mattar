# Mattar

![Mattar feature graphic](docs/store/feature-graphic.png)

Mattar is an open-source Android PDF viewer, editor, and offline document scanner (`com.mattar.app`, `0.9.0-beta`) built with Kotlin, Jetpack Compose, and a Rust PDF/image-processing engine (`rust/mattar-core`). It targets Android 8.0+ (`minSdk 26`, `targetSdk 36`), ships 16 KB page-aligned native libraries (`arm64-v8a`, `armeabi-v7a`, `x86_64`), requests only `CAMERA` and `POST_NOTIFICATIONS`, and strips `INTERNET` and `ACCESS_NETWORK_STATE`.

Signed APK and AAB builds (with R8 mapping files, SHA-256 checksums, and build provenance attestations) are published on [GitHub Releases](https://github.com/albertcamus344/mattar/releases).

## Screenshots

<p align="center">
  <img src="docs/store/screenshot-01-read.png" width="31%" alt="" />
  <img src="docs/store/screenshot-02-scanner.png" width="31%" alt="" />
  <img src="docs/store/screenshot-03-scanner-guide.png" width="31%" alt="" />
</p>
<p align="center">
  <img src="docs/store/screenshot-04-tools.png" width="31%" alt="" />
  <img src="docs/store/screenshot-05-create.png" width="31%" alt="" />
  <img src="docs/store/screenshot-06-home.png" width="31%" alt="" />
</p>

## What it does

- **Read & search:** Multi-document tabs, continuous vertical or single-page horizontal viewing, Reflow mode, view-only margin trim, day/sepia/night page themes, zoom and pan with tiled rendering, bookmarks, outline navigation, printing, and full-text search across the library.
- **Edit text & page content:** Edit existing BMP Latin, Greek, and Cyrillic text directly inside PDFs with paragraph wrapping, alignment, font styling, color, and collision checks; add text blocks; select, move, resize, rotate, replace, or delete images; recolor, move, or delete vector shapes. Complex scripts (RTL/BiDi, CJK, Indic, supplementary Unicode) are kept read-only.
- **Annotate & mark up:** Highlights, underlines, strikeouts, freehand pen and highlighter strokes, FreeText annotations, rectangles, circles, arrows, lines, sticky notes, and stamps, with contextual styling (color, fill, opacity) and undo/redo.
- **Sign & fill forms:** Fill interactive AcroForm fields in place or via form sheets, place and move interactive drawn/typed signatures, initials, dates, text, and checkmark form marks, and cryptographically sign PDFs with a PKCS#12 certificate or a local self-signed certificate.
- **Create & scan:** Create blank or template pages (`Blank`, `Lined`, `Grid`, `Cornell`, `Dotted`, `Checklist`), convert shared or gallery photos to PDF, merge PDFs, or scan paper documents using CameraX, LiteRT page detection/dewarping models, and image filters.
- **Document tools & library:** Custom folders, 30-day Trash, Changelog dialog, organize pages (reorder, rotate, duplicate, extract, delete, insert), crop, merge, split, compress, convert (`docx`, `csv`, `txt`, `png`, `jpg`, permanent flattened PDF), offline multi-script OCR (`Scan text` via ML Kit: Latin, Chinese, Japanese, Korean, Devanagari), password-protect and unlock, redact patterns/regions, and add text/image watermarks, standard page numbers, or Bates numbering.
- **File saving & permissions:** New editor-first documents (blank/template pages) prompt the Android system save picker when you tap Save and link the chosen destination for future saves; tool outputs and scans prompt for an output file or folder when created. The app requests only `CAMERA` and `POST_NOTIFICATIONS` and strips `INTERNET` and `ACCESS_NETWORK_STATE`.

## Repository layout

```text
.
├── app/                   # Android app (com.mattar.app): Compose UI, PDFBox/PDFium, tests
├── assets/
│   ├── fonts/             # Bundled Inter, Liberation, Noto Sans, and DejaVu subset fonts
│   ├── models/            # LiteRT scanner models (DocAligner, UVDoc)
│   └── sample/            # CC0 sample scan for the Welcome guide
├── rust/
│   ├── mattar-core/       # PDF parser/compiler, scene, text layout/shaping, scanner pipeline
│   ├── mattar-ffi-uniffi/ # UniFFI mobile bindings (Android .so, Apple XCFramework)
│   ├── mattar-wasm/       # WebAssembly binding (WasmPdfSession)
│   └── scripts/           # Build, alignment, test, and benchmark scripts
├── scripts/               # CI & pre-commit guardrails (code safety, Android strings, workflow shell)
└── docs/                  # Project documentation
```

## Quick start

Prerequisites: JDK 21, Android SDK 36.1, Android NDK r26+, Rust `1.100.1` (`rust-toolchain.toml`), `cargo-ndk`, and Android Rust targets (`aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`).

```sh
# Build 16 KB page-aligned native libraries and UniFFI Kotlin bindings
bash rust/scripts/build_android.sh

# Build and install the debug APK
./gradlew :app:assembleDebug :app:installDebug

# Check Rust formatting, lint, and tests
cargo fmt --manifest-path rust/Cargo.toml --all -- --check
cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets --locked -- -D warnings
MATTAR_PDFIUM_LIB=/path/to/libpdfium.so MATTAR_VISUAL_ENFORCE=1 \
  bash rust/scripts/test_editing_engine.sh

# Check Kotlin formatting, unit tests, lint, and APK alignment
./gradlew :app:spotlessCheck :app:testDebugUnitTest :app:lintDebug
bash rust/scripts/check_android_apk_alignment.sh app/build/outputs/apk/debug/app-debug.apk
```

See [Build and testing](docs/build-and-testing.md) for WASM, Apple, release signing, and instrumentation test commands.

## Documentation

- [Architecture](docs/architecture.md) — Android and Rust module layout, rendering, editing, scanner, and storage flows.
- [Native APIs](docs/native-api.md) — UniFFI (`MattarDocumentHandle`, scanner functions), WebAssembly (`WasmPdfSession`), and the `MTRD` v2 display-list format.
- [Build and testing](docs/build-and-testing.md) — Build scripts, signing, alignment checks, test suites, CI/release workflows, and troubleshooting.
- [Security and privacy](docs/security.md) — Permissions, storage, parser bounds, Rust `unsafe` sites, encryption, signing, and redaction details.
- [User guide](docs/user-guide.md) — Tabs, viewer modes, tools, scanner controls, and settings.

## License

Apache License 2.0. See [LICENSE](LICENSE).
