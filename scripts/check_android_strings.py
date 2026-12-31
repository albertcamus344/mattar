#!/usr/bin/env python3
"""Lightweight CI guardrail for Phase 1 migrated Android string files.

Checks:
1. Migrated Compose UI files do not introduce hardcoded English Text("...") / Text(text = "...") literals.
2. Migrated Phase 1 Kotlin files do not introduce inline English plural branches
   (e.g. `if (count == 1) "" else "s"`) or `(s)` plural suffixes in user-facing strings.
3. app/src/main/res/values/strings.xml is well-formed XML and multi-argument format strings
   use explicit positional specifiers (%1$s, %2$d, etc.).
"""

from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent

COMPOSE_UI_FILES = [
    "app/src/main/java/com/mattar/app/features/settings/ProfileSettingsSheet.kt",
    "app/src/main/java/com/mattar/app/navigation/AppNavigation.kt",
    "app/src/main/java/com/mattar/app/navigation/ExternalShareImportSheet.kt",
]

ALL_PHASE1_FILES = COMPOSE_UI_FILES + [
    "app/src/main/java/com/mattar/app/features/PlainLanguageErrorMapper.kt",
    "app/src/main/java/com/mattar/app/features/viewer/ViewerErrorMapper.kt",
    "app/src/main/java/com/mattar/app/model/Formatters.kt",
    "app/src/main/java/com/mattar/app/features/AppViewModel.kt",
]

STRINGS_XML = REPO_ROOT / "app/src/main/res/values/strings.xml"

# Matches Text("Some text") or Text(text = "Some text") with at least 2 ASCII letters.
HARDCODED_TEXT_RE = re.compile(
    r'\bText\s*\(\s*(?:text\s*=\s*)?"([^"\n]*[A-Za-z]{2,}[^"\n]*)"'
)

# Matches inline English singular/plural branches like:
#   if (count == 1) "" else "s"
#   if (n == 1) "page" else "pages"
INLINE_PLURAL_BRANCH_RE = re.compile(
    r'if\s*\([^)\n]*==\s*1\s*\)\s*"(?:|[^"\n]*(?:page|item|file|image|edit|pdf|document|match))"\s*else\s*"(?:s|[^"\n]*(?:pages|items|files|images|edits|pdfs|documents|matches))"',
    re.IGNORECASE,
)

# Matches "(s)" plural hacks inside string literals (e.g. "page(s)", "PDF(s)").
PAREN_S_PLURAL_RE = re.compile(
    r'"[^"\n]*\b(?:page|pdf|file|item|document|image|edit|match)\(s\)[^"\n]*"',
    re.IGNORECASE,
)

# Matches Java/Android format specifiers.
FORMAT_SPEC_RE = re.compile(r"%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?[bBhHsScCdoxXeEfgGaAtT]")


def strip_line_comment(line: str) -> str:
    in_string = False
    escaped = False
    for idx, ch in enumerate(line):
        if escaped:
            escaped = False
            continue
        if ch == "\\" and in_string:
            escaped = True
            continue
        if ch == '"':
            in_string = not in_string
            continue
        if not in_string and ch == "/" and idx + 1 < len(line) and line[idx + 1] == "/":
            return line[:idx]
    return line


def check_kotlin_files() -> list[str]:
    errors: list[str] = []
    compose_set = set(COMPOSE_UI_FILES)

    for rel_path in ALL_PHASE1_FILES:
        path = REPO_ROOT / rel_path
        if not path.is_file():
            errors.append(f"{rel_path}:1: Migrated Phase 1 file is missing")
            continue

        lines = path.read_text(encoding="utf-8").splitlines()
        in_block_comment = False

        for lineno, raw_line in enumerate(lines, start=1):
            if "string-guardrail-ignore" in raw_line:
                continue

            stripped = raw_line.strip()
            if in_block_comment:
                if "*/" in stripped:
                    in_block_comment = False
                continue
            if stripped.startswith("/*"):
                if "*/" not in stripped[2:]:
                    in_block_comment = True
                continue
            if stripped.startswith("//") or stripped.startswith("*"):
                continue

            code = strip_line_comment(raw_line)

            if rel_path in compose_set:
                for match in HARDCODED_TEXT_RE.finditer(code):
                    literal = match.group(1)
                    errors.append(
                        f"{rel_path}:{lineno}: Hardcoded Compose Text literal \"{literal}\" — use stringResource(...) or pluralStringResource(...)"
                    )

            if INLINE_PLURAL_BRANCH_RE.search(code):
                errors.append(
                    f"{rel_path}:{lineno}: Inline English plural branch detected — use Android <plurals> / UiText.PluralResource"
                )

            if PAREN_S_PLURAL_RE.search(code):
                errors.append(
                    f"{rel_path}:{lineno}: '(s)' plural suffix detected in string literal — use Android <plurals> / UiText.PluralResource"
                )

    return errors


def check_strings_xml() -> list[str]:
    errors: list[str] = []
    if not STRINGS_XML.is_file():
        return [f"{STRINGS_XML.relative_to(REPO_ROOT)}:1: strings.xml not found"]

    try:
        tree = ET.parse(STRINGS_XML)
    except ET.ParseError as exc:
        return [f"{STRINGS_XML.relative_to(REPO_ROOT)}:1: XML parse error: {exc}"]

    root = tree.getroot()
    seen_strings: set[str] = set()
    seen_plurals: set[str] = set()

    def validate_format_args(tag: str, name: str, text: str) -> None:
        # Remove escaped %% before checking format specifiers.
        cleaned = text.replace("%%", "")
        specs = FORMAT_SPEC_RE.findall(cleaned)
        if len(specs) > 1 and any(pos == "" for pos in specs):
            errors.append(
                f"app/src/main/res/values/strings.xml: <{tag} name=\"{name}\"> has multiple format specifiers without explicit positional indices (e.g. %1$s)"
            )

    for child in root:
        if child.tag == "string":
            name = child.attrib.get("name", "")
            if name in seen_strings:
                errors.append(f"app/src/main/res/values/strings.xml: Duplicate <string name=\"{name}\">")
            seen_strings.add(name)
            validate_format_args("string", name, "".join(child.itertext()))
        elif child.tag == "plurals":
            name = child.attrib.get("name", "")
            if name in seen_plurals:
                errors.append(f"app/src/main/res/values/strings.xml: Duplicate <plurals name=\"{name}\">")
            seen_plurals.add(name)
            for item in child.findall("item"):
                qty = item.attrib.get("quantity", "?")
                validate_format_args(f"plurals:{qty}", name, "".join(item.itertext()))

    return errors


def main() -> int:
    errors = check_kotlin_files() + check_strings_xml()
    if errors:
        print("Android string localization guardrail failed:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    print(
        f"Android string localization guardrail passed ({len(ALL_PHASE1_FILES)} Kotlin files + strings.xml checked)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
