#!/usr/bin/env python3
"""Unit tests for scripts/check_workflow_shell.py."""

from __future__ import annotations

import pathlib
import sys
import tempfile
import unittest

SCRIPTS_DIR = pathlib.Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_workflow_shell as checker  # noqa: E402


class CheckWorkflowShellTest(unittest.TestCase):
    def test_catches_indented_heredoc_delimiter(self) -> None:
        wf = """\
name: CI
jobs:
  bench:
    runs-on: ubuntu-latest
    steps:
      - name: Fetch corpus
        run: |
          set -euo pipefail
          if [ -n "$CORPUS_URL" ]; then
            python3 - <<'PY'
            print("hello")
            PY
          fi
"""
        steps = checker.extract_run_steps("ci.yml", wf)
        self.assertEqual(len(steps), 1)
        err = checker.check_run_step(steps[0])
        self.assertIsNotNone(err)
        self.assertIn("Fetch corpus", err)
        self.assertIn("here-document", err)

    def test_accepts_column_zero_heredoc_delimiter_inside_if_block(self) -> None:
        wf = """\
name: CI
jobs:
  bench:
    runs-on: ubuntu-latest
    steps:
      - name: Fetch corpus
        run: |
          set -euo pipefail
          if [ -n "$CORPUS_URL" ]; then
            python3 - <<'PY'
          print("hello")
          PY
          fi
"""
        steps = checker.extract_run_steps("ci.yml", wf)
        self.assertEqual(len(steps), 1)
        self.assertIsNone(checker.check_run_step(steps[0]))

    def test_handles_single_line_folded_and_gha_expressions(self) -> None:
        wf = """\
name: CI
jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - run: echo "single line ${{ github.ref_name }}"
      - name: Folded step
        run: >-
          echo "hello" &&
          echo "${{ matrix.api }}"
"""
        steps = checker.extract_run_steps("ci.yml", wf)
        self.assertEqual(len(steps), 2)
        for step in steps:
            self.assertIsNone(checker.check_run_step(step))

    def test_skips_non_posix_shells_and_checks_sh(self) -> None:
        wf = """\
name: CI
jobs:
  test:
    runs-on: windows-latest
    steps:
      - name: PowerShell step
        shell: pwsh
        run: |
          if ($true) { Write-Host "ok" }
      - name: Python step
        shell: python
        run: |
          def f():
              return 1
      - name: Bad sh step
        run: |
          if [ -n "$X" ]; then
            echo "missing fi"
        shell: sh
"""
        steps = checker.extract_run_steps("ci.yml", wf)
        self.assertEqual(len(steps), 3)
        self.assertIsNone(checker.check_run_step(steps[0]))
        self.assertIsNone(checker.check_run_step(steps[1]))
        err = checker.check_run_step(steps[2])
        self.assertIsNotNone(err)
        self.assertIn("Bad sh step", err)

    def test_ignores_run_text_inside_non_run_block_scalars(self) -> None:
        wf = """\
name: CI
jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - name: Upload
        uses: actions/upload-artifact@0000000000000000000000000000000000000000
        with:
          path: |
            run: if [ broken
      - name: Valid shell
        run: echo ok
"""
        steps = checker.extract_run_steps("ci.yml", wf)
        self.assertEqual(len(steps), 1)
        self.assertEqual(steps[0].step_name, "Valid shell")
        self.assertIsNone(checker.check_run_step(steps[0]))

    def test_discovers_workflows_and_composite_actions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            gh = pathlib.Path(tmp) / ".github"
            (gh / "workflows").mkdir(parents=True)
            (gh / "actions" / "my-action").mkdir(parents=True)
            (gh / "workflows" / "a.yml").write_text(
                "jobs:\n  j:\n    steps:\n      - run: echo ok\n",
                encoding="utf-8",
            )
            (gh / "actions" / "my-action" / "action.yml").write_text(
                "runs:\n  using: composite\n  steps:\n    - shell: bash\n      run: echo ok\n",
                encoding="utf-8",
            )
            errors, file_count, step_count = checker.check_workflow_files(gh)
            self.assertEqual(errors, [])
            self.assertEqual(file_count, 2)
            self.assertEqual(step_count, 2)

    def test_repo_workflows_and_actions_pass(self) -> None:
        errors, file_count, step_count = checker.check_workflow_files()
        self.assertEqual(errors, [], "\n".join(errors))
        self.assertGreaterEqual(file_count, 3)
        self.assertGreaterEqual(step_count, 20)


if __name__ == "__main__":
    unittest.main()
