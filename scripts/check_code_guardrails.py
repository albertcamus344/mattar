#!/usr/bin/env python3
r"""CI and pre-commit guardrail enforcing Kotlin/Rust code-safety and offline privacy.

Checks:
1. Android Kotlin production safety (`app/src/main/java/com/mattar/**/*.kt`):
   - `kotlin-non-null-assertion`: non-null assertion operator `!!`
   - `kotlin-run-blocking`: `runBlocking` call
   - `kotlin-global-scope`: `GlobalScope` usage
   - `kotlin-thread-sleep`: `Thread.sleep` call
   - `kotlin-silent-throwable-catch`: silent `catch (_: Throwable)` block
   - `todo-marker`: `TODO`, `FIXME`, `HACK`, or `XXX` in comments or code
2. Rust production safety (`rust/mattar-core/src/**/*.rs`, `rust/mattar-ffi-uniffi/src/**/*.rs`,
   `rust/mattar-wasm/src/**/*.rs`,
   excluding `tests.rs`, `tests/` directories, and `#[cfg(test)]` modules/items):
   - `rust-unwrap-expect`: `.unwrap(` or `.expect(` calls in non-test production code
   - `rust-todo-unimplemented`: `todo!(` or `unimplemented!(` macros in non-test production code
   - `todo-marker`: `TODO`, `FIXME`, `HACK`, or `XXX` in non-test production code/comments
3. Android offline-first privacy manifest guard (`app/src/main/AndroidManifest.xml`):
   - `offline-privacy-manifest`: `android.permission.INTERNET` and
     `android.permission.ACCESS_NETWORK_STATE` must both be explicitly declared
     with `tools:node="remove"` and must never appear without `tools:node="remove"`.
4. Android Kotlin unit-test hygiene (`app/src/test/java/**/*.kt`):
   - `test-batch-filename`: AI-batch filenames matching `Batch\d+.*Test\.kt$`
   - `test-batch-section-comment`: `// Item N:` or `// Task N:` section headers
   - `test-silent-throwable-catch`: silent `catch (_: Throwable)` blocks
   - `test-thread-sleep`: unexempted `Thread.sleep` calls (exempt with
     `// guardrail-allow: test-thread-sleep` on the same or preceding line)
"""

from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_KOTLIN_ROOT = REPO_ROOT / "app/src/main/java/com/mattar"
DEFAULT_KOTLIN_TEST_ROOT = REPO_ROOT / "app/src/test/java"
DEFAULT_RUST_ROOTS = (
    REPO_ROOT / "rust/mattar-core/src",
    REPO_ROOT / "rust/mattar-ffi-uniffi/src",
    REPO_ROOT / "rust/mattar-wasm/src",
)
DEFAULT_MANIFEST_XML = REPO_ROOT / "app/src/main/AndroidManifest.xml"

ANDROID_NS = "http://schemas.android.com/apk/res/android"
TOOLS_NS = "http://schemas.android.com/tools"
REQUIRED_REMOVED_PERMISSIONS = (
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
)

# Kotlin rules
KOTLIN_NON_NULL_RE = re.compile(r"!!")
KOTLIN_RUN_BLOCKING_RE = re.compile(r"\brunBlocking\b")
KOTLIN_GLOBAL_SCOPE_RE = re.compile(r"\bGlobalScope\b")
KOTLIN_THREAD_SLEEP_RE = re.compile(r"\bThread\s*\.\s*sleep\b")
KOTLIN_SILENT_THROWABLE_CATCH_RE = re.compile(r"\bcatch\s*\(\s*_\s*:\s*Throwable\s*\)")

# Kotlin unit-test hygiene rules
KOTLIN_TEST_BATCH_FILENAME_RE = re.compile(r"Batch\d+.*Test\.kt$")
KOTLIN_TEST_BATCH_SECTION_COMMENT_RE = re.compile(r"//\s*(?:Item|Task)\s+\d+\s*:")
KOTLIN_TEST_THREAD_SLEEP_ALLOW_RE = re.compile(r"//\s*guardrail-allow:\s*test-thread-sleep\b")

