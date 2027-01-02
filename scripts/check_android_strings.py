#!/usr/bin/env python3
"""CI guardrail enforcing Android string resource localization across the app.

Checks:
1. All Compose UI Kotlin files under app/src/main/java/com/mattar/app do not introduce
   hardcoded English Text("...") / Text(text = "...") literals (single-line, multiline,
   or conditional).
2. All Compose UI Kotlin files do not introduce hardcoded English literals in
   contentDescription / this.contentDescription, stateDescription /
   this.stateDescription, paneTitle / this.paneTitle, onClickLabel,
   onClick(label = ...), CustomAccessibilityAction(...) labels, named UI
   parameters (title, subtitle, placeholder, actionLabel, statusLabel),
   user-facing UI composable `label = "..."` arguments (while allowing Compose
   animation debug labels such as `animate*AsState(..., label = "...")`), or
   `ConnectedButtonGroup(options = listOf(...))` option lists.
3. All Kotlin files do not introduce hardcoded English literals in showSnackbar(...)
   (message or actionLabel), notify(...) / onError(...) / latestOnError(...),
   or withBusy(...) / withBusyBlocking(...) calls.
4. All Kotlin files under app/src/main/java/com/mattar/app do not introduce inline
   English plural branches (e.g. `if (count == 1) "" else "s"`) or `(s)` / `(es)`
   plural suffixes inside string literals (including `stroke`).
5. app/src/main/res/values/strings.xml is well-formed XML, has no duplicate resource
   names, and multi-argument format strings use explicit positional specifiers
   (%1$s, %2$d, etc.).
"""

from __future__ import annotations

import pathlib
import re
import sys
import xml.etree.ElementTree as ET

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_KOTLIN_ROOT = REPO_ROOT / "app/src/main/java/com/mattar/app"
DEFAULT_STRINGS_XML = REPO_ROOT / "app/src/main/res/values/strings.xml"

COMPOSE_TEXT_IMPORT_RE = re.compile(
    r"^\s*import\s+androidx\.compose\.material3\.(?:Text|\*)\b",
    re.MULTILINE,
)

COMPOSE_IMPORT_RE = re.compile(
    r"^\s*import\s+androidx\.compose\.",
    re.MULTILINE,
)

# Matches `Text(` not preceded by `.` or an identifier character.
TEXT_CALL_RE = re.compile(r"(?<![.\w])Text\s*\(")

# Matches `showSnackbar(` calls (e.g. `snackbarHostState.showSnackbar(...)`).
SNACKBAR_CALL_RE = re.compile(r"\bshowSnackbar\s*\(")

# Matches `notify(`, `onNotify(`, `onError(`, or `latestOnError(` calls (e.g. `vm.notify(...)`).
NOTIFY_OR_ERROR_CALL_RE = re.compile(r"\b(notify|onNotify|onError|latestOnError)\s*\(")

# Matches `withBusy(` or `withBusyBlocking(` calls (e.g. `withBusy("Saving PDF…") { ... }`).
WITH_BUSY_CALL_RE = re.compile(r"\b(withBusy|withBusyBlocking)\s*\(")

# Matches named UI parameters or semantics assignments:
#   contentDescription = ..., this.contentDescription = ...,
#   stateDescription = ..., this.stateDescription = ...,
#   paneTitle = ..., this.paneTitle = ...,
#   onClickLabel = ..., closeContentDescription = ..., errorMessage = ...,
#   title = ..., subtitle = ..., placeholder = ..., actionLabel = ..., statusLabel = ...
NAMED_UI_PARAM_RE = re.compile(
    r"(?<![.\w])(?:(?:this\.)?(contentDescription|stateDescription|paneTitle)|"
    r"(onClickLabel|closeContentDescription|errorMessage|title|subtitle|placeholder|actionLabel|statusLabel))\s*=\s*"
)

# Matches Compose `Icon(...)` calls for positional contentDescription checks.
ICON_CALL_RE = re.compile(r"(?<![.\w])Icon\s*\(")

