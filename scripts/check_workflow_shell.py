#!/usr/bin/env python3
"""CI guardrail validating inline `run:` shell scripts in GitHub Actions YAML.

Extracts all step `run:` scripts from:
  - .github/workflows/*.yml
  - .github/workflows/*.yaml
  - .github/actions/*/action.yml
  - .github/actions/*/action.yaml

For steps using bash (the default on Linux/macOS runners) or sh, runs
`bash -n` / `sh -n` to catch syntax errors such as indented heredoc closing
delimiters, unclosed quotes, or malformed conditionals before CI runs them.
"""

from __future__ import annotations

from dataclasses import dataclass
import pathlib
import re
import subprocess
import sys

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_GITHUB_DIR = REPO_ROOT / ".github"

STEP_KEYS = frozenset(
    {
        "name",
        "id",
        "if",
        "uses",
        "run",
        "shell",
        "env",
        "with",
        "working-directory",
        "continue-on-error",
        "timeout-minutes",
    }
)

BLOCK_SCALAR_HEADER_RE = re.compile(
    r"^([|>])(?:([+-])([1-9])?|([1-9])([+-])?)?(?:\s+#.*)?$"
)
LIST_ITEM_KEY_RE = re.compile(r"^(\s*)(-\s+)([A-Za-z0-9_.-]+):\s*(.*)$")
MAPPING_KEY_RE = re.compile(r"^(\s*)([A-Za-z0-9_.-]+):\s*(.*)$")
GHA_EXPR_RE = re.compile(r"\$\{\{.*?\}\}", re.DOTALL)


@dataclass(frozen=True)
class WorkflowRunStep:
    file_path: str
    line_no: int
    step_name: str
    shell: str | None
    script: str


def _unquote_yaml_scalar(value: str, *, strip_comment: bool) -> str:
    raw = value.strip()
    if not raw:
        return ""
    if len(raw) >= 2 and raw[0] == "'" and raw[-1] == "'":
        return raw[1:-1].replace("''", "'")
    if len(raw) >= 2 and raw[0] == '"' and raw[-1] == '"':
        inner = raw[1:-1]
        return (
            inner.replace('\\"', '"')
            .replace("\\n", "\n")
            .replace("\\t", "\t")
            .replace("\\\\", "\\")
        )
    if strip_comment:
        # Strip inline YAML comment preceded by whitespace.
        raw = re.sub(r"\s+#.*$", "", raw).strip()
    return raw


def _consume_block_scalar(
    lines: list[str],
    start_idx: int,
    parent_indent: int,
    header_match: re.Match[str],
) -> tuple[str, int]:
    """Consume a YAML block scalar starting at lines[start_idx] (the line after the header).

    Returns (decoded_text, next_line_index).
    """
    style = header_match.group(1)  # '|' or '>'
    explicit_indent_str = header_match.group(3) or header_match.group(4)
    explicit_indent = int(explicit_indent_str) if explicit_indent_str else None

    n = len(lines)
    i = start_idx

    if explicit_indent is not None:
        block_indent = parent_indent + explicit_indent
    else:
        # Find the first non-empty line to infer indentation.
        scan = i
        block_indent = None
        while scan < n:
            stripped = lines[scan].lstrip(" ")
            if stripped != "":
                leading = len(lines[scan]) - len(stripped)
                if leading <= parent_indent:
                    return "", start_idx
                block_indent = leading
                break
            scan += 1
        if block_indent is None:
            return "", n

    collected: list[str] = []
    while i < n:
        line = lines[i]
        if line.strip(" ") == "":
            collected.append("")
            i += 1
            continue
        leading = len(line) - len(line.lstrip(" "))
        if leading < block_indent:
            break
        collected.append(line[block_indent:])
        i += 1

    # Trim trailing empty lines introduced by spacing before the next YAML key.
    while collected and collected[-1] == "":
        collected.pop()

    if style == "|":
        text = "\n".join(collected)
        if text:
            text += "\n"
        return text, i

    # Folded scalar ('>'): join consecutive non-empty, unindented lines with spaces.
    folded_parts: list[str] = []
    idx = 0
    total = len(collected)
    while idx < total:
        cur = collected[idx]
        if cur == "":
            folded_parts.append("\n")
            idx += 1
            continue
        if cur.startswith(" "):
            folded_parts.append(cur + "\n")
            idx += 1
            continue
        paragraph = [cur]
        idx += 1
        while idx < total and collected[idx] != "" and not collected[idx].startswith(" "):
            paragraph.append(collected[idx])
            idx += 1
        folded_parts.append(" ".join(paragraph) + "\n")
    return "".join(folded_parts), i


