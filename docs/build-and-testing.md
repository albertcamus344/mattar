# Build and Testing

## Prerequisites

- **JDK 21** for Gradle (`gradle/gradle-daemon-jvm.properties`; Kotlin/Java compile target is Java 17).
- **Android SDK 36.1** (`compileSdk 36` minor `1`, `minSdk 26`, `targetSdk 36`).
- **Android NDK r26+** (`ANDROID_NDK_HOME` or auto-detected under `$ANDROID_HOME/ndk/`).
- **Rust `1.100.1`** (pinned in `rust-toolchain.toml` with `clippy` and `rustfmt`).
- **`cargo-ndk`** and Android targets:
  ```sh
  rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
  cargo install cargo-ndk
  ```
- Optional: `wasm-pack` for WebAssembly; macOS with Xcode command-line tools for Apple XCFramework packaging.

Dependencies are declared directly in `build.gradle.kts` and `app/build.gradle.kts` (there is no `gradle/libs.versions.toml`).

## Building

### Android native libraries and UniFFI bindings

```sh
bash rust/scripts/build_android.sh
```

This builds `libmattar_ffi.so` for `arm64-v8a`, `armeabi-v7a`, and `x86_64` with `-C link-arg=-Wl,-z,max-page-size=16384`, builds the host debug `libmattar_ffi` library, and runs `uniffi-bindgen` to generate Kotlin sources in `app/src/main/java/uniffi/`. Both `app/src/main/jniLibs/*.so` and `app/src/main/java/uniffi/` are git-ignored.

### Android APK / AAB

```sh
./gradlew :app:assembleDebug
./gradlew :app:installDebug
```

Release builds enable R8 (`isMinifyEnabled = true`, `isShrinkResources = true`). ProGuard rules in `app/proguard-rules.pro` keep `com.tom_roush.**`, `io.legere.pdfiumandroid.**`, `uniffi.mattar_ffi.**`, and `com.sun.jna.**`. Release signing activates only when all four environment variables are set:

- `MATTAR_RELEASE_STORE_FILE`
- `MATTAR_RELEASE_STORE_PASSWORD`
- `MATTAR_RELEASE_KEY_ALIAS`
- `MATTAR_RELEASE_KEY_PASSWORD`

```sh
./gradlew :app:assembleRelease :app:bundleRelease
```

### 16 KB page-size alignment checks

```sh
bash rust/scripts/check_android_apk_alignment.sh app/build/outputs/apk/debug/app-debug.apk
bash rust/scripts/check_android_aab_alignment.sh app/build/outputs/bundle/release/app-release.aab
```

Both scripts verify ELF `LOAD` alignment (`>= 16384`) for `arm64-v8a/*.so`, `x86_64/*.so`, and `armeabi-v7a/libmattar_ffi.so`; the APK check also runs `zipalign -c -P 16 4`.

### WebAssembly and Apple

```sh
bash rust/scripts/build_wasm.sh                 # outputs rust/pkg/web
bash rust/scripts/build_apple_xcframework.sh    # macOS only; outputs rust/dist/MattarCore.xcframework
```

## Testing and linting

### Rust

```sh
cargo fmt --manifest-path rust/Cargo.toml --all -- --check
cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets --locked -- -D warnings
cargo check --manifest-path rust/Cargo.toml -p mattar-wasm --target wasm32-unknown-unknown
MATTAR_PDFIUM_LIB=/path/to/libpdfium.so MATTAR_VISUAL_ENFORCE=1 \
  bash rust/scripts/test_editing_engine.sh
```

`rust/scripts/test_editing_engine.sh` runs workspace tests and then executes each test case in `rust/mattar-core/tests/pdfium_visual_rendering.rs` in its own process. Set `MATTAR_SAVE_DIFFS=1` to write PNG diffs and `rust/target/visual-diffs/visual_report.md`.

### Android

```sh
./gradlew :app:spotlessCheck          # or :app:spotlessApply
./gradlew :app:testDebugUnitTest      # JUnit 4 + Robolectric
./gradlew :app:lintDebug              # abortOnError = true, warningsAsErrors = true
./gradlew :app:connectedDebugAndroidTest
```

To require native Rust tests in Robolectric (failing rather than skipping if `libmattar_ffi.so` cannot load):

```sh
cargo build --manifest-path rust/Cargo.toml -p mattar-ffi-uniffi
MATTAR_REQUIRE_NATIVE_E2E=1 ./gradlew :app:testDebugUnitTest
```

`app/build.gradle.kts` sets `forkEvery = 24` and passes `java.library.path` / `jna.library.path` to `${CARGO_TARGET_DIR:-rust/target}/debug` when `MATTAR_REQUIRE_NATIVE_E2E=1`.

### Environment variables