# Matches Compose semantics `onClick(label = ...)` calls.
SEMANTICS_ON_CLICK_CALL_RE = re.compile(r"(?<![.\w])onClick\s*\(")

# Matches Compose `CustomAccessibilityAction(...)` calls.
CUSTOM_A11Y_ACTION_CALL_RE = re.compile(r"(?<![.\w])CustomAccessibilityAction\s*\(")

# Matches user-facing UI composables that accept a localized `label: String` argument.
# Intentionally excludes Compose animation debug label APIs (animate*AsState,
# rememberInfiniteTransition, AnimatedContent, Crossfade, updateTransition,
# animateFloat, animateColor, etc.).
UI_LABEL_COMPOSABLES = (
    "MattarFilterChip|"
    "MattarDestructiveDialogButton|"
    "MattarPrimaryDialogButton|"
    "MattarSheetPrimaryButton|"
    "MattarSheetSecondaryButton|"
    "PillActionItem|"
    "QuickCreateAction|"
    "LabeledSpacingStepper|"
    "ColorSwatchRow|"
    "Chip|"
    "FilterChip|"
    "AssistChip|"
    "SuggestionChip|"
    "InputChip|"
    "ActionChip|"
    "ElevatedFilterChip|"
    "ElevatedAssistChip|"
    "ElevatedSuggestionChip"
)
UI_LABEL_CALL_RE = re.compile(rf"(?<![.\w])({UI_LABEL_COMPOSABLES})\s*\(")

# Matches `ConnectedButtonGroup(...)` calls whose `options = listOf(...)` contains hardcoded labels.
CONNECTED_BUTTON_GROUP_CALL_RE = re.compile(r"(?<![.\w])ConnectedButtonGroup\s*\(")
LIST_OF_CALL_RE = re.compile(r"(?<![.\w])listOf\s*\(")

# Matches Kotlin string interpolations: ${...} or $identifier
INTERPOLATION_RE = re.compile(r"\$\{[^}]*\}|\$[A-Za-z_][A-Za-z0-9_]*")

# Matches inline English singular/plural branches (single-line or multiline):
#   if (count == 1) "" else "s"
#   if (n == 1) "page" else "pages"
PLURAL_NOUNS = (
    "page|item|file|image|edit|pdf|document|match|result|folder|"
    "sheet|scan|note|annotation|signature|bookmark|comment|field|copy|entry|stroke"
)
INLINE_PLURAL_BRANCH_RE = re.compile(
    rf'if\s*\([^)]*(?:==|!=)\s*1\s*\)\s*\{{?\s*'
    rf'"(?:|s|es|[^"\n]*(?:{PLURAL_NOUNS})s?)"'
    rf'\s*\}}?\s*else\s*\{{?\s*'
    rf'"(?:|s|es|[^"\n]*(?:{PLURAL_NOUNS})(?:s|es)?)"',
    re.IGNORECASE | re.DOTALL,
)

# Matches "(s)" or "(es)" plural hacks inside string literals (e.g. "page(s)", "match(es)", "PDF(s)").
PAREN_S_PLURAL_RE = re.compile(
    r'"[^"\n]*\b(?:page|pdf|file|item|document|image|edit|match|result|folder|sheet|scan|note|stroke)s?\((?:s|es)\)[^"\n]*"',
    re.IGNORECASE,
)

# Matches Java/Android format specifiers.
FORMAT_SPEC_RE = re.compile(r"%(?:(\d+)\$)?[-#+ 0,(]*\d*(?:\.\d+)?[bBhHsScCdoxXeEfgGaAtT]")

# XML comments in strings.xml should not reference internal Phase/Batch milestones.
XML_COMMENT_RE = re.compile(r"<!--(.*?)-->", re.DOTALL)
PHASE_OR_BATCH_COMMENT_RE = re.compile(r"\b(?:Phase|Batch)\b", re.IGNORECASE)