# Rust rules
RUST_UNWRAP_EXPECT_RE = re.compile(r"\.\s*(?:unwrap|expect)\s*\(")
RUST_TODO_UNIMPLEMENTED_RE = re.compile(r"\b(todo|unimplemented)!\s*\(")
RUST_CFG_TEST_ATTR_RE = re.compile(r"#\s*\[\s*cfg\s*\(\s*test\s*\)\s*\]")

# Shared marker rule
TODO_MARKER_RE = re.compile(r"\b(TODO|FIXME|HACK|XXX)\b")

_RUST_ITEM_KEYWORDS = frozenset(
    {
        "fn",
        "mod",
        "struct",
        "enum",
        "trait",
        "impl",
        "type",
        "static",
        "use",
        "union",
        "macro_rules",
    }
)
_RUST_MODIFIER_KEYWORDS = frozenset({"pub", "async", "unsafe", "const", "extern", "default"})
_IDENT_RE = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")


def _blank_preserve_newlines(text: str) -> str:
    return "".join("\n" if ch == "\n" else " " for ch in text)


def _lineno_at(text: str, offset: int) -> int:
    return text.count("\n", 0, offset) + 1


def _rel_display(path: pathlib.Path) -> str:
    try:
        return str(path.relative_to(REPO_ROOT))
    except ValueError:
        return str(path)


def strip_kotlin_source(source: str) -> tuple[str, str]:
    """Lex Kotlin source into `(code_only, code_and_comments)` preserving line numbers.

    - `code_only` blanks line comments (`//...`), nested block comments (`/* ... */`),
      triple-quoted strings (`\"\"\"...\"\"\"`), regular strings (`"..."`), and char
      literals (`'...'`).
    - `code_and_comments` blanks only string/char literals while preserving comments
      so `todo-marker` checks catch markers in comments and code without string-literal
      false positives.
    """
    code_only: list[str] = []
    code_and_comments: list[str] = []
    i = 0
    n = len(source)
    block_depth = 0
    in_line_comment = False
    in_string = False
    in_triple_string = False
    in_char = False
    escaped = False

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                code_only.append("\n")
                code_and_comments.append("\n")
            else:
                code_only.append(" ")
                code_and_comments.append(ch)
            i += 1
            continue

        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                code_only.append("  ")
                code_and_comments.append("/*")
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                code_only.append("  ")
                code_and_comments.append("*/")
                i += 2
            elif ch == "\n":
                code_only.append("\n")
                code_and_comments.append("\n")
                i += 1
            else:
                code_only.append(" ")
                code_and_comments.append(ch)
                i += 1
            continue

        if in_triple_string:
            if source[i : i + 3] == '"""':
                # In Kotlin, extra quotes immediately before closing `"""` are part of the literal.
                while i + 3 < n and source[i + 3] == '"':
                    code_only.append(" ")
                    code_and_comments.append(" ")
                    i += 1
                in_triple_string = False
                code_only.append("   ")
                code_and_comments.append("   ")
                i += 3
            else:
                out_ch = "\n" if ch == "\n" else " "
                code_only.append(out_ch)
                code_and_comments.append(out_ch)
                i += 1
            continue

        if in_string:
            out_ch = "\n" if ch == "\n" else " "
            code_only.append(out_ch)
            code_and_comments.append(out_ch)
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
            continue

        if in_char:
            out_ch = "\n" if ch == "\n" else " "
            code_only.append(out_ch)
            code_and_comments.append(out_ch)
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == "'":
                in_char = False
            i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            code_only.append("  ")
            code_and_comments.append("//")
            i += 2
            continue

        if ch == "/" and nxt == "*":
            block_depth = 1
            code_only.append("  ")
            code_and_comments.append("/*")
            i += 2
            continue

        if source[i : i + 3] == '"""':
            in_triple_string = True
            code_only.append("   ")
            code_and_comments.append("   ")
            i += 3
            continue

        if ch == '"':
            in_string = True
            code_only.append(" ")
            code_and_comments.append(" ")
            i += 1
            continue

        if ch == "'":
            in_char = True
            code_only.append(" ")
            code_and_comments.append(" ")
            i += 1
            continue

        code_only.append(ch)
        code_and_comments.append(ch)
        i += 1

    return "".join(code_only), "".join(code_and_comments)