def extract_run_steps(rel_path: str, yaml_text: str) -> list[WorkflowRunStep]:
    """Extract all step `run:` blocks from a GitHub Actions workflow or composite action."""
    lines = yaml_text.splitlines()
    n = len(lines)
    steps: list[WorkflowRunStep] = []

    active_step: dict[str, object] | None = None
    step_dash_indent: int | None = None
    step_map_indent: int | None = None

    def flush_step() -> None:
        nonlocal active_step, step_dash_indent, step_map_indent
        if active_step is not None and active_step.get("run") is not None:
            steps.append(
                WorkflowRunStep(
                    file_path=rel_path,
                    line_no=int(active_step["run_line"]),
                    step_name=str(active_step.get("name") or "(unnamed step)"),
                    shell=active_step.get("shell"),  # type: ignore[arg-type]
                    script=str(active_step["run"]),
                )
            )
        active_step = None
        step_dash_indent = None
        step_map_indent = None

    i = 0
    while i < n:
        line = lines[i]
        stripped = line.lstrip(" ")
        if not stripped or stripped.startswith("#"):
            i += 1
            continue

        indent = len(line) - len(stripped)

        if active_step is not None and step_dash_indent is not None:
            if indent <= step_dash_indent:
                flush_step()

        list_match = LIST_ITEM_KEY_RE.match(line)
        if list_match:
            lead, dash_part, key, rest = list_match.groups()
            dash_indent = len(lead)
            map_indent = dash_indent + len(dash_part)
            header = BLOCK_SCALAR_HEADER_RE.match(rest.strip())

            if key in STEP_KEYS:
                flush_step()
                active_step = {"name": None, "shell": None, "run": None, "run_line": None}
                step_dash_indent = dash_indent
                step_map_indent = map_indent

                if header:
                    block_text, next_i = _consume_block_scalar(lines, i + 1, dash_indent, header)
                    if key == "run":
                        active_step["run"] = block_text
                        active_step["run_line"] = i + 1
                    elif key == "name":
                        active_step["name"] = block_text.strip()
                    elif key == "shell":
                        active_step["shell"] = block_text.strip()
                    i = next_i
                    continue
                else:
                    if key == "run":
                        active_step["run"] = _unquote_yaml_scalar(rest, strip_comment=False)
                        active_step["run_line"] = i + 1
                    elif key == "name":
                        active_step["name"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    elif key == "shell":
                        active_step["shell"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    i += 1
                    continue
            elif header:
                _, next_i = _consume_block_scalar(lines, i + 1, dash_indent, header)
                i = next_i
                continue
            i += 1
            continue

        map_match = MAPPING_KEY_RE.match(line)
        if map_match:
            lead, key, rest = map_match.groups()
            key_indent = len(lead)
            header = BLOCK_SCALAR_HEADER_RE.match(rest.strip())

            if active_step is not None and step_map_indent is not None and key_indent == step_map_indent:
                if header:
                    block_text, next_i = _consume_block_scalar(lines, i + 1, key_indent, header)
                    if key == "run":
                        active_step["run"] = block_text
                        active_step["run_line"] = i + 1
                    elif key == "name":
                        active_step["name"] = block_text.strip()
                    elif key == "shell":
                        active_step["shell"] = block_text.strip()
                    i = next_i
                    continue
                else:
                    if key == "run":
                        active_step["run"] = _unquote_yaml_scalar(rest, strip_comment=False)
                        active_step["run_line"] = i + 1
                    elif key == "name":
                        active_step["name"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    elif key == "shell":
                        active_step["shell"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    i += 1
                    continue
            elif header:
                _, next_i = _consume_block_scalar(lines, i + 1, key_indent, header)
                i = next_i
                continue

        i += 1

    flush_step()
    return steps


def _resolve_shell_command(shell: str | None) -> list[str] | None:
    """Return syntax-check command for supported POSIX/bash shells, or None to skip."""
    if shell is None or not shell.strip():
        return ["bash", "-n"]
    token = shell.strip().split()[0].lower()
    if token == "bash":
        return ["bash", "-n"]
    if token == "sh":
        return ["sh", "-n"]
    return None


def _sanitize_gha_expressions(script: str) -> str:
    """Replace GitHub Actions `${{ ... }}` expressions with a bash-safe placeholder."""

    def _replace(match: re.Match[str]) -> str:
        newlines = "\n" * match.group(0).count("\n")
        return "__GHA_EXPR__" + newlines

    return GHA_EXPR_RE.sub(_replace, script)


def check_run_step(step: WorkflowRunStep) -> str | None:
    """Syntax-check a single WorkflowRunStep. Returns an error message or None."""
    cmd = _resolve_shell_command(step.shell)
    if cmd is None:
        return None
    sanitized = _sanitize_gha_expressions(step.script)
    proc = subprocess.run(
        cmd,
        input=sanitized,
        text=True,
        capture_output=True,
        check=False,
    )
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout).strip()
        return (
            f"{step.file_path}:{step.line_no}: Step '{step.step_name}' failed "
            f"`{' '.join(cmd)}`:\n{detail}"
        )
    return None


def discover_workflow_files(github_dir: pathlib.Path = DEFAULT_GITHUB_DIR) -> list[pathlib.Path]:
    """Find all GitHub Actions workflow and composite action YAML files."""
    files: list[pathlib.Path] = []
    workflows_dir = github_dir / "workflows"
    if workflows_dir.is_dir():
        files.extend(sorted(workflows_dir.glob("*.yml")))
        files.extend(sorted(workflows_dir.glob("*.yaml")))
    actions_dir = github_dir / "actions"
    if actions_dir.is_dir():
        files.extend(sorted(actions_dir.glob("*/action.yml")))
        files.extend(sorted(actions_dir.glob("*/action.yaml")))
    return files


def check_workflow_files(
    github_dir: pathlib.Path = DEFAULT_GITHUB_DIR,
) -> tuple[list[str], int, int]:
    """Check all workflow and composite action files under github_dir.

    Returns (errors, file_count, checked_step_count).
    """
    files = discover_workflow_files(github_dir)
    if not files:
        return [f"{github_dir}: No workflow or composite action YAML files found"], 0, 0

    errors: list[str] = []
    checked_steps = 0
    for path in files:
        try:
            rel_path = str(path.relative_to(REPO_ROOT))
        except ValueError:
            rel_path = str(path)
        text = path.read_text(encoding="utf-8")
        for step in extract_run_steps(rel_path, text):
            if _resolve_shell_command(step.shell) is None:
                continue
            checked_steps += 1
            err = check_run_step(step)
            if err is not None:
                errors.append(err)

    return errors, len(files), checked_steps


def main() -> int:
    errors, file_count, step_count = check_workflow_files()
    if errors:
        print("GitHub Actions inline shell syntax check failed:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    print(
        f"GitHub Actions inline shell syntax check passed "
        f"({step_count} run steps across {file_count} workflow/action files)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