# Filler phrases prohibited in strings.xml user-facing copy.
FILLER_PHRASE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("right now", re.compile(r"\bright now\b", re.IGNORECASE)),
    ("in a moment", re.compile(r"\bin a moment\b", re.IGNORECASE)),
    ("No changes were saved.", re.compile(r"No changes were saved\.", re.IGNORECASE)),
    ("No changes were applied.", re.compile(r"No changes were applied\.", re.IGNORECASE)),
)

# Explicit allowlist of strings where Android Lint's PluralsCandidate is a known false positive
# (e.g. ordinal page numbers or invariable percentage/selection ratios).
APPROVED_PLURALS_CANDIDATE_IGNORES: frozenset[str] = frozenset(
    {
        "editor_pages_selected_of_total",
        "components_selected_count",
        "search_indexing_library_progress",
        "feedback_progress_percent_cd",
        "scanner_page_deleted",
        "tools_page_preview_cd",
        "crop_batch_applied_odd",
        "crop_batch_applied_even",
        "tools_page_preview_pane_title",
    }
)
TOOLS_IGNORE_ATTR = "{http://schemas.android.com/tools}ignore"


def strip_comments_preserve_lines(source: str) -> str:
    """Replace // and /* */ comments with spaces while preserving newlines and strings.

    Lines containing 'string-guardrail-ignore' are blanked out completely.
    """
    out: list[str] = []
    i = 0
    n = len(source)
    in_string = False
    in_triple_string = False
    in_line_comment = False
    in_block_comment = False
    escaped = False

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        if in_line_comment:
            if ch == "\n":
                in_line_comment = False
                out.append("\n")
            else:
                out.append(" ")
            i += 1
            continue

        if in_block_comment:
            if ch == "*" and nxt == "/":
                in_block_comment = False
                out.append("  ")
                i += 2
            elif ch == "\n":
                out.append("\n")
                i += 1
            else:
                out.append(" ")
                i += 1
            continue

        if in_triple_string:
            if source[i : i + 3] == '"""':
                in_triple_string = False
                out.append('"""')
                i += 3
            else:
                out.append(ch)
                i += 1
            continue

        if in_string:
            out.append(ch)
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
            continue

        # Not in string or comment
        if ch == "/" and nxt == "/":
            in_line_comment = True
            out.append("  ")
            i += 2
            continue
        if ch == "/" and nxt == "*":
            in_block_comment = True
            out.append("  ")
            i += 2
            continue
        if source[i : i + 3] == '"""':
            in_triple_string = True
            out.append('"""')
            i += 3
            continue
        if ch == '"':
            in_string = True
            out.append(ch)
            i += 1
            continue

        out.append(ch)
        i += 1

    cleaned_lines = "".join(out).splitlines(keepends=True)
    raw_lines = source.splitlines(keepends=True)
    for idx, raw_line in enumerate(raw_lines):
        if "string-guardrail-ignore" in raw_line and idx < len(cleaned_lines):
            cleaned_lines[idx] = "\n" if raw_line.endswith("\n") else ""
    return "".join(cleaned_lines)


def _extract_balanced_parens(text: str, open_idx: int) -> tuple[str, int] | None:
    """Given index of '(', return (inside_content, close_idx) respecting strings and nesting."""
    depth = 0
    in_string = False
    in_triple = False
    escaped = False
    i = open_idx
    n = len(text)

    while i < n:
        ch = text[i]
        if in_triple:
            if text[i : i + 3] == '"""':
                in_triple = False
                i += 3
            else:
                i += 1
            continue
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
            continue

        if text[i : i + 3] == '"""':
            in_triple = True
            i += 3
            continue
        if ch == '"':
            in_string = True
            i += 1
            continue
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return text[open_idx + 1 : i], i
        i += 1
    return None


