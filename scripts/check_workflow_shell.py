#!/usr/bin/env python3
"""CI guardrail validating GitHub Actions workflows and composite actions.

Checks all files matching:
  - .github/workflows/*.yml
  - .github/workflows/*.yaml
  - .github/actions/*/action.yml
  - .github/actions/*/action.yaml

Validations:
  1. All third-party `uses:` references (steps and reusable workflow jobs) are
     pinned to a full 40-character lowercase hexadecimal commit SHA.
  2. Any `taiki-e/install-action` step explicitly sets `fallback: none` under `with:`.
  3. All inline `run:` scripts using bash (default) or sh pass `bash -n` / `sh -n`.

Uses PyYAML (`yaml.compose`) for exact AST parsing and 1-based line numbers when
installed, falling back to a lightweight parser when PyYAML is unavailable.
"""

from __future__ import annotations

from dataclasses import dataclass
import pathlib
import re
import subprocess
import sys

try:
    import yaml  # type: ignore[import-untyped]
except ImportError:  # pragma: no cover - exercised when PyYAML is absent
    yaml = None

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_GITHUB_DIR = REPO_ROOT / ".github"

SHA_PINNED_USES_RE = re.compile(r"^[^@\s]+@[0-9a-f]{40}$")
GHA_EXPR_RE = re.compile(r"\$\{\{.*?\}\}", re.DOTALL)

# Fallback parser patterns (used only if PyYAML is not installed).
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


@dataclass(frozen=True)
class WorkflowRunStep:
    file_path: str
    line_no: int
    step_name: str
    shell: str | None
    script: str


@dataclass(frozen=True)
class WorkflowUsesEntry:
    file_path: str
    line_no: int
    uses: str
    fallback: str | None = None
    is_step: bool = True


# ---------------------------------------------------------------------------
# PyYAML AST extraction (primary path)
# ---------------------------------------------------------------------------


def _mapping_entries(node: object) -> dict[str, object]:
    if yaml is None or not isinstance(node, yaml.MappingNode):
        return {}
    result: dict[str, object] = {}
    for key_node, val_node in node.value:
        if isinstance(key_node, yaml.ScalarNode):
            result[str(key_node.value)] = val_node
    return result


def _scalar_value(node: object | None) -> str | None:
    if yaml is None or not isinstance(node, yaml.ScalarNode):
        return None
    return str(node.value)


def _extract_with_pyyaml(
    rel_path: str, yaml_text: str
) -> tuple[list[WorkflowRunStep], list[WorkflowUsesEntry]]:
    root = yaml.compose(yaml_text)
    if root is None or not isinstance(root, yaml.MappingNode):
        return [], []

    run_steps: list[WorkflowRunStep] = []
    uses_entries: list[WorkflowUsesEntry] = []

    def inspect_steps(steps_node: object | None) -> None:
        if not isinstance(steps_node, yaml.SequenceNode):
            return
        for item in steps_node.value:
            if not isinstance(item, yaml.MappingNode):
                continue
            fields = _mapping_entries(item)
            uses_node = fields.get("uses")
            if isinstance(uses_node, yaml.ScalarNode):
                uses_val = str(uses_node.value).strip()
                with_fields = _mapping_entries(fields.get("with"))
                fallback_val = _scalar_value(with_fields.get("fallback"))
                uses_entries.append(
                    WorkflowUsesEntry(
                        file_path=rel_path,
                        line_no=uses_node.start_mark.line + 1,
                        uses=uses_val,
                        fallback=fallback_val.strip() if fallback_val is not None else None,
                        is_step=True,
                    )
                )

            run_node = fields.get("run")
            if isinstance(run_node, yaml.ScalarNode):
                step_name = _scalar_value(fields.get("name")) or "(unnamed step)"
                shell_val = _scalar_value(fields.get("shell"))
                run_steps.append(
                    WorkflowRunStep(
                        file_path=rel_path,
                        line_no=run_node.start_mark.line + 1,
                        step_name=step_name.strip() or "(unnamed step)",
                        shell=shell_val.strip() if shell_val is not None else None,
                        script=str(run_node.value),
                    )
                )

    top = _mapping_entries(root)

    # Workflow jobs
    jobs_node = top.get("jobs")
    for job_node in _mapping_entries(jobs_node).values():
        job_fields = _mapping_entries(job_node)
        job_uses = job_fields.get("uses")
        if isinstance(job_uses, yaml.ScalarNode):
            uses_entries.append(
                WorkflowUsesEntry(
                    file_path=rel_path,
                    line_no=job_uses.start_mark.line + 1,
                    uses=str(job_uses.value).strip(),
                    fallback=None,
                    is_step=False,
                )
            )
        inspect_steps(job_fields.get("steps"))

    # Composite action runs.steps
    runs_fields = _mapping_entries(top.get("runs"))
    inspect_steps(runs_fields.get("steps"))

    return run_steps, uses_entries