def check_kotlin_source(rel_path: str, source: str) -> list[str]:
    """Check a single Kotlin production source file and return violations."""
    violations: list[str] = []
    code_only, code_and_comments = strip_kotlin_source(source)

    for match in KOTLIN_NON_NULL_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [kotlin-non-null-assertion] "
            "Non-null assertion `!!` is forbidden in production Kotlin code"
        )

    for match in KOTLIN_RUN_BLOCKING_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [kotlin-run-blocking] "
            "`runBlocking` is forbidden in production Kotlin code"
        )

    for match in KOTLIN_GLOBAL_SCOPE_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [kotlin-global-scope] "
            "`GlobalScope` is forbidden in production Kotlin code; use structured concurrency"
        )

    for match in KOTLIN_THREAD_SLEEP_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [kotlin-thread-sleep] "
            "`Thread.sleep` is forbidden in production Kotlin code; use coroutine `delay`"
        )

    for match in KOTLIN_SILENT_THROWABLE_CATCH_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [kotlin-silent-throwable-catch] "
            "Silent `catch (_: Throwable)` is forbidden in production Kotlin code; "
            "catch narrow exception types and log recovered failures"
        )

    for match in TODO_MARKER_RE.finditer(code_and_comments):
        line_no = _lineno_at(code_and_comments, match.start())
        marker = match.group(1)
        violations.append(
            f"{rel_path}:{line_no}: [todo-marker] "
            f"Unresolved `{marker}` marker in production Kotlin code"
        )

    return violations


def check_kotlin_files(
    kotlin_root: pathlib.Path = DEFAULT_KOTLIN_ROOT,
) -> tuple[list[str], int]:
    """Check all Kotlin production files under `kotlin_root`."""
    if not kotlin_root.is_dir():
        return [f"{kotlin_root}:1: [kotlin-root-missing] Kotlin source directory not found"], 0

    violations: list[str] = []
    kt_files = sorted(kotlin_root.rglob("*.kt"))
    for path in kt_files:
        rel_path = _rel_display(path)
        source = path.read_text(encoding="utf-8")
        violations.extend(check_kotlin_source(rel_path, source))
    return violations, len(kt_files)


def _has_thread_sleep_exemption(raw_lines: list[str], line_no: int) -> bool:
    """Return True if `line_no` (1-indexed) or the preceding line carries a `test-thread-sleep` exemption."""
    idx = line_no - 1
    if 0 <= idx < len(raw_lines) and KOTLIN_TEST_THREAD_SLEEP_ALLOW_RE.search(raw_lines[idx]):
        return True
    if idx - 1 >= 0 and KOTLIN_TEST_THREAD_SLEEP_ALLOW_RE.search(raw_lines[idx - 1]):
        return True
    return False