def _split_top_level_args(args_src: str) -> list[tuple[str, int]]:
    """Split a Kotlin argument list by top-level commas, returning (arg_text, start_offset)."""
    args: list[tuple[str, int]] = []
    paren = 0
    brace = 0
    bracket = 0
    in_string = False
    in_triple = False
    escaped = False
    start = 0
    i = 0
    n = len(args_src)

    while i < n:
        ch = args_src[i]
        if in_triple:
            if args_src[i : i + 3] == '"""':
                in_triple = False
                i += 3
            else:
                i += 1
            continue
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
            continue

        if args_src[i : i + 3] == '"""':
            in_triple = True
            i += 3
            continue
        if ch == '"':
            in_string = True
            i += 1
            continue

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
        elif ch == "," and paren == 0 and brace == 0 and bracket == 0:
            args.append((args_src[start:i], start))
            start = i + 1
        i += 1

    if start <= n:
        tail = args_src[start:]
        if tail.strip():
            args.append((tail, start))
    return args


def _find_top_level_string_literals(expr: str) -> list[tuple[str, int]]:
    """Find string literals at paren-depth 0 in a Kotlin expression.

    Literals inside nested function calls (e.g. `doc.name.removeSuffix(".pdf")`)
    are at paren-depth >= 1 and are ignored.
    """
    literals: list[tuple[str, int]] = []
    paren = 0
    i = 0
    n = len(expr)

    while i < n:
        ch = expr[i]
        if ch == "(":
            paren += 1
            i += 1
            continue
        if ch == ")":
            paren = max(0, paren - 1)
            i += 1
            continue
        if expr[i : i + 3] == '"""':
            end = expr.find('"""', i + 3)
            if end == -1:
                break
            if paren == 0:
                literals.append((expr[i + 3 : end], i))
            i = end + 3
            continue
        if ch == '"':
            j = i + 1
            escaped = False
            while j < n:
                c = expr[j]
                if escaped:
                    escaped = False
                elif c == "\\":
                    escaped = True
                elif c == '"':
                    break
                j += 1
            if j < n and paren == 0:
                literals.append((expr[i + 1 : j], i))
            i = j + 1
            continue
        i += 1
    return literals


def _literal_has_english_words(literal: str) -> bool:
    """Return True if literal (with Kotlin interpolations removed) has >= 2 ASCII letters."""
    without_interp = INTERPOLATION_RE.sub("", literal)
    # Remove common escape sequences like \n, \t, \uXXXX
    without_escapes = re.sub(r"\\u[0-9a-fA-F]{4}|\\.", "", without_interp)
    return bool(re.search(r"[A-Za-z]{2,}", without_escapes))


def _extract_assignment_rhs(text: str, start: int) -> str:
    """Extract the right-hand side expression of a Kotlin named argument or assignment."""
    paren = 0
    brace = 0
    bracket = 0
    in_string = False
    in_triple = False
    escaped = False
    i = start
    n = len(text)

    while i < n:
        ch = text[i]
        if in_triple:
            if text[i : i + 3] == '"""':
                in_triple = False
                i += 3
            else:
                i += 1
            continue
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            i += 1
            continue

        if text[i : i + 3] == '"""':
            in_triple = True
            i += 3
            continue
        if ch == '"':
            in_string = True
            i += 1
            continue

        if ch == "(":
            paren += 1
        elif ch == ")":
            if paren == 0 and brace == 0 and bracket == 0:
                break
            paren = max(0, paren - 1)
        elif ch == "{":
            brace += 1
        elif ch == "}":
            if brace == 0 and paren == 0 and bracket == 0:
                break
            brace = max(0, brace - 1)
        elif ch == "[":
            bracket += 1
        elif ch == "]":
            if bracket == 0 and paren == 0 and brace == 0:
                break
            bracket = max(0, bracket - 1)
        elif ch == "," and paren == 0 and brace == 0 and bracket == 0:
            break
        elif ch == "\n" and paren == 0 and brace == 0 and bracket == 0:
            rest = text[i + 1 :].lstrip(" \t")
            if text[start:i].strip() and not re.match(r"^(?:else\b|\?:|\+|\.)", rest):
                break
        i += 1

    return text[start:i]


