#!/usr/bin/env python3
"""Unit tests for scripts/check_code_guardrails.py."""

from __future__ import annotations

import pathlib
import sys
import tempfile
import tomllib
import unittest

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_code_guardrails as checker  # noqa: E402


VALID_MANIFEST = """\
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.CAMERA" />
    <uses-permission
        android:name="android.permission.INTERNET"
        tools:node="remove" />
    <uses-permission
        android:name="android.permission.ACCESS_NETWORK_STATE"
        tools:node="remove" />
</manifest>
"""


class KotlinGuardrailsTest(unittest.TestCase):
    def test_detects_all_kotlin_rules(self) -> None:
        source = """\
package com.mattar.app

fun bad(x: String?) {
    val len = x!!.length
    runBlocking {
        GlobalScope.launch {
            Thread.sleep(10)
        }
    }
    // TODO: clean up later
    /* FIXME: nested /* HACK */ */
    val marker = 1 // XXX
}
"""
        violations = checker.check_kotlin_source("Bad.kt", source)
        rules = [v.split("[", 1)[1].split("]", 1)[0] for v in violations]
        self.assertIn("kotlin-non-null-assertion", rules)
        self.assertIn("kotlin-run-blocking", rules)
        self.assertIn("kotlin-global-scope", rules)
        self.assertIn("kotlin-thread-sleep", rules)
        self.assertEqual(rules.count("todo-marker"), 4)
        self.assertTrue(any("Bad.kt:4: [kotlin-non-null-assertion]" in v for v in violations))
        self.assertTrue(any("Bad.kt:5: [kotlin-run-blocking]" in v for v in violations))
        self.assertTrue(any("Bad.kt:6: [kotlin-global-scope]" in v for v in violations))
        self.assertTrue(any("Bad.kt:7: [kotlin-thread-sleep]" in v for v in violations))
        self.assertTrue(any("Bad.kt:10: [todo-marker]" in v for v in violations))

    def test_ignores_comments_strings_triple_strings_and_chars(self) -> None:
        source = '''\
package com.mattar.app

// Do not use !! or runBlocking or GlobalScope or Thread.sleep here
/* Block comment with !! and runBlocking
   /* nested block comment with GlobalScope and Thread.sleep */
   still inside outer comment: !!
*/
fun clean(x: String?): String {
    val s1 = "escaped \\" !! runBlocking GlobalScope Thread.sleep TODO FIXME"
    val s2 = """
        triple-quoted string with !!
        runBlocking { GlobalScope.launch { Thread.sleep(1) } }
        TODO FIXME HACK XXX
    """
    val ch1 = '!'
    val ch2 = '\\''
    val notNull = x ?: ""
    val ok = !notNull.isEmpty()
    return "$s1$s2$ch1$ch2$ok"
}
'''
        violations = checker.check_kotlin_source("Clean.kt", source)
        self.assertEqual(violations, [])

    def test_detects_todo_in_code_and_multiline_thread_sleep(self) -> None:
        source = """\
package com.mattar.app

fun incomplete() {
    Thread
        .sleep(5)
    TODO("not done")
}
"""
        violations = checker.check_kotlin_source("Incomplete.kt", source)
        self.assertEqual(len(violations), 2)
        self.assertIn("[kotlin-thread-sleep]", violations[0])
        self.assertIn("[todo-marker]", violations[1])

    def test_detects_silent_throwable_catch_and_allows_narrow_or_commented(self) -> None:
        source = '''\
package com.mattar.app

// catch (_: Throwable) in comment should be ignored
fun bad() {
    val msg = "catch (_: Throwable) in string should be ignored"
    try {
        println(msg)
    } catch (_: Throwable) {
    }
}

fun good() {
    try {
        println("ok")
    } catch (e: IllegalStateException) {
        println(e.message)
    }
}
'''
        violations = checker.check_kotlin_source("CatchCheck.kt", source)
        self.assertEqual(len(violations), 1, violations)
        self.assertIn("CatchCheck.kt:8: [kotlin-silent-throwable-catch]", violations[0])

    def test_scans_kotlin_directory_recursively(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp) / "com/mattar"
            sub = root / "app/features"
            sub.mkdir(parents=True)
            (sub / "Good.kt").write_text("fun ok() = Unit\n", encoding="utf-8")
            (sub / "Bad.kt").write_text("fun bad(x: Int?) = x!!\n", encoding="utf-8")

            violations, count = checker.check_kotlin_files(root)
            self.assertEqual(count, 2)
            self.assertEqual(len(violations), 1)
            self.assertIn("[kotlin-non-null-assertion]", violations[0])


