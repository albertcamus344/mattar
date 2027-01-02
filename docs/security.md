# Security and Privacy

## Permissions and network access

`app/src/main/AndroidManifest.xml` declares only:

- `CAMERA` (`android.hardware.camera`, `required="false"`) — used for document scanning.
- `POST_NOTIFICATIONS` — used for export/background task completion notifications.

`INTERNET` and `ACCESS_NETWORK_STATE` are explicitly stripped from the merged manifest using `tools:node="remove"`. Offline multi-script OCR (ML Kit Latin, Chinese, Japanese, Korean, and Devanagari) and scanner models (`assets/models/*.tflite`) run on the device.

## Storage, backups, and file sharing

- `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `res/xml/data_extraction_rules.xml` exclude app files, databases, shared preferences, and external files from cloud backup and device transfer.
- `FileProvider` (`${applicationId}.fileprovider`, `exported="false"`, `grantUriPermissions="true"`) exposes only `files/documents/`, `cache/shared/`, `cache/exports/`, and `external-files/documents/`.
- New and exported files are written through Android's Storage Access Framework (`CreateDocument` / `OpenDocumentTree`).

## Input handling and resource limits

- **Android:**
  - `data/SafeFilePaths.kt` keeps writes within workspace directories.
  - `data/ImportUriValidator.kt` validates imported URIs before ingesting content.
  - `data/AtomicFileReplace.kt` writes to a temp file before atomic rename to avoid partial writes.
- **Rust (`rust/mattar-core`):**
  - Untrusted PDF input returns `PdfError` rather than panicking.
  - COS and stream parsing enforce explicit limits (`MAX_FLATE_OUTPUT_BYTES = 128 MiB`, `MAX_OBJ_STM_DECODED_BYTES = 16 MiB`, `MAX_OBJ_STM_ENTRIES = 65_536`, `MAX_PAGE_CONTENT_STREAMS = 1024`, `MAX_COS_DEPTH = 128`, `MAX_PAGE_TREE_DEPTH = 128`, `MAX_PAGE_TREE_NODES = 100_000`, `MAX_XREF_ENTRIES = 1_000_000`, `MAX_XREF_STREAM_BYTES = 16 MiB`, `MAX_GSTACK_DEPTH = 512`, `MAX_MCID_DEPTH = 512`, `MAX_OPERANDS = 4096`).
  - `unsafe` is confined to four audited areas: `rust/mattar-core/src/scene/mod.rs` (`from_utf8_unchecked`), `rust/mattar-core/src/scanner/warp.rs` (`build_uninit_rgba_vec` and warp buffers), `rust/mattar-core/src/scanner/mod.rs` (worker pool `Send` job wrapper), and `rust/mattar-ffi-uniffi/src/lib.rs` (`Mmap::map`).
  - Non-test Rust code under `rust/mattar-core/src/`, `rust/mattar-ffi-uniffi/src/`, and `rust/mattar-wasm/src/` contains 0 `.unwrap()`/`.expect()` calls, enforced in CI and pre-commit by `scripts/check_code_guardrails.py`.

## Encryption, signatures, and redaction

- **Password protection (`pdf/PdfPasswordHelper.kt`):** Uses PDFBox `StandardProtectionPolicy` with `preferAES256 = true`, falling back to AES-128 if AES-256 setup fails.
- **Empty-password decryption (`rust/mattar-core/src/pdf/decrypt.rs`):** Supports owner-restricted PDFs with an empty user password (Standard Security Handler V1/V2/V4/V5, R2–R6) in Rust.
- **Digital signatures (`pdf/PdfSigningSupport.kt`):** Creates detached CMS `SignedData` (`adbe.pkcs7.detached`) using BouncyCastle `1.78.1`, with either a user-supplied PKCS#12 (`.p12`/`.pfx`) keystore or a locally generated self-signed RSA-2048 X.509v3 certificate. DocMDP certification levels are not implemented. Visual signature stamps support drawn, typed, and initials images.
- **Redaction:** Removes matched content-stream tokens/spans and always upgrades saves to `SaveMode::FullOptimize` (full document rewrite) so redacted content is not left in earlier incremental revisions. Note that `SaveMode::Incremental` can also fall back to `FullOptimize` for small files or structural cases in `pdf/compiler.rs`.

## Lint and reporting

`app/lint.xml` marks `HardcodedDebugMode` as fatal and treats `StopShip`, `NewApi`, `MissingPermission`, `InlinedApi`, `ProtectedPermissions`, and accessibility checks as errors. `scripts/check_code_guardrails.py` additionally enforces offline manifest privacy guards and zero non-test Rust `.unwrap()`/`.expect()` calls. Report security issues at [github.com/albertcamus344/mattar/issues](https://github.com/albertcamus344/mattar/issues).