def check_kotlin_source(rel_path: str, source: str) -> list[str]:
    """Check a single Kotlin source string and return a list of error messages."""
    errors: list[str] = []
    cleaned = strip_comments_preserve_lines(source)

    def lineno_at(offset: int) -> int:
        return cleaned.count("\n", 0, offset) + 1

    # 1. Hardcoded Compose Text(...) literals (only in files importing Compose Material3 Text).
    if COMPOSE_TEXT_IMPORT_RE.search(cleaned):
        for match in TEXT_CALL_RE.finditer(cleaned):
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            args = _split_top_level_args(args_src)
            if not args:
                continue

            # Locate `text = ...` named arg, or fall back to first positional arg.
            target_arg: tuple[str, int] | None = None
            for arg_text, arg_off in args:
                stripped_arg = arg_text.lstrip()
                if re.match(r"^text\s*=", stripped_arg):
                    eq_idx = arg_text.index("=")
                    target_arg = (arg_text[eq_idx + 1 :], args_base + arg_off + eq_idx + 1)
                    break
            if target_arg is None:
                first_text, first_off = args[0]
                if not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", first_text):
                    target_arg = (first_text, args_base + first_off)

            if target_arg is None:
                continue

            expr_text, expr_base = target_arg
            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded Compose Text literal "{preview}" — '
                        "use stringResource(...) or pluralStringResource(...)"
                    )

    # 2. Hardcoded showSnackbar(...) literals (message and actionLabel).
    snackbar_spans: list[tuple[int, int]] = []
    for match in SNACKBAR_CALL_RE.finditer(cleaned):
        open_paren = match.end() - 1
        extracted = _extract_balanced_parens(cleaned, open_paren)
        if extracted is None:
            continue
        args_src, close_paren = extracted
        snackbar_spans.append((open_paren, close_paren))
        args_base = open_paren + 1
        args = _split_top_level_args(args_src)
        for idx, (arg_text, arg_off) in enumerate(args):
            stripped_arg = arg_text.lstrip()
            named_match = re.match(r"^(message|actionLabel)\s*=", stripped_arg)
            if named_match:
                param_name = named_match.group(1)
                eq_idx = arg_text.index("=")
                expr_text = arg_text[eq_idx + 1 :]
                expr_base = args_base + arg_off + eq_idx + 1
            elif idx == 0 and not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", arg_text):
                param_name = "message"
                expr_text = arg_text
                expr_base = args_base + arg_off
            else:
                continue

            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded showSnackbar {param_name} literal "{preview}" — '
                        "use string resources (context.getString(...) / stringResource(...))"
                    )

    # 2b. Hardcoded notify(...) / onError(...) / latestOnError(...) literals.
    for match in NOTIFY_OR_ERROR_CALL_RE.finditer(cleaned):
        prefix = cleaned[max(0, match.start() - 16) : match.start()]
        if re.search(r"\bfun\s+$", prefix):
            continue
        call_name = match.group(1)
        open_paren = match.end() - 1
        extracted = _extract_balanced_parens(cleaned, open_paren)
        if extracted is None:
            continue
        args_src, close_paren = extracted
        snackbar_spans.append((open_paren, close_paren))
        args_base = open_paren + 1
        args = _split_top_level_args(args_src)
        for idx, (arg_text, arg_off) in enumerate(args):
            stripped_arg = arg_text.lstrip()
            named_match = re.match(
                r"^(message|actionLabel|postSystemNotificationTitle|error)\s*=",
                stripped_arg,
            )
            if named_match:
                param_name = named_match.group(1)
                eq_idx = arg_text.index("=")
                expr_text = arg_text[eq_idx + 1 :]
                expr_base = args_base + arg_off + eq_idx + 1
            elif idx == 0 and not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", arg_text):
                param_name = "message"
                expr_text = arg_text
                expr_base = args_base + arg_off
            else:
                continue

            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded {call_name} {param_name} literal "{preview}" — '
                        "use string resources (UiText.StringResource(...) / context.getString(...) / stringResource(...))"
                    )

    # 2c. Hardcoded withBusy(...) / withBusyBlocking(...) status literals.
    for match in WITH_BUSY_CALL_RE.finditer(cleaned):
        prefix = cleaned[max(0, match.start() - 32) : match.start()]
        if re.search(r"\bfun\s+(?:<[^>]+>\s+)?$", prefix):
            continue
        call_name = match.group(1)
        open_paren = match.end() - 1
        extracted = _extract_balanced_parens(cleaned, open_paren)
        if extracted is None:
            continue
        args_src, _ = extracted
        args_base = open_paren + 1
        args = _split_top_level_args(args_src)
        for idx, (arg_text, arg_off) in enumerate(args):
            stripped_arg = arg_text.lstrip()
            if re.match(r"^status\s*=", stripped_arg):
                eq_idx = arg_text.index("=")
                expr_text = arg_text[eq_idx + 1 :]
                expr_base = args_base + arg_off + eq_idx + 1
            elif idx == 0 and not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", arg_text):
                expr_text = arg_text
                expr_base = args_base + arg_off
            else:
                continue

            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded {call_name} status literal "{preview}" — '
                        "use string resources (context.getString(...) / resources.getQuantityString(...))"
                    )

    # 3. Hardcoded contentDescription, stateDescription, onClickLabel, named UI parameters
    # (title, subtitle, placeholder, actionLabel, statusLabel), onClick(label = ...), and
    # CustomAccessibilityAction(...) labels in Compose files.
    if COMPOSE_IMPORT_RE.search(cleaned):
        for match in NAMED_UI_PARAM_RE.finditer(cleaned):
            # Avoid duplicate reports for showSnackbar(actionLabel = "...").
            if any(start <= match.start() <= end for start, end in snackbar_spans):
                continue
            prefix = cleaned[max(0, match.start() - 20) : match.start()]
            if re.search(r"\b(?:val|var)\s+$", prefix):
                continue

            param_name = match.group(1) or match.group(2)
            expr_base = match.end()
            expr_text = _extract_assignment_rhs(cleaned, expr_base)
            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded Compose {param_name} literal "{preview}" — '
                        "use stringResource(...) or @StringRes"
                    )

        for match in ICON_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 16) : match.start()]
            if re.search(r"\bfun\s+$", prefix):
                continue
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            args = _split_top_level_args(args_src)
            if len(args) < 2:
                continue
            second_text, second_off = args[1]
            # Named `contentDescription = ...` is already checked by NAMED_UI_PARAM_RE.
            if re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", second_text):
                continue
            expr_base = args_base + second_off
            for literal, lit_off in _find_top_level_string_literals(second_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded Compose Icon contentDescription literal "{preview}" — '
                        "use stringResource(...) or null"
                    )

        for match in SEMANTICS_ON_CLICK_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 16) : match.start()]
            if re.search(r"\bfun\s+$", prefix):
                continue
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            for arg_text, arg_off in _split_top_level_args(args_src):
                stripped_arg = arg_text.lstrip()
                if re.match(r"^label\s*=", stripped_arg):
                    eq_idx = arg_text.index("=")
                    expr_text = arg_text[eq_idx + 1 :]
                    expr_base = args_base + arg_off + eq_idx + 1
                    for literal, lit_off in _find_top_level_string_literals(expr_text):
                        if _literal_has_english_words(literal):
                            line_no = lineno_at(expr_base + lit_off)
                            preview = literal.replace("\n", "\\n")
                            errors.append(
                                f'{rel_path}:{line_no}: Hardcoded Compose onClick(label) literal "{preview}" — '
                                "use stringResource(...) or @StringRes"
                            )
                    break

        for match in CUSTOM_A11Y_ACTION_CALL_RE.finditer(cleaned):
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            args = _split_top_level_args(args_src)
            if not args:
                continue
            target_arg: tuple[str, int] | None = None
            for arg_text, arg_off in args:
                stripped_arg = arg_text.lstrip()
                if re.match(r"^label\s*=", stripped_arg):
                    eq_idx = arg_text.index("=")
                    target_arg = (arg_text[eq_idx + 1 :], args_base + arg_off + eq_idx + 1)
                    break
            if target_arg is None:
                first_text, first_off = args[0]
                if not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", first_text):
                    target_arg = (first_text, args_base + first_off)
            if target_arg is None:
                continue
            expr_text, expr_base = target_arg
            for literal, lit_off in _find_top_level_string_literals(expr_text):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(expr_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded Compose CustomAccessibilityAction label literal "{preview}" — '
                        "use stringResource(...) or @StringRes"
                    )

        for match in UI_LABEL_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 16) : match.start()]
            if re.search(r"\bfun\s+$", prefix):
                continue
            composable_name = match.group(1)
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            for arg_text, arg_off in _split_top_level_args(args_src):
                stripped_arg = arg_text.lstrip()
                if re.match(r"^label\s*=", stripped_arg):
                    eq_idx = arg_text.index("=")
                    expr_text = arg_text[eq_idx + 1 :]
                    expr_base = args_base + arg_off + eq_idx + 1
                    for literal, lit_off in _find_top_level_string_literals(expr_text):
                        if _literal_has_english_words(literal):
                            line_no = lineno_at(expr_base + lit_off)
                            preview = literal.replace("\n", "\\n")
                            errors.append(
                                f'{rel_path}:{line_no}: Hardcoded Compose {composable_name}(label) literal "{preview}" — '
                                "use stringResource(...) or @StringRes"
                            )
                    break

        for match in CONNECTED_BUTTON_GROUP_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 16) : match.start()]
            if re.search(r"\bfun\s+$", prefix):
                continue
            open_paren = match.end() - 1
            extracted = _extract_balanced_parens(cleaned, open_paren)
            if extracted is None:
                continue
            args_src, _ = extracted
            args_base = open_paren + 1
            args = _split_top_level_args(args_src)
            if not args:
                continue
            options_arg: tuple[str, int] | None = None
            for arg_text, arg_off in args:
                stripped_arg = arg_text.lstrip()
                if re.match(r"^options\s*=", stripped_arg):
                    eq_idx = arg_text.index("=")
                    options_arg = (arg_text[eq_idx + 1 :], args_base + arg_off + eq_idx + 1)
                    break
            if options_arg is None:
                first_text, first_off = args[0]
                if not re.match(r"^\s*[A-Za-z_][A-Za-z0-9_]*\s*=", first_text):
                    options_arg = (first_text, args_base + first_off)
            if options_arg is None:
                continue
            expr_text, expr_base = options_arg
            list_match = LIST_OF_CALL_RE.search(expr_text)
            if list_match is None:
                continue
            list_open = list_match.end() - 1
            list_extracted = _extract_balanced_parens(expr_text, list_open)
            if list_extracted is None:
                continue
            list_args_src, _ = list_extracted
            list_args_base = expr_base + list_open + 1
            for literal, lit_off in _find_top_level_string_literals(list_args_src):
                if _literal_has_english_words(literal):
                    line_no = lineno_at(list_args_base + lit_off)
                    preview = literal.replace("\n", "\\n")
                    errors.append(
                        f'{rel_path}:{line_no}: Hardcoded Compose ConnectedButtonGroup(options) literal "{preview}" — '
                        "use stringResource(...) or @StringRes"
                    )

    # 4. Inline English plural branches.
    for match in INLINE_PLURAL_BRANCH_RE.finditer(cleaned):
        line_no = lineno_at(match.start())
        errors.append(
            f"{rel_path}:{line_no}: Inline English plural branch detected — "
            "use Android <plurals> / UiText.PluralResource"
        )

    # 5. "(s)" / "(es)" plural hacks in string literals.
    for match in PAREN_S_PLURAL_RE.finditer(cleaned):
        line_no = lineno_at(match.start())
        errors.append(
            f"{rel_path}:{line_no}: '(s)'/'(es)' plural suffix detected in string literal — "
            "use Android <plurals> / UiText.PluralResource"
        )

    return errors