class RustGuardrailsTest(unittest.TestCase):
    def test_detects_all_rust_rules(self) -> None:
        source = """\
pub fn bad(opt: Option<i32>, res: Result<i32, ()>) -> i32 {
    let a = opt.unwrap();
    let b = res.expect("boom");
    // FIXME: remove this
    if a > b {
        todo!("later")
    } else {
        unimplemented!()
    }
}
"""
        violations = checker.check_rust_source("bad.rs", source)
        self.assertEqual(len(violations), 5)
        self.assertTrue(any("bad.rs:2: [rust-unwrap-expect]" in v for v in violations))
        self.assertTrue(any("bad.rs:3: [rust-unwrap-expect]" in v for v in violations))
        self.assertTrue(any("bad.rs:4: [todo-marker]" in v for v in violations))
        self.assertTrue(any("bad.rs:6: [rust-todo-unimplemented]" in v for v in violations))
        self.assertTrue(any("bad.rs:8: [rust-todo-unimplemented]" in v for v in violations))

    def test_ignores_comments_strings_raw_strings_lifetimes_and_unwrap_or(self) -> None:
        source = """\
// opt.unwrap() res.expect("nope") todo!() unimplemented!()
/* outer /* nested .unwrap() .expect("x") */ still comment todo!() */
pub fn clean<'a>(s: &'a str, opt: Option<&'a str>) -> &'a str {
    let _msg = "do not call .unwrap() or .expect(\\"x\\") or todo!() or TODO";
    let _raw = r#"
        raw string with .unwrap() and .expect("x") and unimplemented!()
        TODO FIXME HACK XXX
    "#;
    let _raw2 = br##"byte raw "# .unwrap() todo!() "##;
    let _ch = '"';
    let _esc = '\\'';
    let _a = opt.unwrap_or(s);
    let _b = opt.unwrap_or_else(|| s);
    let _c = opt.unwrap_or_default();
    let _d = _a;
    let _e = _b;
    let _f = _c;
    s
}
"""
        violations = checker.check_rust_source("clean.rs", source)
        self.assertEqual(violations, [])

    def test_skips_cfg_test_modules_and_items_but_checks_following_prod_code(self) -> None:
        source = """\
pub struct Reader {
    pub value: usize,
    #[cfg(test)]
    test_counter: usize,
}

impl Reader {
    #[cfg(test)]
    #[allow(dead_code)]
    pub(crate) fn test_only(&self) -> usize {
        // TODO: test helper comment should be ignored
        Some(self.value).unwrap()
    }

    pub fn prod_after_test_item(&self, opt: Option<usize>) -> usize {
        #[cfg(test)]
        let _ignored = opt.expect("allowed in cfg(test) statement");
        opt.unwrap_or(0)
    }
}

pub fn prod_violation_after_cfg_test(opt: Option<usize>) -> usize {
    opt.expect("must be caught")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allows_unwrap_and_todo_in_tests() {
        // FIXME: allowed inside cfg(test) mod
        let x = Some(1).unwrap();
        let y = Ok::<i32, ()>(x).expect("ok");
        assert_eq!(y, 1);
    }
}
"""
        violations = checker.check_rust_source("mixed.rs", source)
        self.assertEqual(len(violations), 1, violations)
        self.assertIn("mixed.rs:23: [rust-unwrap-expect]", violations[0])

    def test_excludes_tests_rs_and_tests_directories(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp) / "src"
            (root / "session").mkdir(parents=True)
            (root / "tests").mkdir(parents=True)
            (root / "session/mod.rs").write_text(
                "pub fn ok(x: Option<i32>) -> i32 { x.unwrap_or(0) }\n",
                encoding="utf-8",
            )
            (root / "session/tests.rs").write_text(
                "pub fn t() { Some(1).unwrap(); }\n",
                encoding="utf-8",
            )
            (root / "tests/helpers.rs").write_text(
                "pub fn h() { Some(1).expect(\"ok in tests/\"); }\n",
                encoding="utf-8",
            )

            violations, count = checker.check_rust_files((root,))
            self.assertEqual(count, 1)
            self.assertEqual(violations, [])


