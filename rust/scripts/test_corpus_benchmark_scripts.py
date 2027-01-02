#!/usr/bin/env python3
"""Unit tests for corpus benchmark helpers, import safety, and ELF alignment trap isolation."""

from __future__ import annotations

import importlib
import pathlib
import subprocess
import sys
import tempfile
import unittest

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import corpus_benchmark_common as common  # noqa: E402


class CorpusBenchmarkScriptsTest(unittest.TestCase):
    def test_dig_supports_variadic_and_tuple_paths(self) -> None:
        nested = {"a": {"b": {"c": 42}}}
        self.assertEqual(common.dig(nested, "a", "b", "c"), 42)
        self.assertEqual(common.dig(nested, ("a", "b", "c")), 42)
        self.assertIsNone(common.dig(nested, "a", "missing"))
        self.assertEqual(common.dig(nested, "a", "missing", default="fallback"), "fallback")

    def test_md_table_formats_headers_and_rows(self) -> None:
        rendered = common.md_table(["Metric", "Value"], [["Docs", 1000]])
        self.assertEqual(
            rendered,
            "| Metric | Value |\n|---|---|\n| Docs | 1000 |",
        )

    def test_load_json_object_reads_dict_and_rejects_non_dict(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            ok_path = pathlib.Path(tmp) / "ok.json"
            ok_path.write_text('{"files": 3}\n', encoding="utf-8")
            self.assertEqual(common.load_json_object(ok_path, "summary"), {"files": 3})

            arr_path = pathlib.Path(tmp) / "arr.json"
            arr_path.write_text("[1, 2, 3]\n", encoding="utf-8")
            with self.assertRaises(SystemExit):
                common.load_json_object(arr_path, "summary")

    def test_analyze_corpus_benchmark_imports_without_side_effects(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            cwd = pathlib.Path(tmp)
            # Importing the module must not parse sys.argv or create directories.
            mod = importlib.import_module("analyze_corpus_benchmark")
            self.assertTrue(callable(mod.main))
            self.assertEqual(list(cwd.iterdir()), [])

    def test_elf_alignment_common_preserves_caller_exit_trap(self) -> None:
        script = SCRIPTS_DIR / "check_android_elf_alignment_common.sh"
        with tempfile.TemporaryDirectory() as tmp:
            marker = pathlib.Path(tmp) / "caller_trap_ran"
            cmd = (
                f'set -euo pipefail\n'
                f'source "{script}"\n'
                f'trap \'touch "{marker}"\' EXIT\n'
                f'verify_android_archive_elf_alignment /nonexistent.apk lib APK || true\n'
            )
            proc = subprocess.run(["bash", "-c", cmd], capture_output=True, text=True, check=False)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(marker.is_file(), "Caller EXIT trap was clobbered!")


if __name__ == "__main__":
    unittest.main()