def check_kotlin_files(kotlin_root: pathlib.Path = DEFAULT_KOTLIN_ROOT) -> tuple[list[str], int]:
    errors: list[str] = []
    if not kotlin_root.is_dir():
        return [f"{kotlin_root}:1: Kotlin source directory not found"], 0

    kt_files = sorted(kotlin_root.rglob("*.kt"))
    for path in kt_files:
        try:
            rel_path = str(path.relative_to(REPO_ROOT))
        except ValueError:
            rel_path = str(path)
        source = path.read_text(encoding="utf-8")
        errors.extend(check_kotlin_source(rel_path, source))

    return errors, len(kt_files)


def check_strings_xml(strings_xml: pathlib.Path = DEFAULT_STRINGS_XML) -> list[str]:
    errors: list[str] = []
    try:
        rel_xml = str(strings_xml.relative_to(REPO_ROOT))
    except ValueError:
        rel_xml = str(strings_xml)

    if not strings_xml.is_file():
        return [f"{rel_xml}:1: strings.xml not found"]

    raw_text = strings_xml.read_text(encoding="utf-8")

    # Reject internal Phase / Batch milestone comments in strings.xml.
    for comment_match in XML_COMMENT_RE.finditer(raw_text):
        comment_body = comment_match.group(1)
        if PHASE_OR_BATCH_COMMENT_RE.search(comment_body):
            line_no = raw_text.count("\n", 0, comment_match.start()) + 1
            preview = " ".join(comment_body.strip().split())
            errors.append(
                f'{rel_xml}:{line_no}: Internal Phase/Batch comment "{preview}" is not allowed in strings.xml'
            )

    try:
        tree = ET.parse(strings_xml)
    except ET.ParseError as exc:
        return [f"{rel_xml}:1: XML parse error: {exc}"]

    root = tree.getroot()
    seen_strings: set[str] = set()
    seen_plurals: set[str] = set()

    def validate_format_args(tag: str, name: str, text: str) -> None:
        # Remove escaped %% before checking format specifiers.
        cleaned = text.replace("%%", "")
        specs = FORMAT_SPEC_RE.findall(cleaned)
        if len(specs) > 1 and any(pos == "" for pos in specs):
            errors.append(
                f'{rel_xml}: <{tag} name="{name}"> has multiple format specifiers '
                "without explicit positional indices (e.g. %1$s)"
            )

    def validate_filler_phrases(tag: str, name: str, text: str) -> None:
        for phrase, pattern in FILLER_PHRASE_PATTERNS:
            if pattern.search(text):
                errors.append(
                    f'{rel_xml}: <{tag} name="{name}"> contains filler phrase "{phrase}"'
                )

    for child in root:
        if child.tag == "string":
            name = child.attrib.get("name", "")
            if name in seen_strings:
                errors.append(f'{rel_xml}: Duplicate <string name="{name}">')
            seen_strings.add(name)
            text = "".join(child.itertext())
            validate_format_args("string", name, text)
            validate_filler_phrases("string", name, text)
            ignore_attr = child.attrib.get(TOOLS_IGNORE_ATTR, "")
            ignore_tokens = {tok.strip() for tok in ignore_attr.split(",") if tok.strip()}
            if "PluralsCandidate" in ignore_tokens and name not in APPROVED_PLURALS_CANDIDATE_IGNORES:
                errors.append(
                    f'{rel_xml}: Unapproved tools:ignore="PluralsCandidate" on <string name="{name}"> — '
                    "convert to <plurals> or remove unnecessary suppression"
                )
        elif child.tag == "plurals":
            name = child.attrib.get("name", "")
            if name in seen_plurals:
                errors.append(f'{rel_xml}: Duplicate <plurals name="{name}">')
            seen_plurals.add(name)
            for item in child.findall("item"):
                qty = item.attrib.get("quantity", "?")
                text = "".join(item.itertext())
                validate_format_args(f"plurals:{qty}", name, text)
                validate_filler_phrases(f"plurals:{qty}", name, text)

    return errors


def main() -> int:
    kt_errors, kt_count = check_kotlin_files()
    xml_errors = check_strings_xml()
    errors = kt_errors + xml_errors
    if errors:
        print("Android string localization guardrail failed:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1
    print(
        f"Android string localization guardrail passed ({kt_count} Kotlin files + strings.xml checked)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