class AndroidManifestGuardrailsTest(unittest.TestCase):
    def test_accepts_valid_offline_manifest(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            manifest = pathlib.Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(VALID_MANIFEST, encoding="utf-8")
            violations, checks = checker.check_android_manifest(manifest)
            self.assertEqual(violations, [])
            self.assertEqual(checks, 2)

    def test_rejects_missing_remove_guards(self) -> None:
        manifest_xml = """\
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.CAMERA" />
</manifest>
"""
        with tempfile.TemporaryDirectory() as tmp:
            manifest = pathlib.Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(manifest_xml, encoding="utf-8")
            violations, _ = checker.check_android_manifest(manifest)
            self.assertEqual(len(violations), 2)
            self.assertTrue(any("INTERNET" in v for v in violations))
            self.assertTrue(any("ACCESS_NETWORK_STATE" in v for v in violations))

    def test_rejects_active_internet_or_network_state_permission(self) -> None:
        manifest_xml = """\
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission
        android:name="android.permission.ACCESS_NETWORK_STATE"
        tools:node="remove" />
</manifest>
"""
        with tempfile.TemporaryDirectory() as tmp:
            manifest = pathlib.Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(manifest_xml, encoding="utf-8")
            violations, _ = checker.check_android_manifest(manifest)
            self.assertEqual(len(violations), 2)
            self.assertTrue(
                any("[offline-privacy-manifest]" in v and "INTERNET" in v for v in violations)
            )

    def test_rejects_duplicate_active_and_remove_permission(self) -> None:
        manifest_xml = """\
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <uses-permission android:name="android.permission.INTERNET" tools:node="remove" />
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" tools:node="remove" />
</manifest>
"""
        with tempfile.TemporaryDirectory() as tmp:
            manifest = pathlib.Path(tmp) / "AndroidManifest.xml"
            manifest.write_text(manifest_xml, encoding="utf-8")
            violations, _ = checker.check_android_manifest(manifest)
            self.assertEqual(len(violations), 1)
            self.assertIn("INTERNET", violations[0])
            self.assertIn("tools:node=\"remove\"", violations[0])

    def test_rejects_malformed_xml(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            manifest = pathlib.Path(tmp) / "AndroidManifest.xml"
            manifest.write_text("<manifest><unclosed></manifest>", encoding="utf-8")
            violations, _ = checker.check_android_manifest(manifest)
            self.assertEqual(len(violations), 1)
            self.assertIn("Malformed XML", violations[0])


class KotlinUnitTestGuardrailsTest(unittest.TestCase):
    def test_detects_batch_filename_section_comments_silent_catch_and_thread_sleep(self) -> None:
        source = """\
package com.mattar.app

// Item 1: reliability check
// Task 42: follow-up regression
fun badTest() {
    try {
        Thread.sleep(25L)
    } catch (_: Throwable) {
    }
}
"""
        violations = checker.check_kotlin_test_source("app/src/test/java/com/mattar/app/Batch99RegressionTest.kt", source)
        rules = [v.split("[", 1)[1].split("]", 1)[0] for v in violations]
        self.assertIn("test-batch-filename", rules)
        self.assertEqual(rules.count("test-batch-section-comment"), 2)
        self.assertIn("test-thread-sleep", rules)
        self.assertIn("test-silent-throwable-catch", rules)

    def test_detects_embedded_batch_number_filename(self) -> None:
        violations = checker.check_kotlin_test_source(
            "app/src/test/java/com/mattar/app/AppViewModelBatch52ReliabilityTest.kt",
            "package com.mattar.app\nclass AppViewModelBatch52ReliabilityTest\n",
        )
        self.assertEqual(len(violations), 1, violations)
        self.assertIn("[test-batch-filename]", violations[0])

    def test_allows_domain_batch_filenames_prose_comments_and_exempt_thread_sleep(self) -> None:
        source = """\
package com.mattar.app

// Item 1 moves to inFlight while batch redaction runs
fun goodTest() {
    val msg = "// Item 1: string literal is ignored"
    // guardrail-allow: test-thread-sleep
    Thread.sleep(1L)
    Thread.sleep(1L) // guardrail-allow: test-thread-sleep
    try {
        println(msg)
    } catch (e: IllegalArgumentException) {
        println(e.message)
    }
}
"""
        for filename in (
            "DocumentStoreBatchAndSearchIndexTest.kt",
            "PadesSigningAndBatchRedactionTest.kt",
            "PdfDocumentSessionTileBatchTest.kt",
        ):
            violations = checker.check_kotlin_test_source(f"app/src/test/java/com/mattar/app/{filename}", source)
            self.assertEqual(violations, [], f"Unexpected violations for {filename}: {violations}")

    def test_scans_kotlin_test_directory_recursively(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp) / "test/java"
            sub = root / "com/mattar/app"
            sub.mkdir(parents=True)
            (sub / "CleanDomainTest.kt").write_text("fun ok() = Unit\n", encoding="utf-8")
            (sub / "Batch7SlopTest.kt").write_text("fun bad() { Thread.sleep(5) }\n", encoding="utf-8")

            violations, count = checker.check_kotlin_test_files(root)
            self.assertEqual(count, 2)
            self.assertEqual(len(violations), 2, violations)
            self.assertTrue(any("[test-batch-filename]" in v for v in violations))
            self.assertTrue(any("[test-thread-sleep]" in v for v in violations))


class LiveRepoSmokeTest(unittest.TestCase):
    def test_default_rust_roots_cover_all_workspace_crates_including_wasm(self) -> None:
        wasm_src = checker.REPO_ROOT / "rust/mattar-wasm/src"
        self.assertIn(wasm_src, checker.DEFAULT_RUST_ROOTS)

        cargo_toml_path = checker.REPO_ROOT / "rust/Cargo.toml"
        with cargo_toml_path.open("rb") as fh:
            manifest = tomllib.load(fh)
        members = manifest.get("workspace", {}).get("members", [])
        self.assertTrue(members, "Expected workspace.members in rust/Cargo.toml")
        expected_roots = tuple(checker.REPO_ROOT / "rust" / member / "src" for member in members)
        self.assertEqual(checker.DEFAULT_RUST_ROOTS, expected_roots)

    def test_repository_passes_all_guardrails(self) -> None:
        violations, kt_count, kt_test_count, rs_count, manifest_checks = checker.check_all()
        self.assertEqual(violations, [], "\n".join(violations))
        self.assertGreaterEqual(kt_count, 50)
        self.assertGreaterEqual(kt_test_count, 50)
        self.assertGreaterEqual(rs_count, 20)
        self.assertEqual(manifest_checks, 2)


if __name__ == "__main__":
    unittest.main()