def check_kotlin_test_source(rel_path: str, source: str) -> list[str]:
    """Check a single Kotlin unit-test file for test-suite hygiene violations."""
    violations: list[str] = []
    file_name = pathlib.Path(rel_path).name
    if KOTLIN_TEST_BATCH_FILENAME_RE.search(file_name):
        violations.append(
            f"{rel_path}:1: [test-batch-filename] "
            f"AI-batch test filename `{file_name}` is forbidden; use a descriptive domain `*Test.kt` name"
        )

    code_only, code_and_comments = strip_kotlin_source(source)
    raw_lines = source.splitlines()

    for match in KOTLIN_TEST_BATCH_SECTION_COMMENT_RE.finditer(code_and_comments):
        line_no = _lineno_at(code_and_comments, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [test-batch-section-comment] "
            "AI-batch section header (`// Item N:` / `// Task N:`) is forbidden in unit tests"
        )

    for match in KOTLIN_SILENT_THROWABLE_CATCH_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        violations.append(
            f"{rel_path}:{line_no}: [test-silent-throwable-catch] "
            "Silent `catch (_: Throwable)` is forbidden in unit tests; assert the specific expected exception"
        )

    for match in KOTLIN_THREAD_SLEEP_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        if _has_thread_sleep_exemption(raw_lines, line_no):
            continue
        violations.append(
            f"{rel_path}:{line_no}: [test-thread-sleep] "
            "`Thread.sleep` is forbidden in unit tests; use deterministic latches, flows, or `awaitCondition`"
        )

    return violations


def check_kotlin_test_files(
    kotlin_test_root: pathlib.Path = DEFAULT_KOTLIN_TEST_ROOT,
) -> tuple[list[str], int]:
    """Check all Kotlin unit-test files under `kotlin_test_root`."""
    if not kotlin_test_root.is_dir():
        return [
            f"{kotlin_test_root}:1: [kotlin-test-root-missing] Kotlin unit-test directory not found"
        ], 0

    violations: list[str] = []
    kt_files = sorted(kotlin_test_root.rglob("*.kt"))
    for path in kt_files:
        rel_path = _rel_display(path)
        source = path.read_text(encoding="utf-8")
        violations.extend(check_kotlin_test_source(rel_path, source))
    return violations, len(kt_files)


def _match_rust_raw_string_start(source: str, idx: int) -> tuple[int, int] | None:
    """If `source[idx:]` starts a Rust raw string (`r"..."`, `r#"..."#`, `br#"..."#`, `cr#"..."#`),
    return `(prefix_len, hash_count)`. Otherwise return None.
    """
    n = len(source)
    if idx > 0 and (source[idx - 1].isalnum() or source[idx - 1] == "_"):
        return None

    pos = idx
    if source[pos] in ("b", "c") and pos + 1 < n and source[pos + 1] == "r":
        pos += 2
    elif source[pos] == "r":
        pos += 1
    else:
        return None

    hashes = 0
    while pos < n and source[pos] == "#":
        hashes += 1
        pos += 1

    if pos < n and source[pos] == '"':
        return (pos + 1 - idx), hashes
    return None


def _match_rust_char_literal(source: str, idx: int) -> int | None:
    """If `source[idx:]` is a Rust char literal (`'a'`, `'\\n'`, `'\\u{...}'`), return its length.
    Lifetimes like `'a` or `'static` return None.
    """
    n = len(source)
    if idx >= n or source[idx] != "'":
        return None
    if idx + 1 >= n:
        return None
    if source[idx + 1] == "\\":
        j = idx + 2
        while j < n:
            if source[j] == "\\":
                j += 2
                continue
            if source[j] == "'":
                return j + 1 - idx
            if source[j] == "\n":
                return None
            j += 1
        return None
    if idx + 2 < n and source[idx + 1] != "\n" and source[idx + 2] == "'":
        return 3
    return None