| Variable | Consumer | Purpose |
| --- | --- | --- |
| `MATTAR_PDFIUM_LIB` | Rust visual tests & `corpus_bench` | Path to `libpdfium.so`. |
| `MATTAR_VISUAL_ENFORCE` | `pdfium_visual_rendering.rs` | When `1`, fail instead of skipping if PDFium is missing. |
| `MATTAR_SAVE_DIFFS` | `pdfium_visual_rendering.rs` | When `1`, emit PNG diffs and `visual_report.md`. |
| `MATTAR_BENCH_MAX_PAGES` | `corpus_bench.rs` / `run_corpus_benchmark.py` | Optional per-document page cap. |
| `MATTAR_DUMP_CORPUS_SCENE` | `flow_scaling.rs` | Optional scene dump path for debugging. |
| `MATTAR_REQUIRE_NATIVE_E2E` | `app/build.gradle.kts` & native JVM tests | When `1`, fail if host `libmattar_ffi.so` is unavailable. |
| `CARGO_TARGET_DIR` | `app/build.gradle.kts` | Overrides `rust/target` when locating host `libmattar_ffi.so`. |

### Python & Shell Scripts

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -W error -m py_compile scripts/*.py rust/scripts/*.py
python3 -m unittest discover -s rust/scripts -p "test_*.py" -v
python3 -m unittest discover -s scripts -p "test_*.py" -v
python3 scripts/check_android_strings.py
python3 scripts/check_code_guardrails.py
python3 scripts/check_workflow_shell.py
bash -n .githooks/pre-commit rust/scripts/*.sh
shellcheck --severity=warning .githooks/pre-commit rust/scripts/*.sh
```

### Corpus benchmark scripts

`rust/scripts/run_corpus_benchmark.py`, `compare_corpus_benchmark.py`, `corpus_benchmark_common.py`, and `analyze_corpus_benchmark.py` run `rust/mattar-core/examples/corpus_bench.rs` in isolated subprocesses over a local PDF directory (private PDFs belong in ignored `corpus-local/`).

## Pre-commit hook

Enable `.githooks/pre-commit` with:

```sh
./gradlew installGitHooks
```

The hook blocks staged keystores, `local.properties`, `jniLibs/*.so`, and `uniffi/*`, runs `:app:spotlessCheck` on staged `.kt` files and `cargo fmt --all -- --check` on staged `rust/**/*.rs` files, and runs `scripts/check_android_strings.py` (when app Kotlin, `strings.xml`, or the checker is staged), `scripts/check_code_guardrails.py` (when Kotlin production sources, `rust/mattar-core/src/*.rs`, `rust/mattar-ffi-uniffi/src/*.rs`, `rust/mattar-wasm/src/*.rs`, `AndroidManifest.xml`, or the checker is staged), `python3 -W error -m py_compile` (with a temporary `PYTHONPYCACHEPREFIX`) plus `unittest` suites under `scripts/` and/or `rust/scripts/` (when `scripts/*.py` or `rust/scripts/*.py` are staged), `scripts/check_workflow_shell.py` (when `.github/workflows/*.yml|yaml`, `.github/actions/*/action.yml|yaml`, or the checker is staged), and `bash -n` plus optional `shellcheck --severity=warning` (when `.githooks/pre-commit` or `rust/scripts/*.sh` are staged; warns to stderr if `shellcheck` is not installed locally).

## CI and release workflows

- **CI (`.github/workflows/mattar-ci.yml`)** runs on pushes/PRs to `main`/`master`, weekly cron (`0 6 * * 1`), `workflow_dispatch`, and as a reusable workflow (`workflow_call`) invoked by `mattar-release.yml` (tag pushes run CI once through the release gate rather than duplicating runs):
  1. `rust-lint` (verifies pinned 40-char Action SHAs across `.github/workflows/` and `.github/actions/`, enforces `fallback: none` on `taiki-e/install-action` steps, verifies `distributionSha256Sum` in `gradle/wrapper/gradle-wrapper.properties`, `cargo fmt --check`, `cargo clippy --locked -- -D warnings`).
  2. `kotlin-format-check` (`gradle/actions/setup-gradle`, `:app:spotlessCheck`).
  3. `scripts-check` (runs `python3 -W error -m py_compile` on `scripts/*.py` and `rust/scripts/*.py`, Python `unittest` suites under `rust/scripts/` and `scripts/`, `scripts/check_android_strings.py`, `scripts/check_code_guardrails.py`, `scripts/check_workflow_shell.py`, `bash -n`, and `shellcheck --severity=warning` on `.githooks/pre-commit` and `rust/scripts/*.sh`).
  4. `rust-visual-rendering` (targeted Clippy, pinned `pdfium-linux-x64.tgz` `chromium/7543`, `test_editing_engine.sh`, publishes `visual_report.md` and `benchmark_trend.json`).
  5. `corpus-benchmark` (runs `run_corpus_benchmark.py` on cached 1,000-PDF corpus on `schedule` and direct `workflow_dispatch`, excluded on `workflow_call`; verifies tarball SHA-256 and archive members; compares correctness counts and perf/RSS/size against baseline).
  6. `wasm-compile-check` (`build_wasm.sh` with `-- --locked` and verifies outputs in `rust/pkg/web`).
  7. `android-native-and-debug-apks` (producer job: `gradle/actions/setup-gradle`, `build_android.sh` preserving `cache-shared-key: android-ndk-and-unit-tests`, `:app:assembleDebug :app:assembleDebugAndroidTest`, debug APK 16 KB alignment check, uploads `android-debug-apks` and `android-native-outputs`).
  8. `android-editor-tests` (parallel downstream of `android-native-and-debug-apks`: emulator instrumentation on API 26 4 KB and API 35 16 KB page-size targets, checks `p95_ms typing_to_bitmap=` in logcat).
  9. `android-unit-tests-and-lint` (parallel downstream of `android-native-and-debug-apks`: restores `android-native-outputs`, runs `:app:testDebugUnitTest` with `MATTAR_REQUIRE_NATIVE_E2E=1` and `:app:lintDebug` with `--continue`, uploads unit test and lint reports on `always()`).
  10. `android-release-verify` (parallel downstream of `android-native-and-debug-apks`: restores `android-native-outputs`, runs `:app:assembleRelease :app:bundleRelease`, verifies 16 KB alignment for both `app-release-unsigned.apk` and `app-release.aab`).
  11. `apple-xcframework-check` (`cargo check` for 5 Apple targets and Swift binding generation).
  12. `apple-xcframework-package` (`macos-15`, runs on `schedule` or whenever `inputs.run-apple-xcframework-package == true` — defaults to `true` on `workflow_dispatch` and `false` on `workflow_call`, enabled by `mattar-release.yml` on `v*` tag pushes).
- **Release (`.github/workflows/mattar-release.yml`)** runs on `v*` tags or `workflow_dispatch`:
  1. `validate-release-tag` verifies that `github.ref_name` matches `v${versionName}` in `app/build.gradle.kts` on tag pushes (skipped on `workflow_dispatch`) and validates required release signing secrets on both `push` and `workflow_dispatch` before CI runs.
  2. `verify-ci` calls `./.github/workflows/mattar-ci.yml` so every release must pass the full CI verification suite before signing secrets are decoded; `workflow_dispatch` dry-runs skip both `corpus-benchmark` and `apple-xcframework-package` (while `v*` tag pushes run `apple-xcframework-package` and skip `corpus-benchmark`).
  3. `build-and-verify-release` (gated on `validate-release-tag` and `verify-ci`) uses `gradle/actions/setup-gradle` (`cache-read-only: true`), shares the warm CI Android Rust cache, builds native libs, builds signed APK/AAB, and verifies 16 KB alignment, `apksigner verify`, and `jarsigner -verify`.
  4. `publish-github-release` (on `v*` tag pushes only) publishes GitHub Release assets with `SHA256SUMS.txt` and SLSA build provenance attestations.

## Conventions

- Keep Spotless formatting, `allWarningsAsErrors = true`, and strict `app/lint.xml` clean.
- Place new tests under matching packages in `rust/mattar-core/tests/` or `app/src/test/java/com/mattar/app/` (`*Test.kt`).
- Keep local/private benchmark PDFs in ignored `corpus-local/`.
- Use imperative commit prefixes (`feat:`, `fix:`, `chore:`, `docs:`).

## Troubleshooting

- **Missing `libmattar_ffi.so` or `uniffi.mattar_ffi` symbols:** Run `bash rust/scripts/build_android.sh` (verify `ANDROID_NDK_HOME` points to NDK r26+ and `cargo-ndk` is installed).
- **`cargo build` fails from repo root:** Pass `--manifest-path rust/Cargo.toml` (e.g., `cargo build --manifest-path rust/Cargo.toml -p mattar-ffi-uniffi`).
- **Visual rendering tests skip locally:** Set `MATTAR_PDFIUM_LIB=/path/to/libpdfium.so`; add `MATTAR_VISUAL_ENFORCE=1` to fail instead of skipping.
- **Uneditable text in Edit mode:** Editing supports BMP Latin, Greek, and Cyrillic only; RTL/BiDi, CJK, Indic, and supplementary Unicode characters (`> U+FFFF`) stay read-only.
- **Save blocked by collision check:** Narrow the edited text or adjust box width, or use Save As / keep unapplied edits until resolved.
- **16 KB alignment script fails:** Confirm `RUSTFLAGS` keeps `-C link-arg=-Wl,-z,max-page-size=16384` and rebuild via `bash rust/scripts/build_android.sh`.