# ---------------------------------------------------------------------------
# Lightweight fallback parser (used only when PyYAML is not installed)
# ---------------------------------------------------------------------------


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
        raw = re.sub(r"\s+#.*$", "", raw).strip()
    return raw


def _consume_block_scalar(
    lines: list[str],
    start_idx: int,
    parent_indent: int,
    header_match: re.Match[str],
) -> tuple[str, int]:
    style = header_match.group(1)
    explicit_indent_str = header_match.group(3) or header_match.group(4)
    explicit_indent = int(explicit_indent_str) if explicit_indent_str else None

    n = len(lines)
    i = start_idx
    if explicit_indent is not None:
        block_indent = parent_indent + explicit_indent
    else:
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

    while collected and collected[-1] == "":
        collected.pop()

    if style == "|":
        text = "\n".join(collected)
        return (text + "\n") if text else "", i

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


def _extract_with_fallback(
    rel_path: str, yaml_text: str
) -> tuple[list[WorkflowRunStep], list[WorkflowUsesEntry]]:
    lines = yaml_text.splitlines()
    n = len(lines)
    run_steps: list[WorkflowRunStep] = []
    uses_entries: list[WorkflowUsesEntry] = []

    active_step: dict[str, object] | None = None
    step_dash_indent: int | None = None
    step_map_indent: int | None = None
    in_with = False

    def flush_step() -> None:
        nonlocal active_step, step_dash_indent, step_map_indent, in_with
        if active_step is not None:
            if active_step.get("uses") is not None:
                uses_entries.append(
                    WorkflowUsesEntry(
                        file_path=rel_path,
                        line_no=int(active_step["uses_line"]),
                        uses=str(active_step["uses"]),
                        fallback=active_step.get("fallback"),  # type: ignore[arg-type]
                        is_step=True,
                    )
                )
            if active_step.get("run") is not None:
                run_steps.append(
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
        in_with = False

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

        if in_with and step_map_indent is not None and indent <= step_map_indent:
            in_with = False

        list_match = LIST_ITEM_KEY_RE.match(line)
        if list_match:
            lead, dash_part, key, rest = list_match.groups()
            dash_indent = len(lead)
            map_indent = dash_indent + len(dash_part)
            header = BLOCK_SCALAR_HEADER_RE.match(rest.strip())

            if key in STEP_KEYS:
                flush_step()
                active_step = {
                    "name": None,
                    "shell": None,
                    "run": None,
                    "run_line": None,
                    "uses": None,
                    "uses_line": None,
                    "fallback": None,
                }
                step_dash_indent = dash_indent
                step_map_indent = map_indent
                in_with = key == "with"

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
                if key == "run":
                    active_step["run"] = _unquote_yaml_scalar(rest, strip_comment=False)
                    active_step["run_line"] = i + 1
                elif key == "name":
                    active_step["name"] = _unquote_yaml_scalar(rest, strip_comment=True)
                elif key == "shell":
                    active_step["shell"] = _unquote_yaml_scalar(rest, strip_comment=True)
                elif key == "uses":
                    active_step["uses"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    active_step["uses_line"] = i + 1
                i += 1
                continue
            if header:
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

            if in_with and active_step is not None and step_map_indent is not None and key_indent > step_map_indent:
                if header:
                    _, next_i = _consume_block_scalar(lines, i + 1, key_indent, header)
                    i = next_i
                    continue
                if key == "fallback":
                    active_step["fallback"] = _unquote_yaml_scalar(rest, strip_comment=True)
                i += 1
                continue

            if active_step is not None and step_map_indent is not None and key_indent == step_map_indent:
                in_with = key == "with"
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
                if key == "run":
                    active_step["run"] = _unquote_yaml_scalar(rest, strip_comment=False)
                    active_step["run_line"] = i + 1
                elif key == "name":
                    active_step["name"] = _unquote_yaml_scalar(rest, strip_comment=True)
                elif key == "shell":
                    active_step["shell"] = _unquote_yaml_scalar(rest, strip_comment=True)
                elif key == "uses":
                    active_step["uses"] = _unquote_yaml_scalar(rest, strip_comment=True)
                    active_step["uses_line"] = i + 1
                i += 1
                continue

            if header:
                _, next_i = _consume_block_scalar(lines, i + 1, key_indent, header)
                i = next_i
                continue

            # Job-level reusable workflow `uses:` (outside any step).
            if active_step is None and key == "uses":
                uses_entries.append(
                    WorkflowUsesEntry(
                        file_path=rel_path,
                        line_no=i + 1,
                        uses=_unquote_yaml_scalar(rest, strip_comment=True),
                        fallback=None,
                        is_step=False,
                    )
                )

        i += 1

    flush_step()
    return run_steps, uses_entries


# ---------------------------------------------------------------------------
# Public extraction & validation helpers
# ---------------------------------------------------------------------------


def extract_workflow_entries(
    rel_path: str, yaml_text: str
) -> tuple[list[WorkflowRunStep], list[WorkflowUsesEntry]]:
    """Extract all `run:` steps and `uses:` entries from a workflow or composite action."""
    if yaml is not None:
        return _extract_with_pyyaml(rel_path, yaml_text)
    return _extract_with_fallback(rel_path, yaml_text)


def extract_run_steps(rel_path: str, yaml_text: str) -> list[WorkflowRunStep]:
    """Extract all step `run:` blocks from a GitHub Actions workflow or composite action."""
    run_steps, _ = extract_workflow_entries(rel_path, yaml_text)
    return run_steps


def extract_uses_entries(rel_path: str, yaml_text: str) -> list[WorkflowUsesEntry]:
    """Extract all `uses:` entries from a GitHub Actions workflow or composite action."""
    _, uses_entries = extract_workflow_entries(rel_path, yaml_text)
    return uses_entries


def check_uses_entry(entry: WorkflowUsesEntry) -> list[str]:
    """Validate SHA pinning and taiki-e/install-action fallback policy for one `uses:` entry."""
    errors: list[str] = []
    ref = entry.uses.strip()
    if not ref.startswith("./") and not SHA_PINNED_USES_RE.match(ref):
        errors.append(
            f"{entry.file_path}:{entry.line_no}: Unpinned GitHub Action reference "
            f"'{ref}' (must use a 40-character lowercase commit SHA)"
        )
    if entry.is_step and (
        ref == "taiki-e/install-action" or ref.startswith("taiki-e/install-action@")
    ):
        if entry.fallback != "none":
            errors.append(
                f"{entry.file_path}:{entry.line_no}: taiki-e/install-action must "
                "explicitly set 'fallback: none' under 'with:'"
            )
    return errors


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
    """Validate all workflow and composite action files under github_dir.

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
        try:
            run_steps, uses_entries = extract_workflow_entries(rel_path, text)
        except Exception as exc:
            errors.append(f"{rel_path}:1: Failed to parse workflow YAML: {exc}")
            continue

        for entry in uses_entries:
            errors.extend(check_uses_entry(entry))

        for step in run_steps:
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
        print("GitHub Actions workflow validation failed:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    parser_kind = "PyYAML" if yaml is not None else "fallback"
    print(
        f"GitHub Actions workflow validation passed "
        f"({step_count} run steps across {file_count} workflow/action files, parser={parser_kind})."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