def _lex_rust_strip_comments_and_literals(source: str) -> tuple[str, str]:
    """Lex Rust source into `(code_only, code_and_comments)` preserving exact offsets and newlines."""
    code_only: list[str] = []
    code_and_comments: list[str] = []
    i = 0
    n = len(source)
    block_depth = 0
    in_line_comment = False

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                code_only.append("\n")
                code_and_comments.append("\n")
            else:
                code_only.append(" ")
                code_and_comments.append(ch)
            i += 1
            continue

        if block_depth > 0:
            if ch == "/" and nxt == "*":
                block_depth += 1
                code_only.append("  ")
                code_and_comments.append("/*")
                i += 2
            elif ch == "*" and nxt == "/":
                block_depth -= 1
                code_only.append("  ")
                code_and_comments.append("*/")
                i += 2
            elif ch == "\n":
                code_only.append("\n")
                code_and_comments.append("\n")
                i += 1
            else:
                code_only.append(" ")
                code_and_comments.append(ch)
                i += 1
            continue

        if ch == "/" and nxt == "/":
            in_line_comment = True
            code_only.append("  ")
            code_and_comments.append("//")
            i += 2
            continue

        if ch == "/" and nxt == "*":
            block_depth = 1
            code_only.append("  ")
            code_and_comments.append("/*")
            i += 2
            continue

        raw_start = _match_rust_raw_string_start(source, i)
        if raw_start is not None:
            prefix_len, hashes = raw_start
            close_delim = '"' + ("#" * hashes)
            end_pos = source.find(close_delim, i + prefix_len)
            if end_pos == -1:
                end_idx = n
            else:
                end_idx = end_pos + len(close_delim)
            blanked = _blank_preserve_newlines(source[i:end_idx])
            code_only.append(blanked)
            code_and_comments.append(blanked)
            i = end_idx
            continue

        # Byte or C string literal (`b"..."`, `c"..."`)
        if (
            ch in ("b", "c")
            and nxt == '"'
            and (i == 0 or not (source[i - 1].isalnum() or source[i - 1] == "_"))
        ):
            j = i + 2
            escaped = False
            while j < n:
                c = source[j]
                if escaped:
                    escaped = False
                elif c == "\\":
                    escaped = True
                elif c == '"':
                    j += 1
                    break
                j += 1
            blanked = _blank_preserve_newlines(source[i:j])
            code_only.append(blanked)
            code_and_comments.append(blanked)
            i = j
            continue

        # Regular string literal (`"..."`)
        if ch == '"':
            j = i + 1
            escaped = False
            while j < n:
                c = source[j]
                if escaped:
                    escaped = False
                elif c == "\\":
                    escaped = True
                elif c == '"':
                    j += 1
                    break
                j += 1
            blanked = _blank_preserve_newlines(source[i:j])
            code_only.append(blanked)
            code_and_comments.append(blanked)
            i = j
            continue

        # Byte char literal (`b'...'`)
        if (
            ch == "b"
            and nxt == "'"
            and (i == 0 or not (source[i - 1].isalnum() or source[i - 1] == "_"))
        ):
            char_len = _match_rust_char_literal(source, i + 1)
            if char_len is not None:
                end_idx = i + 1 + char_len
                blanked = _blank_preserve_newlines(source[i:end_idx])
                code_only.append(blanked)
                code_and_comments.append(blanked)
                i = end_idx
                continue

        # Char literal (`'...'`) vs lifetime (`'a`)
        if ch == "'":
            char_len = _match_rust_char_literal(source, i)
            if char_len is not None:
                end_idx = i + char_len
                blanked = _blank_preserve_newlines(source[i:end_idx])
                code_only.append(blanked)
                code_and_comments.append(blanked)
                i = end_idx
                continue

        code_only.append(ch)
        code_and_comments.append(ch)
        i += 1

    return "".join(code_only), "".join(code_and_comments)


def _skip_ws(text: str, pos: int) -> int:
    n = len(text)
    while pos < n and text[pos].isspace():
        pos += 1
    return pos


def _skip_balanced(text: str, pos: int, open_ch: str, close_ch: str) -> int:
    """Given `text[pos] == open_ch`, return index immediately after the matching `close_ch`."""
    n = len(text)
    depth = 0
    while pos < n:
        ch = text[pos]
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return pos + 1
        pos += 1
    return n


def _skip_rust_outer_attributes(code_only: str, pos: int) -> int:
    """Skip any chained `#[...]` outer attributes starting at `pos`."""
    n = len(code_only)
    while True:
        pos = _skip_ws(code_only, pos)
        if pos + 1 < n and code_only[pos] == "#" and code_only[pos + 1] == "[":
            pos = _skip_balanced(code_only, pos + 1, "[", "]")
            continue
        return pos


def _classify_rust_cfg_target(code_only: str, pos: int) -> str:
    """Classify the Rust construct following `#[cfg(test)]` as 'item', 'let', 'if', or 'other'."""
    n = len(code_only)
    scan = pos
    saw_const = False
    while scan < n:
        scan = _skip_ws(code_only, scan)
        m = _IDENT_RE.match(code_only, scan)
        if not m:
            break
        kw = m.group(0)
        scan = m.end()
        if kw == "let":
            return "let"
        if kw == "if":
            return "if"
        if kw in _RUST_ITEM_KEYWORDS:
            return "item"
        if kw in _RUST_MODIFIER_KEYWORDS:
            if kw == "const":
                saw_const = True
            if kw == "pub":
                next_ws = _skip_ws(code_only, scan)
                if next_ws < n and code_only[next_ws] == "(":
                    scan = _skip_balanced(code_only, next_ws, "(", ")")
            continue
        if saw_const:
            # `const NAME: Type = ...;`
            return "item"
        break
    return "other"


def _find_rust_cfg_test_item_end(code_only: str, attr_end: int) -> int:
    """Find the end offset of the Rust item/statement/field annotated by `#[cfg(test)]`."""
    n = len(code_only)
    pos = _skip_rust_outer_attributes(code_only, attr_end)
    if pos >= n:
        return n

    kind = _classify_rust_cfg_target(code_only, pos)

    if kind == "let":
        paren = brace = bracket = 0
        while pos < n:
            ch = code_only[pos]
            if ch == "(":
                paren += 1
            elif ch == ")":
                paren = max(0, paren - 1)
            elif ch == "{":
                brace += 1
            elif ch == "}":
                brace = max(0, brace - 1)
            elif ch == "[":
                bracket += 1
            elif ch == "]":
                bracket = max(0, bracket - 1)
            elif ch == ";" and paren == 0 and brace == 0 and bracket == 0:
                return pos + 1
            pos += 1
        return n

    if kind == "if":
        paren = bracket = 0
        while pos < n:
            ch = code_only[pos]
            if ch == "(":
                paren += 1
            elif ch == ")":
                paren = max(0, paren - 1)
            elif ch == "[":
                bracket += 1
            elif ch == "]":
                bracket = max(0, bracket - 1)
            elif ch == "{" and paren == 0 and bracket == 0:
                pos = _skip_balanced(code_only, pos, "{", "}")
                next_pos = _skip_ws(code_only, pos)
                m = _IDENT_RE.match(code_only, next_pos)
                if m and m.group(0) == "else":
                    pos = m.end()
                    continue
                if next_pos < n and code_only[next_pos] == ";":
                    return next_pos + 1
                return pos
            pos += 1
        return n

    if kind == "item":
        paren = bracket = 0
        while pos < n:
            ch = code_only[pos]
            if ch == "(":
                paren += 1
            elif ch == ")":
                paren = max(0, paren - 1)
            elif ch == "[":
                bracket += 1
            elif ch == "]":
                bracket = max(0, bracket - 1)
            elif ch == "{" and paren == 0 and bracket == 0:
                return _skip_balanced(code_only, pos, "{", "}")
            elif ch == ";" and paren == 0 and bracket == 0:
                return pos + 1
            pos += 1
        return n

    # General field / parameter / expression statement / block
    paren = bracket = 0
    while pos < n:
        ch = code_only[pos]
        if ch == "(":
            paren += 1
        elif ch == ")":
            if paren == 0 and bracket == 0:
                return pos
            paren -= 1
        elif ch == "[":
            bracket += 1
        elif ch == "]":
            if paren == 0 and bracket == 0:
                return pos
            bracket -= 1
        elif ch == "{":
            if paren == 0 and bracket == 0:
                pos = _skip_balanced(code_only, pos, "{", "}")
                next_pos = _skip_ws(code_only, pos)
                if next_pos < n and code_only[next_pos] == ";":
                    return next_pos + 1
                return pos
            pos = _skip_balanced(code_only, pos, "{", "}")
            continue
        elif ch == "}":
            if paren == 0 and bracket == 0:
                return pos
        elif ch in (";", ",") and paren == 0 and bracket == 0:
            return pos + 1
        pos += 1
    return n


def strip_rust_source(source: str) -> tuple[str, str]:
    """Strip Rust comments, string literals, and `#[cfg(test)]` regions preserving line numbers.

    Returns `(code_only, code_and_comments)` for non-test production code only.
    """
    code_only, code_and_comments = _lex_rust_strip_comments_and_literals(source)
    code_chars = list(code_only)
    comment_chars = list(code_and_comments)

    last_end = 0
    for match in RUST_CFG_TEST_ATTR_RE.finditer(code_only):
        if match.start() < last_end:
            continue
        end = _find_rust_cfg_test_item_end(code_only, match.end())
        for idx in range(match.start(), end):
            if code_chars[idx] != "\n":
                code_chars[idx] = " "
            if comment_chars[idx] != "\n":
                comment_chars[idx] = " "
        last_end = end

    return "".join(code_chars), "".join(comment_chars)


def is_rust_test_file(path: pathlib.Path, rust_root: pathlib.Path) -> bool:
    """Return True if `path` is `tests.rs` or resides inside a `tests/` directory."""
    try:
        rel_parts = path.relative_to(rust_root).parts
    except ValueError:
        rel_parts = path.parts
    if path.name == "tests.rs":
        return True
    return "tests" in rel_parts[:-1]


def check_rust_source(rel_path: str, source: str) -> list[str]:
    """Check a single Rust production source file and return violations."""
    violations: list[str] = []
    code_only, code_and_comments = strip_rust_source(source)

    for match in RUST_UNWRAP_EXPECT_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        token = match.group(0).strip()
        violations.append(
            f"{rel_path}:{line_no}: [rust-unwrap-expect] "
            f"`{token}...)` is forbidden in non-test Rust production code; return a Result/Option"
        )

    for match in RUST_TODO_UNIMPLEMENTED_RE.finditer(code_only):
        line_no = _lineno_at(code_only, match.start())
        macro = match.group(1)
        violations.append(
            f"{rel_path}:{line_no}: [rust-todo-unimplemented] "
            f"`{macro}!(...)` is forbidden in non-test Rust production code"
        )

    for match in TODO_MARKER_RE.finditer(code_and_comments):
        line_no = _lineno_at(code_and_comments, match.start())
        marker = match.group(1)
        violations.append(
            f"{rel_path}:{line_no}: [todo-marker] "
            f"Unresolved `{marker}` marker in non-test Rust production code"
        )

    return violations


def check_rust_files(
    rust_roots: tuple[pathlib.Path, ...] = DEFAULT_RUST_ROOTS,
) -> tuple[list[str], int]:
    """Check all non-test Rust production files under `rust_roots`."""
    violations: list[str] = []
    checked_count = 0

    for root in rust_roots:
        if not root.is_dir():
            violations.append(
                f"{root}:1: [rust-root-missing] Rust source directory not found"
            )
            continue
        for path in sorted(root.rglob("*.rs")):
            if is_rust_test_file(path, root):
                continue
            checked_count += 1
            rel_path = _rel_display(path)
            source = path.read_text(encoding="utf-8")
            violations.extend(check_rust_source(rel_path, source))

    return violations, checked_count


def _find_permission_line(raw_xml: str, permission_name: str) -> int:
    for idx, line in enumerate(raw_xml.splitlines(), start=1):
        if permission_name in line:
            return idx
    return 1


def check_android_manifest(
    manifest_path: pathlib.Path = DEFAULT_MANIFEST_XML,
) -> tuple[list[str], int]:
    """Verify AndroidManifest.xml explicitly strips INTERNET and ACCESS_NETWORK_STATE."""
    rel_path = _rel_display(manifest_path)
    if not manifest_path.is_file():
        return [
            f"{rel_path}:1: [offline-privacy-manifest] AndroidManifest.xml not found"
        ], 0

    raw_xml = manifest_path.read_text(encoding="utf-8")
    try:
        root = ET.fromstring(raw_xml)
    except ET.ParseError as exc:
        line_no = exc.position[0] if getattr(exc, "position", None) else 1
        return [
            f"{rel_path}:{line_no}: [offline-privacy-manifest] Malformed XML: {exc}"
        ], 0

    violations: list[str] = []
    removed_permissions: set[str] = set()
    name_attr = f"{{{ANDROID_NS}}}name"
    node_attr = f"{{{TOOLS_NS}}}node"

    for elem in root.iter():
        if elem.tag not in ("uses-permission", "uses-permission-sdk-23"):
            continue
        perm_name = elem.attrib.get(name_attr, "")
        if perm_name not in REQUIRED_REMOVED_PERMISSIONS:
            continue
        tools_node = elem.attrib.get(node_attr, "")
        if tools_node == "remove":
            removed_permissions.add(perm_name)
        else:
            line_no = _find_permission_line(raw_xml, perm_name)
            violations.append(
                f"{rel_path}:{line_no}: [offline-privacy-manifest] "
                f"Permission `{perm_name}` must declare `tools:node=\"remove\"` "
                "to preserve Mattar's offline-only privacy guarantee"
            )

    for perm_name in REQUIRED_REMOVED_PERMISSIONS:
        if perm_name not in removed_permissions:
            violations.append(
                f"{rel_path}:1: [offline-privacy-manifest] "
                f"Missing explicit `<uses-permission android:name=\"{perm_name}\" "
                'tools:node="remove" />` guard'
            )

    return violations, len(REQUIRED_REMOVED_PERMISSIONS)


def check_all(
    kotlin_root: pathlib.Path = DEFAULT_KOTLIN_ROOT,
    rust_roots: tuple[pathlib.Path, ...] = DEFAULT_RUST_ROOTS,
    manifest_path: pathlib.Path = DEFAULT_MANIFEST_XML,
    kotlin_test_root: pathlib.Path = DEFAULT_KOTLIN_TEST_ROOT,
) -> tuple[list[str], int, int, int, int]:
    """Run all guardrail categories and return `(violations, kt_count, kt_test_count, rs_count, manifest_checks)`."""
    kt_violations, kt_count = check_kotlin_files(kotlin_root)
    kt_test_violations, kt_test_count = check_kotlin_test_files(kotlin_test_root)
    rs_violations, rs_count = check_rust_files(rust_roots)
    manifest_violations, manifest_checks = check_android_manifest(manifest_path)
    return (
        kt_violations + kt_test_violations + rs_violations + manifest_violations,
        kt_count,
        kt_test_count,
        rs_count,
        manifest_checks,
    )


def main() -> int:
    violations, kt_count, kt_test_count, rs_count, manifest_checks = check_all()
    if violations:
        print("Code-safety & offline-privacy guardrail failed:", file=sys.stderr)
        for violation in violations:
            print(f"  - {violation}", file=sys.stderr)
        return 1
    print(
        f"Code-safety & offline-privacy guardrail passed "
        f"({kt_count} Kotlin files, {kt_test_count} Kotlin test files, {rs_count} Rust files, "
        f"{manifest_checks} manifest privacy guards verified)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
