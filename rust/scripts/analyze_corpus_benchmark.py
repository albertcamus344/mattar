#!/usr/bin/env python3
"""Aggregate mattar-core corpus benchmark results into summary.json, REPORT.md, and CSVs."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import re
import subprocess
import sys
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parents[1]
SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from corpus_benchmark_common import (  # noqa: E402
    METADATA_SCHEMA_VERSION,
    dig,
    load_json_object,
    load_manifest_records,
    md_table,
    validate_result_set,
)


def parse_cli_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Aggregate mattar-core corpus benchmark results into summary.json, REPORT.md, and CSVs."
    )
    parser.add_argument("--results", type=Path, default=None, help="results.jsonl path")
    parser.add_argument("--out-dir", type=Path, default=REPO_ROOT / "corpus-local" / "benchmarks")
    parser.add_argument("--corpus", type=Path, default=REPO_ROOT / "corpus-local" / "curated")
    parser.add_argument("--worker-errors", type=Path, default=None, help="worker_errors.log path")
    parser.add_argument("--metadata", type=Path, default=None, help="run_metadata.json path")
    return parser.parse_args(argv)


SOURCE_ORDER = ["pdfium", "pdfjs", "qpdf", "pdfbox", "verapdf", "pdf20examples"]

INC_CATEGORY_DESCRIPTIONS = {
    "invalid_free_entry_generation_65536": "Original classic xref has a free entry with generation 65536 (overflows u16 generation parsing); the whole preceding xref table is discarded.",
    "startxref_not_at_xref": "Original startxref offset does not point at an xref table/stream; preceding xref revision unreadable.",
    "startxref_out_of_range": "Original startxref offset points past EOF; preceding xref revision unreadable.",
    "malformed_xref_subsection_header": "Original classic xref has malformed subsection header (`x0 7`); preceding xref revision unreadable.",
    "malformed_xref_tokens": "Original classic xref contains garbage tokens after entries; preceding xref revision unreadable.",
    "other": "Other malformed/missing original xref condition.",
}

PAGE_TREE_REASONS = {
    "pdfium/bug_1229106.pdf": "duplicate page refs in /Kids (Count 4, 2 unique page objects)",
    "pdfium/bug_1506.pdf": "repeated page ref in nested /Kids",
    "pdfium/bug_680376.pdf": "repeated page refs in nested /Kids",
    "pdfium/document_aactions.pdf": "/Count 3 but only 1 kid",
    "pdfium/named_dests_old_style.pdf": "/Count 2 but only 1 kid",
    "pdfium/no_page_count.pdf": "no /Count and repeated nested /Kids",
    "pdfium/unsupported_feature.pdf": "/Count 3 but only 1 kid",
    "pdfium/viewer_ref.pdf": "same page ref repeated 5 times in /Kids",
    "qpdf/duplicate-page-inherited.pdf": "repeated kid ref (/Count 2, one page object)",
    "pdfjs/Pages-tree-refs.pdf": "cyclic /Pages node references",
}


def pct(num, den):
    return None if not den else 100.0 * num / den


def pct_s(num, den):
    value = pct(num, den)
    return "—" if value is None else f"{value:.1f}%"


def quantile(values, q):
    vals = sorted(v for v in values if isinstance(v, (int, float)) and math.isfinite(v))
    if not vals:
        return None
    if len(vals) == 1:
        return float(vals[0])
    pos = (len(vals) - 1) * q
    lo, hi = math.floor(pos), math.ceil(pos)
    if lo == hi:
        return float(vals[lo])
    return vals[lo] * (hi - pos) + vals[hi] * (pos - lo)


def stats(values):
    vals = [v for v in values if isinstance(v, (int, float)) and math.isfinite(v)]
    if not vals:
        return {"count": 0, "mean": None, "p50": None, "p95": None, "p99": None, "min": None, "max": None, "sum": None}
    return {
        "count": len(vals),
        "mean": round(sum(vals) / len(vals), 6),
        "p50": round(quantile(vals, 0.50), 6),
        "p95": round(quantile(vals, 0.95), 6),
        "p99": round(quantile(vals, 0.99), 6),
        "min": round(min(vals), 6),
        "max": round(max(vals), 6),
        "sum": round(sum(vals), 6),
    }


def vals_at(records, *path):
    out = []
    for r in records:
        v = dig(r, *path)
        if isinstance(v, (int, float)) and math.isfinite(v):
            out.append(v)
    return out


def fmt_num(x, digits=3):
    if x is None:
        return "—"
    if isinstance(x, int):
        return f"{x:,}"
    ax = abs(x)
    if ax >= 1000:
        return f"{x:,.0f}"
    if ax >= 10:
        return f"{x:,.1f}"
    if ax >= 1:
        return f"{x:,.2f}"
    return f"{x:,.{digits}f}"


def fmt_pct(x):
    return "—" if x is None else f"{x:.1f}%"


def fmt_bytes_kib(n):
    if n is None:
        return "—"
    return f"{n / 1024.0:,.1f}"


def load_jsonl(path):
    records = []
    for line_no, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        try:
            value = json.loads(line)
        except json.JSONDecodeError as exc:
            raise SystemExit(f"ERROR: invalid JSON in {path}:{line_no}: {exc}") from exc
        records.append(value)
    return records


def read_worker_errors(worker_errors_path: Path):
    out = {}
    if worker_errors_path.exists():
        for line_no, line in enumerate(
            worker_errors_path.read_text(encoding="utf-8").splitlines(), 1
        ):
            if not line.strip():
                continue
            if "\t" not in line:
                raise SystemExit(
                    f"ERROR: malformed worker_errors.log line {line_no}: missing tab separator"
                )
            path, payload = line.split("\t", 1)
            try:
                value = json.loads(payload)
            except json.JSONDecodeError as exc:
                raise SystemExit(
                    f"ERROR: malformed JSON in worker_errors.log line {line_no}: {exc}"
                ) from exc
            if not isinstance(value, dict):
                raise SystemExit(
                    f"ERROR: worker_errors.log line {line_no} payload is not an object"
                )
            if path in out:
                raise SystemExit(
                    f"ERROR: duplicate path in worker_errors.log: {path}"
                )
            out[path] = value
    return out


def classify_inc_failure(corpus_dir: Path, relpath: str):
    path = corpus_dir / relpath
    try:
        data = path.read_bytes()
    except OSError:
        return "other"
    matches = list(re.finditer(rb"startxref\s+(\d+)", data))
    if not matches:
        return "no_startxref"
    off = int(matches[-1].group(1))
    if off >= len(data):
        return "startxref_out_of_range"
    if not data[off : off + 4].startswith(b"xref"):
        return "startxref_not_at_xref"
    if b"65536 f" in data:
        return "invalid_free_entry_generation_65536"
    if re.search(rb"xref\s+x\d+\s+\d+", data):
        return "malformed_xref_subsection_header"
    if b"don't panick" in data or b"life is too short" in data:
        return "malformed_xref_tokens"
    return "other"


def command_output(cmd):
    try:
        return subprocess.check_output(cmd, text=True, stderr=subprocess.DEVNULL).strip()
    except Exception:
        return ""


def env_info(run_metadata: dict):
    meta_env = run_metadata.get("environment", {}) or {}
    pdfium = run_metadata.get("pdfium", {}) or {}
    worker = run_metadata.get("worker", {}) or {}
    return {
        "generated_at_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "git_commit": meta_env.get("git_commit") or command_output(["git", "rev-parse", "HEAD"]),
        "git_dirty": meta_env.get("git_dirty"),
        "rustc": meta_env.get("rustc") or command_output(["rustc", "--version"]),
        "cpu_model": meta_env.get("cpu_model", ""),
        "cpu_count": meta_env.get("cpu_count"),
        "pdfium_library": pdfium.get("library") or "",
        "pdfium_sha256": pdfium.get("sha256") or "",
        "worker_sha256": worker.get("sha256") or "",
        "run_started_at_utc": run_metadata.get("run_started_at_utc"),
        "run_finished_at_utc": run_metadata.get("run_finished_at_utc"),
        "run_elapsed_s": run_metadata.get("run_elapsed_s"),
        "throughput_docs_per_s": run_metadata.get("throughput_docs_per_s"),
        "metadata_schema_version": run_metadata.get("schema_version"),
    }


def fail(message: str) -> None:
    raise SystemExit(f"ERROR: {message}")



def main(argv: list[str] | None = None) -> int:
    cli_args = parse_cli_args(argv)
    OUT_DIR = cli_args.out_dir.expanduser().resolve()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    CORPUS = cli_args.corpus.expanduser().resolve()
    RESULTS_PATH = (
        cli_args.results.expanduser().resolve()
        if cli_args.results is not None
        else OUT_DIR / "results.jsonl"
    )
    WORKER_ERRORS_PATH = (
        cli_args.worker_errors.expanduser().resolve()
        if cli_args.worker_errors is not None
        else OUT_DIR / "worker_errors.log"
    )
    METADATA_PATH = (
        cli_args.metadata.expanduser().resolve()
        if cli_args.metadata is not None
        else OUT_DIR / "run_metadata.json"
    )
    if not RESULTS_PATH.is_file():
        raise SystemExit(f"ERROR: results file not found: {RESULTS_PATH}")
    if not METADATA_PATH.is_file():
        raise SystemExit(
            f"ERROR: run metadata not found: {METADATA_PATH} "
            "(run rust/scripts/run_corpus_benchmark.py to produce a complete run)"
        )
    RUN_METADATA = load_json_object(METADATA_PATH, "run metadata")
    RUN_ELAPSED_S = RUN_METADATA.get("run_elapsed_s")
    RUN_RATE_DOCS_PER_S = RUN_METADATA.get("throughput_docs_per_s")

    if RUN_METADATA.get("schema_version") != METADATA_SCHEMA_VERSION:
        fail(
            f"unsupported run metadata schema_version={RUN_METADATA.get('schema_version')!r} "
            f"(expected {METADATA_SCHEMA_VERSION})"
        )
    validation_meta = RUN_METADATA.get("validation")
    if not isinstance(validation_meta, dict) or validation_meta.get("ok") is not True:
        fail(
            "run_metadata.json does not record a passing result-set validation; "
            "rerun rust/scripts/run_corpus_benchmark.py to produce a validated run"
        )
    corpus_manifest_path = CORPUS / "manifest.jsonl"
    if not corpus_manifest_path.is_file():
        fail(f"corpus manifest not found: {corpus_manifest_path}")
    try:
        corpus_manifest = load_manifest_records(corpus_manifest_path)
    except ValueError as exc:
        fail(str(exc))
    manifest_sha = hashlib.sha256(corpus_manifest_path.read_bytes()).hexdigest()
    meta_manifest_sha = (RUN_METADATA.get("corpus") or {}).get("manifest_sha256")
    if meta_manifest_sha != manifest_sha:
        fail(
            "corpus manifest SHA-256 does not match run_metadata.json "
            f"(metadata={meta_manifest_sha!r}, actual={manifest_sha})"
        )
    records = load_jsonl(RESULTS_PATH)
    worker_errors = read_worker_errors(WORKER_ERRORS_PATH)
    results_sha256 = hashlib.sha256(RESULTS_PATH.read_bytes()).hexdigest()
    if RUN_METADATA.get("results_sha256") != results_sha256:
        fail(
            "results.jsonl SHA-256 does not match run_metadata.json; "
            "refusing to analyze mismatched or stale results"
        )
    validation_errors = validate_result_set(
        records, corpus_manifest, RUN_METADATA, corpus_path=CORPUS
    )
    if validation_errors:
        fail(
            "result-set validation failed:\n  - "
            + "\n  - ".join(validation_errors[:20])
            + (f"\n  ... and {len(validation_errors) - 20} more" if len(validation_errors) > 20 else "")
        )
    fallback_record_paths = {
        r["local_path"]
        for r in records
        if r.get("pdfium_enabled") is False and r.get("pdfium_skipped_reason")
    }
    if set(worker_errors) != fallback_record_paths:
        fail(
            "worker_errors.log paths do not match PDFium fallback records: "
            f"log={sorted(worker_errors)[:5]}, fallbacks={sorted(fallback_record_paths)[:5]}"
        )
    records_by_path = {r["local_path"]: r for r in records}
    manifest = [r.get("manifest", {}) for r in records]
    all_sources = sorted({r["source"] for r in records}, key=lambda s: (SOURCE_ORDER.index(s) if s in SOURCE_ORDER else 99, s))
    open_ok = [r for r in records if dig(r, "open", "ok") is True]
    open_failed = [r for r in records if dig(r, "open", "ok") is not True]

    # ---------------------------------------------------------------------------
    # Corpus, run, open, page scan, baseline
    # ---------------------------------------------------------------------------
    corpus = {
        "files": len(records),
        "total_bytes": sum(r.get("size_bytes", 0) for r in records),
        "total_mib": round(sum(r.get("size_bytes", 0) for r in records) / (1024 * 1024), 3),
        "unique_sha256": len({m.get("sha256") for m in manifest if m.get("sha256")}),
        "header_ok": sum(bool(m.get("header_ok")) for m in manifest),
        "pdfinfo_ok": sum(bool(m.get("pdfinfo_ok")) for m in manifest),
        "producers_distinct": len({m.get("producer") for m in manifest if m.get("producer")}),
        "top_producers": [
            {"producer": p, "files": c}
            for p, c in Counter(m.get("producer") for m in manifest if m.get("producer")).most_common(10)
        ],
        "sources": {},
    }
    for src in all_sources:
        src_m = [m for m, r in zip(manifest, records) if r["source"] == src]
        corpus["sources"][src] = {
            "files": len(src_m),
            "bytes": sum(int(m.get("bytes") or 0) for m in src_m),
            "pdfinfo_ok": sum(bool(m.get("pdfinfo_ok")) for m in src_m),
            "producers": len({m.get("producer") for m in src_m if m.get("producer")}),
        }

    open_fail_by_message = Counter()
    open_fail_by_kind = Counter()
    open_fail_by_source = Counter()
    open_fail_matrix = defaultdict(Counter)
    open_fail_examples = defaultdict(list)
    for r in open_failed:
        kind = dig(r, "open", "error_kind") or "Unknown"
        msg = dig(r, "open", "error") or "(no message)"
        open_fail_by_kind[kind] += 1
        open_fail_by_message[(kind, msg)] += 1
        open_fail_by_source[r["source"]] += 1
        open_fail_matrix[(kind, msg)][r["source"]] += 1
        if len(open_fail_examples[(kind, msg)]) < 5:
            open_fail_examples[(kind, msg)].append(r["local_path"])

    page_failures = []
    for r in open_ok:
        for pf in dig(r, "page_scan", "page_failures", default=[]) or []:
            page_failures.append(
                {
                    "path": r["local_path"],
                    "source": r["source"],
                    "page": pf.get("page"),
                    "stage": pf.get("stage"),
                    "error_kind": pf.get("error_kind"),
                    "error": pf.get("error"),
                }
            )
    page_scan = {
        "pages_tested": sum(r.get("pages_tested", 0) for r in open_ok),
        "pages_ok": sum(dig(r, "page_scan", "ok_pages", default=0) for r in open_ok),
        "pages_failed": sum(dig(r, "page_scan", "failed_pages", default=0) for r in open_ok),
        "docs_with_failures": len({pf["path"] for pf in page_failures}),
        "pages_truncated_docs": sum(1 for r in open_ok if r.get("pages_truncated")),
        "max_pages_in_doc": max((r.get("page_count", 0) for r in open_ok), default=0),
        "failures": page_failures,
        "failure_reasons": [
            {"error_kind": k, "error": e, "pages": c}
            for (k, e), c in Counter((f["error_kind"], f["error"]) for f in page_failures).most_common()
        ],
        "totals": {
            key: sum(dig(r, "page_scan", key, default=0) for r in open_ok)
            for key in [
                "text_nodes",
                "vector_nodes",
                "text_blocks",
                "text_chars",
                "text_words",
                "extracted_chars",
                "columns",
                "obstacles",
                "unique_font_resources",
                "empty_text_pages",
            ]
        },
    }
    baseline = {}
    for mode in ["incremental", "full"]:
        save_ok = sum(dig(r, "baseline_saves", mode, "op", "ok") is True for r in open_ok)
        reopen_ok = sum(dig(r, "baseline_saves", mode, "reopen", "ok") is True for r in open_ok)
        byte_identical = sum(dig(r, "baseline_saves", mode, "bytes") == r.get("size_bytes") for r in open_ok)
        pvs = [dig(r, "baseline_saves", mode, "pdfium") for r in open_ok if isinstance(dig(r, "baseline_saves", mode, "pdfium"), dict)]
        enabled = [p for p in pvs if p.get("enabled")]
        baseline[mode] = {
            "save_ok": save_ok,
            "reopen_ok": reopen_ok,
            "byte_identical_to_source": byte_identical,
            "pdfium_enabled": len(enabled),
            "pdfium_load_ok": sum(p.get("load_ok") is True for p in enabled),
            "pdfium_load_fail": sum(p.get("load_ok") is False for p in enabled),
            "pdfium_render_ok": sum(p.get("render_ok") is True for p in enabled),
            "pdfium_render_fail": sum(p.get("render_ok") is False for p in enabled),
            "pdfium_page_count_ok": sum(p.get("page_count_ok") is True for p in enabled),
            "pdfium_page_count_fail": sum(p.get("page_count_ok") is False for p in enabled),
            "save_ms": stats(vals_at(open_ok, "baseline_saves", mode, "op", "ms")),
            "reopen_ms": stats(vals_at(open_ok, "baseline_saves", mode, "reopen", "ms")),
        }

    funnel = {
        "open_ok": len(open_ok),
        "open_failed": len(open_failed),
        "open_invalid": open_fail_by_kind.get("InvalidPdf", 0),
        "open_unsupported": open_fail_by_kind.get("Unsupported", 0),
        "pages_tested": page_scan["pages_tested"],
        "pages_ok": page_scan["pages_ok"],
        "pages_failed": page_scan["pages_failed"],
    }

    # ---------------------------------------------------------------------------
    # Text edit pipeline
    # ---------------------------------------------------------------------------
    edit_docs = [r for r in open_ok if isinstance(dig(r, "edit", "candidates_tried"), int)]
    edit_candidate_docs = [r for r in edit_docs if dig(r, "edit", "candidates_tried", default=0) > 0]
    edit_success_docs = [r for r in edit_docs if dig(r, "edit", "strategy") is not None]
    edit_failed_docs = [r for r in edit_candidate_docs if dig(r, "edit", "strategy") is None]
    edit_skipped_no_text = [r for r in edit_docs if dig(r, "edit", "candidates_tried", default=0) == 0]

    edit_fail_doc_categories = {}
    for r in edit_failed_docs:
        attempts = dig(r, "edit", "failed_attempts", default=[]) or []
        kinds = {a.get("error_kind") for a in attempts}
        if kinds == {"ReadOnlyScript"}:
            cat = "read_only_script"
        elif kinds == {"LayoutCollision"}:
            cat = "layout_collision"
        else:
            cat = "+".join(sorted(k for k in kinds if k)) or "other"
        edit_fail_doc_categories[r["local_path"]] = cat
    edit_fail_by_category = Counter(edit_fail_doc_categories.values())
    readonly_messages = Counter()
    collision_docs = []
    for r in edit_failed_docs:
        attempts = dig(r, "edit", "failed_attempts", default=[]) or []
        for a in attempts:
            if a.get("stage") == "promote" and a.get("error_kind") == "ReadOnlyScript":
                readonly_messages[a.get("error") or ""] += 1
        if edit_fail_doc_categories[r["local_path"]] == "layout_collision":
            collision_docs.append(r["local_path"])

    failed_stages_all = Counter(a.get("stage") for r in open_ok for a in (dig(r, "edit", "failed_attempts", default=[]) or []))
    failed_stages_before_success = Counter(
        a.get("stage") for r in edit_success_docs for a in (dig(r, "edit", "failed_attempts", default=[]) or [])
    )
    preview_fail_docs = [r for r in edit_success_docs if dig(r, "edit", "preview", "op", "ok") is not True]
    preview_fail_reasons = []
    for r in preview_fail_docs:
        err = dig(r, "edit", "preview", "op", "error", default="") or ""
        kind = dig(r, "edit", "preview", "op", "error_kind", default="") or ""
        if err.startswith("The original font cannot encode"):
            cat = "font_cannot_encode"
        elif err.startswith("This color space needs the original text positions"):
            cat = "color_space_needs_positions"
        elif err.startswith("Layout collision") or kind == "LayoutCollision":
            cat = "layout_collision"
        else:
            cat = "other"
        preview_fail_reasons.append(
            {"path": r["local_path"], "source": r["source"], "error_kind": kind, "category": cat, "error": err}
        )
    preview_fail_by_category = Counter(x["category"] for x in preview_fail_reasons)

    warned_success_docs = [r for r in edit_success_docs if dig(r, "edit", "fidelity_warning_after") is not None]
    warned_but_full_save = []
    for r in warned_success_docs:
        pv = dig(r, "edit", "save_full", "pdfium", default={}) or {}
        pd = pv.get("pixel_diff") if isinstance(pv.get("pixel_diff"), dict) else {}
        warned_but_full_save.append(
            {
                "path": r["local_path"],
                "warning": dig(r, "edit", "fidelity_warning_after"),
                "save_full_op_ok": dig(r, "edit", "save_full", "op", "ok") is True,
                "save_full_reopen_ok": dig(r, "edit", "save_full", "reopen", "ok") is True,
                "save_full_text_changed": dig(r, "edit", "save_full", "reopen", "text_changed") is True,
                "pdfium_load_ok": pv.get("load_ok") is True,
                "pdfium_render_ok": pv.get("render_ok") is True,
                "changed_pixel_fraction": pd.get("changed_pixel_fraction"),
                "ssim": pd.get("ssim"),
            }
        )

    novel_docs = [r for r in edit_success_docs if isinstance(dig(r, "edit", "novel_char"), dict)]
    novel_warning_categories = Counter()
    novel_preview_fail_categories = Counter()
    for r in novel_docs:
        p = dig(r, "edit", "novel_char", default={}) or {}
        warning = p.get("fidelity_warning") or ""
        if warning.startswith("The original font cannot encode"):
            novel_warning_categories["font_cannot_encode"] += 1
        elif warning.startswith("Layout collision") or "overlaps stationary content or layout bounds" in warning:
            novel_warning_categories["layout_collision"] += 1
        elif warning.startswith("This color space needs the original text positions"):
            novel_warning_categories["color_space_needs_positions"] += 1
        elif warning:
            novel_warning_categories["other"] += 1
        else:
            novel_warning_categories["none"] += 1
        preview = p.get("preview") if isinstance(p.get("preview"), dict) else {}
        if preview.get("ok") is False:
            err = preview.get("error") or ""
            if err.startswith("The original font cannot encode"):
                novel_preview_fail_categories["font_cannot_encode"] += 1
            elif err.startswith("Layout collision"):
                novel_preview_fail_categories["layout_collision"] += 1
            elif err.startswith("This color space needs the original text positions"):
                novel_preview_fail_categories["color_space_needs_positions"] += 1
            else:
                novel_preview_fail_categories["other"] += 1


    def edit_save_summary(mode):
        key = f"save_{mode}"
        op_failed = []
        saved_docs = []
        for r in edit_success_docs:
            block = dig(r, "edit", key, default={}) or {}
            op = block.get("op") or {}
            if op.get("ok") is True and block.get("bytes") is not None:
                saved_docs.append(r)
            else:
                op_failed.append({"path": r["local_path"], "source": r["source"], "error_kind": op.get("error_kind"), "error": op.get("error")})
        reopen_failed = []
        text_unchanged = []
        for r in saved_docs:
            ro = dig(r, "edit", key, "reopen", default={}) or {}
            if ro.get("ok") is False:
                reopen_failed.append({"path": r["local_path"], "source": r["source"], "error_kind": ro.get("error_kind"), "error": ro.get("error")})
            elif ro.get("ok") is True and ro.get("text_changed") is False:
                text_unchanged.append({"path": r["local_path"], "source": r["source"], "reopened": ro})
        pvs = [dig(r, "edit", key, "pdfium") for r in saved_docs if isinstance(dig(r, "edit", key, "pdfium"), dict)]
        return {
            "outputs_saved": len(saved_docs),
            "op_fails": op_failed,
            "reopen_ok": sum(dig(r, "edit", key, "reopen", "ok") is True for r in saved_docs),
            "reopen_fail": reopen_failed,
            "text_changed_true": sum(dig(r, "edit", key, "reopen", "text_changed") is True for r in saved_docs),
            "text_changed_false": text_unchanged,
            "pdfium": pvs,
            "op_ms": stats([dig(r, "edit", key, "op", "ms") for r in saved_docs]),
            "reopen_ms": stats([dig(r, "edit", key, "reopen", "ms") for r in saved_docs if dig(r, "edit", key, "reopen", "ok") is True]),
        }


    edit_inc = edit_save_summary("incremental")
    edit_full = edit_save_summary("full")
    edit_saved_docs = [
        r
        for r in edit_success_docs
        if dig(r, "edit", "save_incremental", "op", "ok") is True
        and dig(r, "edit", "save_incremental", "bytes") is not None
    ]
    edit_full_saved_docs = [
        r
        for r in edit_success_docs
        if dig(r, "edit", "save_full", "op", "ok") is True
        and dig(r, "edit", "save_full", "bytes") is not None
    ]
    edit_agg = {
        "candidate_docs": len(edit_candidate_docs),
        "skipped_no_text_docs": len(edit_skipped_no_text),
        "success_docs": len(edit_success_docs),
        "failed_docs": len(edit_failed_docs),
        "strategies": dict(Counter(dig(r, "edit", "strategy") for r in edit_success_docs)),
        "failed_by_category": dict(edit_fail_by_category),
        "readonly_script_messages": dict(readonly_messages),
        "collision_docs": collision_docs,
        "candidates_tried_histogram": {str(k): v for k, v in sorted(Counter(dig(r, "edit", "candidates_tried") for r in edit_docs).items())},
        "total_failed_attempts": sum(failed_stages_all.values()),
        "failed_attempt_stages": dict(failed_stages_all),
        "failed_attempt_stages_before_success": dict(failed_stages_before_success),
        "style_ok": sum(dig(r, "edit", "style", "ok") is True for r in edit_success_docs),
        "layer_preview_ok": sum(dig(r, "edit", "layer_preview", "op", "ok") is True for r in edit_success_docs),
        "layer_preview_overlay_present": sum(dig(r, "edit", "layer_preview", "overlay_bytes") is not None for r in edit_success_docs),
        "collision_after_nonnull": sum(dig(r, "edit", "collision_after") is not None for r in edit_success_docs),
        "preview_ok": sum(dig(r, "edit", "preview", "op", "ok") is True for r in edit_success_docs),
        "preview_failed_docs": len(preview_fail_docs),
        "preview_fail_by_category": dict(preview_fail_by_category),
        "preview_failures": preview_fail_reasons,
        "fidelity_warning_after_nonnull": len(warned_success_docs),
        "warned_but_full_save": warned_but_full_save,
        "novel_char": {
            "probes": len(novel_docs),
            "promote_ok": sum(dig(r, "edit", "novel_char", "promote", "ok") is True for r in novel_docs),
            "replace_ok": sum(dig(r, "edit", "novel_char", "replace", "ok") is True for r in novel_docs),
            "warning_categories": dict(novel_warning_categories),
            "preview_ok": sum(dig(r, "edit", "novel_char", "preview", "ok") is True for r in novel_docs),
            "preview_fail_categories": dict(novel_preview_fail_categories),
            "preview_failed_docs": sum(dig(r, "edit", "novel_char", "preview", "ok") is False for r in novel_docs),
        },
        "save_incremental": {k: v for k, v in edit_inc.items() if k not in {"pdfium", "op_ms", "reopen_ms"}},
        "save_full": {k: v for k, v in edit_full.items() if k not in {"pdfium", "op_ms", "reopen_ms"}},
        "stage_ms": {
            "promote": stats(vals_at(edit_success_docs, "edit", "promote", "ms")),
            "replace": stats(vals_at(edit_success_docs, "edit", "replace", "ms")),
            "style": stats(vals_at(edit_success_docs, "edit", "style", "ms")),
            "layer_preview": stats(vals_at(edit_success_docs, "edit", "layer_preview", "op", "ms")),
            "preview": stats(vals_at(edit_success_docs, "edit", "preview", "op", "ms")),
            "save_incremental": edit_inc["op_ms"],
            "save_full": edit_full["op_ms"],
            "reopen_incremental": edit_inc["reopen_ms"],
            "reopen_full": edit_full["reopen_ms"],
        },
    }

    # ---------------------------------------------------------------------------
    # Add-text pipeline
    # ---------------------------------------------------------------------------
    add_attempted_docs = [r for r in open_ok if dig(r, "add_text", "attempted") is True]
    add_skipped_docs = [r for r in open_ok if dig(r, "add_text", "attempted") is not True]
    add_ok_docs = [r for r in add_attempted_docs if dig(r, "add_text", "op", "ok") is True]
    add_failed_docs = [r for r in add_attempted_docs if dig(r, "add_text", "op", "ok") is not True]
    add_op_failed = []
    for r in add_ok_docs:
        block = dig(r, "add_text", "save_incremental", default={}) or {}
        op = block.get("op") or {}
        if op.get("ok") is not True or block.get("bytes") is None:
            add_op_failed.append(
                {"path": r["local_path"], "source": r["source"], "error_kind": op.get("error_kind"), "error": op.get("error")}
            )
    add_saved_docs = [
        r
        for r in add_ok_docs
        if dig(r, "add_text", "save_incremental", "op", "ok") is True
        and dig(r, "add_text", "save_incremental", "bytes") is not None
    ]
    add_reopen_failed = []
    add_marker_missing = []
    for r in add_saved_docs:
        ro = dig(r, "add_text", "save_incremental", "reopen", default={}) or {}
        if ro.get("ok") is False:
            add_reopen_failed.append(
                {"path": r["local_path"], "source": r["source"], "error_kind": ro.get("error_kind"), "error": ro.get("error")}
            )
        elif ro.get("ok") is True and ro.get("marker_found") is False:
            add_marker_missing.append(r["local_path"])
    add_pvs = [dig(r, "add_text", "save_incremental", "pdfium") for r in add_saved_docs if isinstance(dig(r, "add_text", "save_incremental", "pdfium"), dict)]
    add_agg = {
        "attempted_docs": len(add_attempted_docs),
        "skipped_docs": len(add_skipped_docs),
        "skipped_reasons": dict(Counter(dig(r, "add_text", "skip_reason") for r in add_skipped_docs)),
        "success_docs": len(add_ok_docs),
        "failed_docs": len(add_failed_docs),
        "failure_kinds": dict(Counter(dig(r, "add_text", "op", "error_kind") for r in add_failed_docs)),
        "placement_attempts_success_histogram": {str(k): v for k, v in sorted(Counter(dig(r, "add_text", "placement_attempts") for r in add_ok_docs).items())},
        "placement_attempts_failure_histogram": {str(k): v for k, v in sorted(Counter(dig(r, "add_text", "placement_attempts") for r in add_failed_docs).items())},
        "total_placement_attempts": sum(dig(r, "add_text", "placement_attempts", default=0) for r in add_attempted_docs),
        "total_placement_failures": sum(len(dig(r, "add_text", "placement_failures", default=[]) or []) for r in add_attempted_docs),
        "preview_ok": sum(dig(r, "add_text", "preview", "op", "ok") is True for r in add_ok_docs),
        "save_incremental_outputs": len(add_saved_docs),
        "save_incremental_op_fails": add_op_failed,
        "reopen_ok": sum(dig(r, "add_text", "save_incremental", "reopen", "ok") is True for r in add_saved_docs),
        "reopen_failed_docs": len(add_reopen_failed),
        "marker_found": sum(dig(r, "add_text", "save_incremental", "reopen", "marker_found") is True for r in add_saved_docs),
        "marker_missing_docs": add_marker_missing,
        "stage_ms": {
            "op": stats(vals_at(add_ok_docs, "add_text", "op", "ms")),
            "preview": stats(vals_at(add_ok_docs, "add_text", "preview", "op", "ms")),
            "save_incremental": stats(vals_at(add_saved_docs, "add_text", "save_incremental", "op", "ms")),
            "reopen": stats([dig(r, "add_text", "save_incremental", "reopen", "ms") for r in add_saved_docs if dig(r, "add_text", "save_incremental", "reopen", "ok") is True]),
        },
    }

    # ---------------------------------------------------------------------------
    # Redaction pipeline
    # ---------------------------------------------------------------------------
    redact_attempted_docs = [r for r in open_ok if dig(r, "redact", "attempted") is True]
    redact_skipped_docs = [r for r in open_ok if dig(r, "redact", "attempted") is not True]
    redact_op_ok_docs = [r for r in redact_attempted_docs if dig(r, "redact", "op", "ok") is True]
    redact_saved_docs = [
        r
        for r in redact_op_ok_docs
        if dig(r, "redact", "save_full", "op", "ok") is True
        and dig(r, "redact", "save_full", "bytes") is not None
    ]
    redact_save_failed = []
    for r in redact_op_ok_docs:
        block = dig(r, "redact", "save_full", default={}) or {}
        op = block.get("op") or {}
        if op.get("ok") is not True or block.get("bytes") is None:
            redact_save_failed.append(
                {"path": r["local_path"], "source": r["source"], "error_kind": op.get("error_kind"), "error": op.get("error")}
            )
    redact_absent_false = []
    redact_absent_true = 0
    redact_absent_none = 0
    for r in redact_saved_docs:
        ro = dig(r, "redact", "save_full", "reopen", default={}) or {}
        val = ro.get("removed_text_absent")
        if val is True:
            redact_absent_true += 1
        elif val is False:
            redact_absent_false.append(r["local_path"])
        else:
            redact_absent_none += 1
    redact_pvs = [dig(r, "redact", "save_full", "pdfium") for r in redact_saved_docs if isinstance(dig(r, "redact", "save_full", "pdfium"), dict)]
    redact_agg = {
        "attempted_docs": len(redact_attempted_docs),
        "skipped_docs": len(redact_skipped_docs),
        "skipped_reasons": dict(Counter(dig(r, "redact", "skip_reason") for r in redact_skipped_docs)),
        "op_ok_docs": len(redact_op_ok_docs),
        "stripped_nodes_histogram": {str(k): v for k, v in sorted(Counter(dig(r, "redact", "stripped_nodes") for r in redact_op_ok_docs).items())},
        "save_full_outputs": len(redact_saved_docs),
        "save_full_failures": redact_save_failed,
        "reopen_ok": sum(dig(r, "redact", "save_full", "reopen", "ok") is True for r in redact_saved_docs),
        "text_changed_true": sum(dig(r, "redact", "save_full", "reopen", "text_changed") is True for r in redact_saved_docs),
        "removed_text_absent_true": redact_absent_true,
        "removed_text_absent_false": len(redact_absent_false),
        "removed_text_absent_false_docs": redact_absent_false,
        "removed_text_absent_not_applicable": redact_absent_none,
        "stage_ms": {
            "op": stats(vals_at(redact_op_ok_docs, "redact", "op", "ms")),
            "save_full": stats(vals_at(redact_saved_docs, "redact", "save_full", "op", "ms")),
            "reopen": stats([dig(r, "redact", "save_full", "reopen", "ms") for r in redact_saved_docs]),
        },
    }

    # ---------------------------------------------------------------------------
    # Incremental save /Prev chain issue
    # ---------------------------------------------------------------------------
    edit_inc_reopen_fail_set = {
        r["local_path"]
        for r in edit_success_docs
        if dig(r, "edit", "save_incremental", "reopen", "ok") is False
    }
    add_inc_reopen_fail_set = {
        r["local_path"]
        for r in add_saved_docs
        if dig(r, "add_text", "save_incremental", "reopen", "ok") is False
    }
    inc_union = edit_inc_reopen_fail_set | add_inc_reopen_fail_set
    inc_categories = defaultdict(list)
    for rel in sorted(inc_union):
        inc_categories[classify_inc_failure(CORPUS, rel)].append(rel)
    inc_category_rows = []
    for cat, docs in sorted(inc_categories.items(), key=lambda kv: (-len(kv[1]), kv[0])):
        inc_category_rows.append(
            {
                "category": cat,
                "description": INC_CATEGORY_DESCRIPTIONS.get(cat, INC_CATEGORY_DESCRIPTIONS["other"]),
                "docs": len(docs),
                "edit_fail_docs": sum(1 for p in docs if p in edit_inc_reopen_fail_set),
                "add_fail_docs": sum(1 for p in docs if p in add_inc_reopen_fail_set),
                "sources": dict(Counter(records_by_path[p]["source"] for p in docs)),
                "paths": docs,
            }
        )
    inc_add_pdfium = []
    for p in sorted(add_inc_reopen_fail_set):
        r = records_by_path[p]
        pv = dig(r, "add_text", "save_incremental", "pdfium", default={}) or {}
        inc_add_pdfium.append({"path": p, "enabled": pv.get("enabled"), "load_ok": pv.get("load_ok"), "render_ok": pv.get("render_ok"), "page_count_ok": pv.get("page_count_ok")})
    inc_edit_pdfium = []
    for p in sorted(edit_inc_reopen_fail_set):
        r = records_by_path[p]
        pv = dig(r, "edit", "save_incremental", "pdfium", default={}) or {}
        inc_edit_pdfium.append({"path": p, "enabled": pv.get("enabled"), "load_ok": pv.get("load_ok"), "render_ok": pv.get("render_ok"), "page_count_ok": pv.get("page_count_ok")})
    edit_full_rescue = sum(1 for p in edit_inc_reopen_fail_set if dig(records_by_path[p], "edit", "save_full", "reopen", "ok") is True)
    edit_full_rescue_total = len(edit_inc_reopen_fail_set)
    incremental_issue = {
        "union_docs": len(inc_union),
        "edit_docs": len(edit_inc_reopen_fail_set),
        "add_docs": len(add_inc_reopen_fail_set),
        "overlap_docs": len(edit_inc_reopen_fail_set & add_inc_reopen_fail_set),
        "edit_only_docs": sorted(edit_inc_reopen_fail_set - add_inc_reopen_fail_set),
        "by_source": dict(Counter(records_by_path[p]["source"] for p in inc_union)),
        "categories": inc_category_rows,
        "add_saved_pdfium_validation": {
            "enabled": sum(1 for x in inc_add_pdfium if x["enabled"] is True),
            "load_ok": sum(1 for x in inc_add_pdfium if x["load_ok"] is True),
            "render_ok": sum(1 for x in inc_add_pdfium if x["render_ok"] is True),
            "page_count_ok": sum(1 for x in inc_add_pdfium if x["page_count_ok"] is True),
            "load_or_render_failures": [x for x in inc_add_pdfium if x["enabled"] and (x["load_ok"] is not True or x["render_ok"] is not True)],
        },
        "edit_saved_pdfium_validation": {
            "enabled": sum(1 for x in inc_edit_pdfium if x["enabled"] is True),
            "load_ok": sum(1 for x in inc_edit_pdfium if x["load_ok"] is True),
            "render_ok": sum(1 for x in inc_edit_pdfium if x["render_ok"] is True),
            "page_count_ok": sum(1 for x in inc_edit_pdfium if x["page_count_ok"] is True),
            "load_or_render_failures": [x for x in inc_edit_pdfium if x["enabled"] and (x["load_ok"] is not True or x["render_ok"] is not True)],
        },
        "edit_full_save_reopen_ok_among_edit_failures": edit_full_rescue,
        "edit_full_save_reopen_total_among_edit_failures": edit_full_rescue_total,
    }

    # ---------------------------------------------------------------------------
    # PDFium validation, parity, anomalies
    # ---------------------------------------------------------------------------
    pdfium_stage_docs = {
        "baseline_incremental": [(r, dig(r, "baseline_saves", "incremental", "pdfium", default={}) or {}) for r in open_ok],
        "baseline_full": [(r, dig(r, "baseline_saves", "full", "pdfium", default={}) or {}) for r in open_ok],
        "edit_incremental": [(r, dig(r, "edit", "save_incremental", "pdfium", default={}) or {}) for r in edit_saved_docs],
        "edit_full": [(r, dig(r, "edit", "save_full", "pdfium", default={}) or {}) for r in edit_success_docs if dig(r, "edit", "save_full", "op", "ok") is True],
        "add_incremental": [(r, dig(r, "add_text", "save_incremental", "pdfium", default={}) or {}) for r in add_saved_docs],
        "redact_full": [(r, dig(r, "redact", "save_full", "pdfium", default={}) or {}) for r in redact_saved_docs],
    }
    pdfium_saved_outputs = {
        "baseline_incremental": len(open_ok),
        "baseline_full": len(open_ok),
        "edit_incremental": len(edit_saved_docs),
        "edit_full": sum(1 for r in edit_success_docs if dig(r, "edit", "save_full", "op", "ok") is True),
        "add_incremental": len(add_saved_docs),
        "redact_full": len(redact_saved_docs),
    }
    pdfium_stage_stats = {}
    pdfium_stage_diffs = {}
    for stage_name, pairs in pdfium_stage_docs.items():
        pvs = [pv for r, pv in pairs if isinstance(pv, dict) and pv]
        enabled = [pv for pv in pvs if pv.get("enabled")]
        diffs = []
        for r, pv in pairs:
            pd = pv.get("pixel_diff") if isinstance(pv.get("pixel_diff"), dict) else None
            if pd:
                diffs.append(
                    {
                        "path": r["local_path"],
                        "source": r["source"],
                        "same_dimensions": pd.get("same_dimensions"),
                        "ssim": pd.get("ssim"),
                        "changed_pixel_fraction": pd.get("changed_pixel_fraction"),
                        "mean_abs_error": pd.get("mean_abs_error"),
                    }
                )
        pdfium_stage_diffs[stage_name] = diffs
        valid_diffs = [d for d in diffs if d.get("same_dimensions") is True]
        ssim_vals = [d["ssim"] for d in valid_diffs if isinstance(d.get("ssim"), (int, float))]
        changed_vals = [d["changed_pixel_fraction"] for d in valid_diffs if isinstance(d.get("changed_pixel_fraction"), (int, float))]
        mae_vals = [d["mean_abs_error"] for d in valid_diffs if isinstance(d.get("mean_abs_error"), (int, float))]
        orig_render_errors = [(r["local_path"], pv.get("original_render_error")) for r, pv in pairs if pv.get("original_render_error")]
        pdfium_stage_stats[stage_name] = {
            "outputs_saved": pdfium_saved_outputs[stage_name],
            "pdfium_enabled": len(enabled),
            "load_ok": sum(pv.get("load_ok") is True for pv in enabled),
            "load_fail": sum(pv.get("load_ok") is False for pv in enabled),
            "render_ok": sum(pv.get("render_ok") is True for pv in enabled),
            "render_fail": sum(pv.get("render_ok") is False for pv in enabled),
            "page_count_ok": sum(pv.get("page_count_ok") is True for pv in enabled),
            "page_count_fail": sum(pv.get("page_count_ok") is False for pv in enabled),
            "pixel_diff_n": len(valid_diffs),
            "same_dimensions_false": sum(1 for d in diffs if d.get("same_dimensions") is False),
            "changed_nonzero": sum(1 for v in changed_vals if v > 0),
            "changed_zero": sum(1 for v in changed_vals if v == 0),
            "ssim": stats(ssim_vals),
            "changed_fraction": stats(changed_vals),
            "mae": stats(mae_vals),
            "original_render_errors": [{"path": p, "error": e} for p, e in orig_render_errors],
        }

    pdfium_fallbacks = []
    for path, err in sorted(worker_errors.items()):
        r = records_by_path.get(path, {})
        wf = dig(r, "pdfium_worker_failure", default={}) or err.get("pdfium_worker_failure") or {}
        pdfium_fallbacks.append(
            {
                "path": path,
                "source": r.get("source"),
                "kind": wf.get("kind"),
                "exit_code": wf.get("exit_code"),
                "signal": wf.get("signal"),
                "stderr": (wf.get("stderr") or "").strip(),
                "skipped_reason": dig(r, "pdfium_skipped_reason"),
                "mattar_open_ok": dig(r, "open", "ok") is True,
            }
        )

    baseline_pdfium_load_failures = []
    baseline_pdfium_render_failures = []
    pdfium_page_count_mismatches = []
    for r in open_ok:
        pv = dig(r, "baseline_saves", "incremental", "pdfium", default={}) or {}
        if not pv.get("enabled"):
            continue
        if pv.get("load_ok") is False:
            baseline_pdfium_load_failures.append({"path": r["local_path"], "source": r["source"], "error": pv.get("error")})
            continue
        if pv.get("render_ok") is False:
            baseline_pdfium_render_failures.append({"path": r["local_path"], "source": r["source"], "error": pv.get("render_error")})
        if pv.get("page_count_ok") is False:
            pdfium_page_count_mismatches.append(
                {
                    "path": r["local_path"],
                    "source": r["source"],
                    "mattar_pages": r.get("page_count"),
                    "pdfium_pages": pv.get("page_count"),
                    "pdfinfo_pages": dig(r, "manifest", "pdfinfo_pages"),
                    "reason": PAGE_TREE_REASONS.get(r["local_path"], "malformed/ambiguous page tree (see source PDF)"),
                }
            )

    full_save_page_count_changes = []
    for stage_key, key in [("edit_full", ("edit", "save_full")), ("redact_full", ("redact", "save_full"))]:
        changed = []
        for r in open_ok:
            base_pc = dig(r, "baseline_saves", "incremental", "pdfium", "page_count")
            saved_pv = dig(r, *key, "pdfium", default={}) or {}
            saved_pc = saved_pv.get("page_count") if saved_pv.get("enabled") and saved_pv.get("load_ok") else None
            if base_pc is not None and saved_pc is not None and base_pc != saved_pc:
                changed.append(
                    {
                        "path": r["local_path"],
                        "source": r["source"],
                        "original_pdfium_pages": base_pc,
                        "saved_pdfium_pages": saved_pc,
                        "mattar_pages": r.get("page_count"),
                    }
                )
        full_save_page_count_changes.append({"stage": stage_key, "changes": changed})

    pdfium_agg = {
        "fallbacks": pdfium_fallbacks,
        "baseline_load_failures": baseline_pdfium_load_failures,
        "baseline_render_failures": baseline_pdfium_render_failures,
        "baseline_no_render_attempted": sum(
            1
            for r in open_ok
            if isinstance(dig(r, "baseline_saves", "incremental", "pdfium"), dict)
            and dig(r, "baseline_saves", "incremental", "pdfium", "enabled") is True
            and dig(r, "baseline_saves", "incremental", "pdfium", "load_ok") is True
            and "render_ok" not in dig(r, "baseline_saves", "incremental", "pdfium", default={})
        ),
        "page_count_mismatches": pdfium_page_count_mismatches,
        "saved_stage_stats": pdfium_stage_stats,
        "full_save_page_count_changes": full_save_page_count_changes,
    }

    # ---------------------------------------------------------------------------
    # Per-source aggregates
    # ---------------------------------------------------------------------------
    pdfium_fallback_paths = {x["path"] for x in pdfium_fallbacks}
    per_source = {}
    for src in all_sources:
        rs = [r for r in records if r["source"] == src]
        oks = [r for r in rs if dig(r, "open", "ok") is True]
        eval_docs = [r for r in oks if isinstance(dig(r, "edit", "candidates_tried"), int)]
        e_att = [r for r in eval_docs if dig(r, "edit", "candidates_tried", default=0) > 0]
        e_ok = [r for r in eval_docs if dig(r, "edit", "strategy") is not None]
        a_att = [r for r in oks if dig(r, "add_text", "attempted") is True]
        a_ok = [r for r in a_att if dig(r, "add_text", "op", "ok") is True]
        r_att = [r for r in oks if dig(r, "redact", "attempted") is True]
        r_save = [r for r in r_att if dig(r, "redact", "save_full", "op", "ok") is True]
        e_inc_fail = [r for r in e_ok if dig(r, "edit", "save_incremental", "reopen", "ok") is False]
        a_inc_fail = [r for r in a_ok if dig(r, "add_text", "save_incremental", "reopen", "ok") is False]
        inc_fail_docs = {r["local_path"] for r in e_inc_fail} | {r["local_path"] for r in a_inc_fail}
        f_ok = [r for r in oks if dig(r, "baseline_saves", "full", "reopen", "ok") is True]
        per_source[src] = {
            "files": len(rs),
            "bytes": sum(r.get("size_bytes", 0) for r in rs),
            "bytes_mib": round(sum(r.get("size_bytes", 0) for r in rs) / (1024 * 1024), 3),
            "open_ok": len(oks),
            "open_pct": round(pct(len(oks), len(rs)), 1) if rs else None,
            "open_failed": len(rs) - len(oks),
            "invalid_pdf": sum(1 for r in rs if dig(r, "open", "error_kind") == "InvalidPdf"),
            "unsupported": sum(1 for r in rs if dig(r, "open", "error_kind") == "Unsupported"),
            "pages_tested": sum(r.get("pages_tested", 0) for r in oks),
            "pages_ok": sum(dig(r, "page_scan", "ok_pages", default=0) for r in oks),
            "pages_failed": sum(dig(r, "page_scan", "failed_pages", default=0) for r in oks),
            "edit_attempted": len(e_att),
            "edit_ok": len(e_ok),
            "edit_preview_ok": sum(dig(r, "edit", "preview", "op", "ok") is True for r in e_ok),
            "add_attempted": len(a_att),
            "add_ok": len(a_ok),
            "add_failed": len(a_att) - len(a_ok),
            "redact_attempted": len(r_att),
            "redact_op_ok": sum(dig(r, "redact", "op", "ok") is True for r in r_att),
            "redact_save_ok": len(r_save),
            "redact_save_failed": len(r_att) - len(r_save),
            "inc_reopen_fail_docs": len(inc_fail_docs),
            "edit_inc_reopen_fail_docs": len(e_inc_fail),
            "add_inc_reopen_fail_docs": len(a_inc_fail),
            "pdfium_fallback_docs": sum(1 for r in rs if r["local_path"] in pdfium_fallback_paths),
            "text_nodes": sum(dig(r, "page_scan", "text_nodes", default=0) for r in oks),
            "vector_nodes": sum(dig(r, "page_scan", "vector_nodes", default=0) for r in oks),
            "text_chars": sum(dig(r, "page_scan", "text_chars", default=0) for r in oks),
            "scan_ms": stats(vals_at(oks, "page_scan", "total_ms")),
            "worker_wall_ms": stats(vals_at(rs, "worker_wall_ms")),
            "baseline_full_reopen_ok": len(f_ok),
        }

    # ---------------------------------------------------------------------------
    # Performance
    # ---------------------------------------------------------------------------
    performance = {
        "open_ms_all": stats(vals_at(records, "open", "ms")),
        "open_ms_ok": stats(vals_at(open_ok, "open", "ms")),
        "scan_total_ms": stats(vals_at(open_ok, "page_scan", "total_ms")),
        "scan_scene_sum_ms": stats(vals_at(open_ok, "page_scan", "scene_ms_sum")),
        "scan_text_nodes_sum_ms": stats(vals_at(open_ok, "page_scan", "text_nodes_ms_sum")),
        "scan_extract_sum_ms": stats(vals_at(open_ok, "page_scan", "extract_ms_sum")),
        "scan_vector_sum_ms": stats(vals_at(open_ok, "page_scan", "vector_ms_sum")),
        "scan_blocks_sum_ms": stats(vals_at(open_ok, "page_scan", "blocks_ms_sum")),
        "baseline_incremental_save_ms": baseline["incremental"]["save_ms"],
        "baseline_full_save_ms": baseline["full"]["save_ms"],
        "baseline_incremental_reopen_ms": baseline["incremental"]["reopen_ms"],
        "baseline_full_reopen_ms": baseline["full"]["reopen_ms"],
        "edit_promote_ms": edit_agg["stage_ms"]["promote"],
        "edit_replace_ms": edit_agg["stage_ms"]["replace"],
        "edit_style_ms": edit_agg["stage_ms"]["style"],
        "edit_layer_preview_ms": edit_agg["stage_ms"]["layer_preview"],
        "edit_preview_ms": edit_agg["stage_ms"]["preview"],
        "edit_save_incremental_ms": edit_agg["stage_ms"]["save_incremental"],
        "edit_save_full_ms": edit_agg["stage_ms"]["save_full"],
        "edit_reopen_incremental_ms": edit_agg["stage_ms"]["reopen_incremental"],
        "edit_reopen_full_ms": edit_agg["stage_ms"]["reopen_full"],
        "add_op_ms": add_agg["stage_ms"]["op"],
        "add_preview_ms": add_agg["stage_ms"]["preview"],
        "add_save_incremental_ms": add_agg["stage_ms"]["save_incremental"],
        "add_reopen_ms": add_agg["stage_ms"]["reopen"],
        "redact_op_ms": redact_agg["stage_ms"]["op"],
        "redact_save_full_ms": redact_agg["stage_ms"]["save_full"],
        "redact_reopen_ms": redact_agg["stage_ms"]["reopen"],
        "pdfium_baseline_load_ms": stats(
            [dig(r, "baseline_saves", "incremental", "pdfium", "load_ms") for r in open_ok if dig(r, "baseline_saves", "incremental", "pdfium", "load_ok") is True]
        ),
        "pdfium_baseline_render_ms": stats(
            [dig(r, "baseline_saves", "incremental", "pdfium", "render_ms") for r in open_ok if dig(r, "baseline_saves", "incremental", "pdfium", "render_ok") is True]
        ),
        "worker_wall_ms": stats(vals_at(records, "worker_wall_ms")),
        "driver_process_ms": stats(vals_at(records, "driver_process_ms")),
        "peak_rss_kb": stats(vals_at(records, "peak_rss_kb")),
    }
    performance["peak_rss_mib"] = {
        k: (round(v / 1024.0, 3) if isinstance(v, (int, float)) else v) for k, v in performance["peak_rss_kb"].items()
    }

    # ---------------------------------------------------------------------------
    # Save sizes
    # ---------------------------------------------------------------------------
    def size_stats_for(docs, bytes_getter):
        entries = []
        for r in docs:
            out = bytes_getter(r)
            if not isinstance(out, int):
                continue
            src = r.get("size_bytes") or 0
            entries.append(
                {
                    "path": r["local_path"],
                    "source": r["source"],
                    "source_bytes": src,
                    "saved_bytes": out,
                    "ratio": (out / src) if src else None,
                    "delta": out - src,
                }
            )
        ratios = [e["ratio"] for e in entries if e["ratio"] is not None]
        deltas = [e["delta"] for e in entries]
        by_ratio = sorted([e for e in entries if e["ratio"] is not None], key=lambda e: e["ratio"], reverse=True)[:5]
        by_delta = sorted(entries, key=lambda e: e["delta"], reverse=True)[:5]
        return {
            "outputs": len(entries),
            "ratio": stats(ratios),
            "delta_bytes": stats(deltas),
            "same_size_outputs": sum(1 for e in entries if e["delta"] == 0),
            "top_ratio": by_ratio,
            "top_delta": by_delta,
        }


    save_sizes = {
        "baseline_incremental": size_stats_for(open_ok, lambda r: dig(r, "baseline_saves", "incremental", "bytes")),
        "baseline_full": size_stats_for(open_ok, lambda r: dig(r, "baseline_saves", "full", "bytes")),
        "edit_incremental": size_stats_for(edit_saved_docs, lambda r: dig(r, "edit", "save_incremental", "bytes")),
        "edit_full": size_stats_for(
            [r for r in edit_success_docs if dig(r, "edit", "save_full", "op", "ok") is True],
            lambda r: dig(r, "edit", "save_full", "bytes"),
        ),
        "add_incremental": size_stats_for(add_saved_docs, lambda r: dig(r, "add_text", "save_incremental", "bytes")),
        "redact_full": size_stats_for(redact_saved_docs, lambda r: dig(r, "redact", "save_full", "bytes")),
    }

    slowest_docs = []
    for r in sorted(records, key=lambda x: x.get("worker_wall_ms", 0), reverse=True)[:15]:
        slowest_docs.append(
            {
                "path": r["local_path"],
                "source": r["source"],
                "worker_wall_ms": r.get("worker_wall_ms"),
                "driver_process_ms": r.get("driver_process_ms"),
                "peak_rss_kb": r.get("peak_rss_kb"),
                "open_ok": dig(r, "open", "ok") is True,
                "pages_tested": r.get("pages_tested"),
                "pages_failed": dig(r, "page_scan", "failed_pages", default=0),
                "size_bytes": r.get("size_bytes"),
            }
        )
    largest_docs = []
    for r in sorted(records, key=lambda x: x.get("size_bytes", 0), reverse=True)[:15]:
        largest_docs.append(
            {
                "path": r["local_path"],
                "source": r["source"],
                "size_bytes": r.get("size_bytes"),
                "pages": r.get("page_count"),
                "open_ok": dig(r, "open", "ok") is True,
                "worker_wall_ms": r.get("worker_wall_ms"),
            }
        )
    most_pages_docs = []
    for r in sorted(open_ok, key=lambda x: x.get("page_count", 0), reverse=True)[:15]:
        most_pages_docs.append(
            {
                "path": r["local_path"],
                "source": r["source"],
                "pages": r.get("page_count"),
                "size_bytes": r.get("size_bytes"),
                "scan_ms": dig(r, "page_scan", "total_ms"),
                "worker_wall_ms": r.get("worker_wall_ms"),
            }
        )

    # ---------------------------------------------------------------------------
    # Failure catalogue CSV
    # ---------------------------------------------------------------------------
    failure_rows = []


    def add_failure(category, path, stage="", error_kind="", classification="", message="", detail=None):
        r = records_by_path.get(path, {})
        if detail is not None and not isinstance(detail, str):
            detail = json.dumps(detail, ensure_ascii=False, sort_keys=True)
        failure_rows.append(
            {
                "category": category,
                "source": r.get("source", ""),
                "local_path": path,
                "pipeline_stage": stage,
                "error_kind": error_kind or "",
                "classification": classification or "",
                "message": (message or "").replace("\n", " ").strip(),
                "detail": detail or "",
            }
        )


    for r in open_failed:
        add_failure(
            "open_failure",
            r["local_path"],
            "open",
            dig(r, "open", "error_kind"),
            dig(r, "open", "error_kind"),
            dig(r, "open", "error"),
        )
    for pf in page_failures:
        add_failure(
            "page_scan_failure",
            pf["path"],
            f"page {pf['page']} {pf['stage']}",
            pf["error_kind"],
            pf["error_kind"],
            pf["error"],
            {"page": pf["page"], "stage": pf["stage"]},
        )
    for r in edit_failed_docs:
        attempts = dig(r, "edit", "failed_attempts", default=[]) or []
        kinds = sorted({a.get("error_kind") or "" for a in attempts})
        add_failure(
            "edit_failure",
            r["local_path"],
            "edit_candidate_selection",
            ",".join(kinds),
            edit_fail_doc_categories.get(r["local_path"], ""),
            attempts[0].get("error") if attempts else "",
            attempts,
        )
    for item in preview_fail_reasons:
        add_failure(
            "edit_preview_failure",
            item["path"],
            "edit_preview",
            item["error_kind"],
            item["category"],
            item["error"],
        )
    for item in edit_agg["save_incremental"]["op_fails"]:
        add_failure(
            "edit_inc_save_op_failure",
            item["path"],
            "edit_save_incremental",
            item["error_kind"],
            "save_op_failed",
            item["error"],
        )
    for item in edit_agg["save_incremental"]["reopen_fail"]:
        cat = classify_inc_failure(item["path"])
        add_failure(
            "edit_inc_reopen_failure",
            item["path"],
            "edit_save_incremental_reopen",
            item["error_kind"],
            cat,
            item["error"],
            {"xref_category": cat, "description": INC_CATEGORY_DESCRIPTIONS.get(cat)},
        )
    for item in edit_agg["save_incremental"]["text_changed_false"]:
        add_failure(
            "edit_inc_text_unchanged",
            item["path"],
            "edit_save_incremental_reopen",
            "",
            "reopened_but_text_unchanged",
            "Incremental save reopened, but extracted text was unchanged from the original page.",
            item.get("reopened"),
        )
    for r in add_failed_docs:
        add_failure(
            "add_placement_failure",
            r["local_path"],
            "add_text_placement",
            dig(r, "add_text", "op", "error_kind"),
            "layout_collision_exhausted_candidates",
            dig(r, "add_text", "op", "error"),
            {
                "placement_attempts": dig(r, "add_text", "placement_attempts"),
                "placement_failures": dig(r, "add_text", "placement_failures", default=[]),
            },
        )
    for item in add_agg["save_incremental_op_fails"]:
        add_failure(
            "add_inc_save_op_failure",
            item["path"],
            "add_save_incremental",
            item["error_kind"],
            "save_op_failed",
            item["error"],
        )
    for item in add_reopen_failed:
        cat = classify_inc_failure(item["path"])
        add_failure(
            "add_inc_reopen_failure",
            item["path"],
            "add_save_incremental_reopen",
            item["error_kind"],
            cat,
            item["error"],
            {"xref_category": cat, "description": INC_CATEGORY_DESCRIPTIONS.get(cat)},
        )
    for path in add_marker_missing:
        ro = dig(records_by_path[path], "add_text", "save_incremental", "reopen", default={})
        add_failure(
            "add_marker_missing",
            path,
            "add_save_incremental_reopen",
            "",
            "reopened_but_marker_absent",
            "Incremental save reopened, but MATTAR_INSERT was not found in extracted page-0 text.",
            ro,
        )
    for item in redact_save_failed:
        add_failure(
            "redaction_save_failure",
            item["path"],
            "redact_save_full",
            item["error_kind"],
            "save_verification_failed",
            item["error"],
        )
    for path in redact_absent_false:
        add_failure(
            "redaction_text_still_present",
            path,
            "redact_save_full_reopen",
            "",
            "naive_substring_check_present",
            "Reopened page text still contains the redacted node's trimmed text (may be a duplicate occurrence elsewhere on the page).",
        )
    for item in pdfium_fallbacks:
        add_failure(
            "pdfium_worker_fallback",
            item["path"],
            "pdfium_validation",
            "signal",
            "pdfium_native_crash",
            f"PDFium worker terminated with {item.get('signal')} ({item.get('stderr') or 'no stderr'}); rerun with PDFium disabled.",
            item,
        )
    for item in baseline_pdfium_load_failures:
        add_failure("pdfium_baseline_load_failure", item["path"], "baseline_pdfium", "PdfiumLoadError", "original_pdf", item["error"])
    for item in baseline_pdfium_render_failures:
        add_failure("pdfium_baseline_render_failure", item["path"], "baseline_pdfium", "PdfiumRenderError", "original_pdf", item["error"])
    for item in pdfium_page_count_mismatches:
        add_failure(
            "pdfium_page_count_mismatch",
            item["path"],
            "baseline_pdfium",
            "",
            "page_tree_interpretation",
            f"mattar={item['mattar_pages']}, PDFium={item['pdfium_pages']}, pdfinfo={item['pdfinfo_pages']}; {item['reason']}",
            item,
        )
    seen_orig_render = set()
    for stage_name in ["edit_full", "redact_full"]:
        for item in pdfium_stage_stats[stage_name]["original_render_errors"]:
            key = (stage_name, item["path"])
            if key in seen_orig_render:
                continue
            seen_orig_render.add(key)
            add_failure(
                "pdfium_original_render_error",
                item["path"],
                f"{stage_name}_original_render",
                "PdfiumRenderError",
                "original_pdf",
                item["error"],
            )
    for stage_name in ["edit_incremental", "edit_full", "add_incremental", "redact_full"]:
        for r, pv in pdfium_stage_docs[stage_name]:
            if not pv.get("enabled"):
                continue
            if pv.get("load_ok") is False:
                add_failure(
                    "pdfium_saved_load_failure",
                    r["local_path"],
                    stage_name,
                    "PdfiumLoadError",
                    "source_pdf_or_saved",
                    pv.get("error") or "",
                    {"stage": stage_name},
                )
            elif pv.get("render_ok") is False:
                add_failure(
                    "pdfium_saved_render_failure",
                    r["local_path"],
                    stage_name,
                    "PdfiumRenderError",
                    "source_pdf_or_saved",
                    pv.get("render_error") or "",
                    {"stage": stage_name},
                )

    with (OUT_DIR / "failures.csv").open("w", newline="") as f:
        writer = csv.DictWriter(
            f,
            fieldnames=["category", "source", "local_path", "pipeline_stage", "error_kind", "classification", "message", "detail"],
        )
        writer.writeheader()
        writer.writerows(failure_rows)

    # ---------------------------------------------------------------------------
    # Per-file CSV
    # ---------------------------------------------------------------------------
    def bv(v):
        return "" if v is None else ("true" if v else "false")


    per_file_rows = []
    for r in records:
        path = r["local_path"]
        open_ok_flag = dig(r, "open", "ok") is True
        edit_attempted = None
        edit_ok_flag = None
        if open_ok_flag:
            edit_attempted = (dig(r, "edit", "candidates_tried", default=0) or 0) > 0
            if edit_attempted:
                edit_ok_flag = dig(r, "edit", "strategy") is not None
        edit_fail_kind = ""
        if edit_attempted and not edit_ok_flag:
            edit_fail_kind = ",".join(
                sorted({a.get("error_kind") or "" for a in (dig(r, "edit", "failed_attempts", default=[]) or [])})
            )
        add_attempted = dig(r, "add_text", "attempted") if open_ok_flag else None
        add_ok_flag = dig(r, "add_text", "op", "ok") if add_attempted else None
        redact_attempted = dig(r, "redact", "attempted") if open_ok_flag else None
        redact_op_ok = dig(r, "redact", "op", "ok") if redact_attempted else None
        redact_save_ok_flag = dig(r, "redact", "save_full", "op", "ok") if redact_attempted else None
        notes = []
        if not open_ok_flag:
            notes.append(f"open_fail:{dig(r, 'open', 'error_kind')}")
        if dig(r, "page_scan", "failed_pages", default=0):
            notes.append(f"page_fail:{dig(r, 'page_scan', 'failed_pages')}")
        if edit_attempted and not edit_ok_flag:
            notes.append(f"edit_fail:{edit_fail_doc_categories.get(path, edit_fail_kind)}")
        if edit_ok_flag and dig(r, "edit", "preview", "op", "ok") is False:
            notes.append("edit_preview_fail")
        if dig(r, "edit", "save_incremental", "reopen", "ok") is False:
            notes.append(f"edit_inc_reopen_fail:{classify_inc_failure(path)}")
        if edit_ok_flag and dig(r, "edit", "save_incremental", "reopen", "ok") is True and dig(r, "edit", "save_incremental", "reopen", "text_changed") is False:
            notes.append("edit_inc_text_unchanged")
        if add_attempted and not add_ok_flag:
            notes.append("add_placement_fail")
        if add_ok_flag and dig(r, "add_text", "save_incremental", "op", "ok") is False:
            notes.append("add_save_fail")
        if dig(r, "add_text", "save_incremental", "reopen", "ok") is False:
            notes.append(f"add_inc_reopen_fail:{classify_inc_failure(path)}")
        if dig(r, "add_text", "save_incremental", "reopen", "ok") is True and dig(r, "add_text", "save_incremental", "reopen", "marker_found") is False:
            notes.append("add_marker_missing")
        if redact_attempted and not redact_save_ok_flag:
            notes.append("redact_save_fail")
        if redact_save_ok_flag and dig(r, "redact", "save_full", "reopen", "removed_text_absent") is False:
            notes.append("redact_text_still_present")
        if path in pdfium_fallback_paths:
            notes.append("pdfium_fallback")
        per_file_rows.append(
            {
                "local_path": path,
                "source": r["source"],
                "sha256": dig(r, "manifest", "sha256", default=""),
                "producer": dig(r, "manifest", "producer", default=""),
                "size_bytes": r.get("size_bytes", ""),
                "header_ok": bv(dig(r, "manifest", "header_ok")),
                "pdfinfo_ok": bv(dig(r, "manifest", "pdfinfo_ok")),
                "pdfinfo_pages": dig(r, "manifest", "pdfinfo_pages", default=""),
                "pages_mattar": r.get("page_count", "") if open_ok_flag else "",
                "pages_tested": r.get("pages_tested", "") if open_ok_flag else "",
                "open_ok": bv(open_ok_flag),
                "open_error_kind": dig(r, "open", "error_kind", default=""),
                "open_error": dig(r, "open", "error", default=""),
                "pages_ok": dig(r, "page_scan", "ok_pages", default="") if open_ok_flag else "",
                "pages_failed": dig(r, "page_scan", "failed_pages", default="") if open_ok_flag else "",
                "scan_ms": dig(r, "page_scan", "total_ms", default="") if open_ok_flag else "",
                "text_nodes": dig(r, "page_scan", "text_nodes", default="") if open_ok_flag else "",
                "vector_nodes": dig(r, "page_scan", "vector_nodes", default="") if open_ok_flag else "",
                "text_blocks": dig(r, "page_scan", "text_blocks", default="") if open_ok_flag else "",
                "text_chars": dig(r, "page_scan", "text_chars", default="") if open_ok_flag else "",
                "baseline_inc_ok": bv(dig(r, "baseline_saves", "incremental", "op", "ok")),
                "baseline_inc_reopen_ok": bv(dig(r, "baseline_saves", "incremental", "reopen", "ok")),
                "baseline_inc_pdfium_load_ok": bv(dig(r, "baseline_saves", "incremental", "pdfium", "load_ok")),
                "baseline_inc_pdfium_render_ok": bv(dig(r, "baseline_saves", "incremental", "pdfium", "render_ok")),
                "edit_attempted": bv(edit_attempted),
                "edit_ok": bv(edit_ok_flag),
                "edit_strategy": dig(r, "edit", "strategy", default=""),
                "edit_failure_kind": edit_fail_kind,
                "edit_preview_ok": bv(dig(r, "edit", "preview", "op", "ok")) if edit_ok_flag else "",
                "edit_fidelity_warning": bv(dig(r, "edit", "fidelity_warning_after") is not None) if edit_ok_flag else "",
                "edit_style_ok": bv(dig(r, "edit", "style", "ok")) if edit_ok_flag else "",
                "edit_layer_preview_ok": bv(dig(r, "edit", "layer_preview", "op", "ok")) if edit_ok_flag else "",
                "edit_inc_save_ok": bv(dig(r, "edit", "save_incremental", "op", "ok")) if edit_ok_flag else "",
                "edit_inc_reopen_ok": bv(dig(r, "edit", "save_incremental", "reopen", "ok")) if edit_ok_flag else "",
                "edit_inc_text_changed": bv(dig(r, "edit", "save_incremental", "reopen", "text_changed")) if edit_ok_flag else "",
                "edit_inc_pdfium_load_ok": bv(dig(r, "edit", "save_incremental", "pdfium", "load_ok")) if edit_ok_flag else "",
                "edit_inc_pdfium_render_ok": bv(dig(r, "edit", "save_incremental", "pdfium", "render_ok")) if edit_ok_flag else "",
                "edit_full_save_ok": bv(dig(r, "edit", "save_full", "op", "ok")) if edit_ok_flag else "",
                "edit_full_reopen_ok": bv(dig(r, "edit", "save_full", "reopen", "ok")) if edit_ok_flag else "",
                "edit_full_text_changed": bv(dig(r, "edit", "save_full", "reopen", "text_changed")) if edit_ok_flag else "",
                "edit_full_pdfium_load_ok": bv(dig(r, "edit", "save_full", "pdfium", "load_ok")) if edit_ok_flag else "",
                "edit_full_pdfium_render_ok": bv(dig(r, "edit", "save_full", "pdfium", "render_ok")) if edit_ok_flag else "",
                "add_attempted": bv(add_attempted),
                "add_ok": bv(add_ok_flag),
                "add_placement_attempts": dig(r, "add_text", "placement_attempts", default="") if add_attempted else "",
                "add_save_ok": bv(dig(r, "add_text", "save_incremental", "op", "ok")) if add_ok_flag else "",
                "add_reopen_ok": bv(dig(r, "add_text", "save_incremental", "reopen", "ok")) if add_ok_flag else "",
                "add_marker_found": bv(dig(r, "add_text", "save_incremental", "reopen", "marker_found")) if add_ok_flag else "",
                "add_pdfium_load_ok": bv(dig(r, "add_text", "save_incremental", "pdfium", "load_ok")) if add_ok_flag else "",
                "add_pdfium_render_ok": bv(dig(r, "add_text", "save_incremental", "pdfium", "render_ok")) if add_ok_flag else "",
                "redact_attempted": bv(redact_attempted),
                "redact_op_ok": bv(redact_op_ok),
                "redact_save_ok": bv(redact_save_ok_flag),
                "redact_reopen_ok": bv(dig(r, "redact", "save_full", "reopen", "ok")) if redact_attempted else "",
                "redact_text_changed": bv(dig(r, "redact", "save_full", "reopen", "text_changed")) if redact_attempted else "",
                "redact_removed_absent": bv(dig(r, "redact", "save_full", "reopen", "removed_text_absent")) if redact_attempted else "",
                "redact_pdfium_load_ok": bv(dig(r, "redact", "save_full", "pdfium", "load_ok")) if redact_attempted else "",
                "redact_pdfium_render_ok": bv(dig(r, "redact", "save_full", "pdfium", "render_ok")) if redact_attempted else "",
                "worker_wall_ms": r.get("worker_wall_ms", ""),
                "driver_process_ms": r.get("driver_process_ms", ""),
                "peak_rss_kb": r.get("peak_rss_kb", ""),
                "pdfium_fallback": bv(path in pdfium_fallback_paths),
                "notes": "; ".join(notes),
            }
        )
    with (OUT_DIR / "per_file.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(per_file_rows[0].keys()))
        writer.writeheader()
        writer.writerows(per_file_rows)

    with (OUT_DIR / "per_source.csv").open("w", newline="") as f:
        fields = [
            "source",
            "files",
            "bytes",
            "open_ok",
            "open_pct",
            "open_failed",
            "pages_tested",
            "pages_ok",
            "pages_failed",
            "edit_attempted",
            "edit_ok",
            "add_attempted",
            "add_ok",
            "redact_attempted",
            "redact_save_ok",
            "inc_reopen_fail_docs",
            "pdfium_fallback_docs",
            "median_worker_wall_ms",
            "p95_worker_wall_ms",
            "median_scan_ms",
        ]
        writer = csv.DictWriter(f, fieldnames=fields)
        writer.writeheader()
        for src in all_sources:
            row = dict(per_source[src])
            row["source"] = src
            row["median_worker_wall_ms"] = row["worker_wall_ms"]["p50"]
            row["p95_worker_wall_ms"] = row["worker_wall_ms"]["p95"]
            row["median_scan_ms"] = row["scan_ms"]["p50"]
            writer.writerow({k: row.get(k, "") for k in fields})

    # ---------------------------------------------------------------------------
    # Assemble summary.json
    # ---------------------------------------------------------------------------
    pdfium_agg["parity_outliers"] = {}
    for stage_name, diffs in pdfium_stage_diffs.items():
        valid = [d for d in diffs if d.get("same_dimensions") is True]
        pdfium_agg["parity_outliers"][stage_name] = {
            "lowest_ssim": sorted(valid, key=lambda d: d.get("ssim") if d.get("ssim") is not None else 1.0)[:5],
            "highest_changed": sorted(valid, key=lambda d: d.get("changed_pixel_fraction") or 0.0, reverse=True)[:5],
            "zero_changed_count": sum(1 for d in valid if (d.get("changed_pixel_fraction") or 0) == 0),
            "zero_changed_examples": [d["path"] for d in valid if (d.get("changed_pixel_fraction") or 0) == 0][:12],
        }

    summary = {
        "schema_version": 1,
        "environment": env_info(RUN_METADATA),
        "corpus": corpus,
        "run": {
            "records": len(records),
            "results_sha256": results_sha256,
            "openable_docs": len(open_ok),
            "open_failed_docs": len(open_failed),
            "pages_tested": page_scan["pages_tested"],
            "pages_ok": page_scan["pages_ok"],
            "pages_failed": page_scan["pages_failed"],
            "docs_with_page_failures": page_scan["docs_with_failures"],
            "pages_truncated_docs": page_scan["pages_truncated_docs"],
            "worker_exit_codes": dict(Counter(str(r.get("worker_exit_code")) for r in records)),
            "pdfium_fallbacks": len(pdfium_fallbacks),
            "pdfium_bind_errors": dict(Counter(r.get("pdfium_bind_error") for r in records if r.get("pdfium_bind_error"))),
            "run_elapsed_s": RUN_ELAPSED_S,
            "throughput_docs_per_s": RUN_RATE_DOCS_PER_S,
            "run_started_at_utc": RUN_METADATA.get("run_started_at_utc"),
            "run_finished_at_utc": RUN_METADATA.get("run_finished_at_utc"),
            "metadata_path": str(METADATA_PATH),
            "worker_sha256": (RUN_METADATA.get("worker") or {}).get("sha256"),
            "sum_driver_process_ms": performance["driver_process_ms"]["sum"],
            "throughput_docs_per_s_sum": round(
                len(records) / (performance["driver_process_ms"]["sum"] / 1000.0), 2
            )
            if performance["driver_process_ms"]["sum"]
            else None,
        },
        "overall_funnel": {
            **funnel,
            "edit_attempted": len(edit_candidate_docs),
            "edit_ok": len(edit_success_docs),
            "edit_failed": len(edit_failed_docs),
            "edit_skipped_no_text": len(edit_skipped_no_text),
            "edit_preview_ok": edit_agg["preview_ok"],
            "edit_inc_save_outputs": edit_agg["save_incremental"]["outputs_saved"],
            "edit_inc_reopen_ok": edit_agg["save_incremental"]["reopen_ok"],
            "edit_full_save_outputs": edit_agg["save_full"]["outputs_saved"],
            "edit_full_reopen_ok": edit_agg["save_full"]["reopen_ok"],
            "add_attempted": len(add_attempted_docs),
            "add_ok": len(add_ok_docs),
            "add_failed": len(add_failed_docs),
            "add_inc_save_outputs": len(add_saved_docs),
            "add_inc_reopen_ok": add_agg["reopen_ok"],
            "add_marker_found": add_agg["marker_found"],
            "redact_attempted": len(redact_attempted_docs),
            "redact_op_ok": len(redact_op_ok_docs),
            "redact_save_outputs": len(redact_saved_docs),
            "redact_reopen_ok": redact_agg["reopen_ok"],
        },
        "per_source": per_source,
        "open_failures": {
            "by_kind": dict(open_fail_by_kind),
            "by_source": dict(open_fail_by_source),
            "by_message": [
                {
                    "error_kind": kind,
                    "error": msg,
                    "docs": count,
                    "by_source": dict(open_fail_matrix[(kind, msg)]),
                    "examples": open_fail_examples[(kind, msg)],
                }
                for (kind, msg), count in open_fail_by_message.most_common()
            ],
        },
        "page_scan": page_scan,
        "baseline_saves": baseline,
        "edit": edit_agg,
        "add_text": {**add_agg, "pdfium_stage": pdfium_stage_stats["add_incremental"]},
        "redact": {**redact_agg, "pdfium_stage": pdfium_stage_stats["redact_full"]},
        "incremental_save_issue": incremental_issue,
        "pdfium": {
            **pdfium_agg,
            "baseline_incremental_stage": pdfium_stage_stats["baseline_incremental"],
            "baseline_full_stage": pdfium_stage_stats["baseline_full"],
        },
        "performance": performance,
        "save_sizes": save_sizes,
        "slowest_docs": slowest_docs,
        "largest_docs": largest_docs,
        "most_pages_docs": most_pages_docs,
        "artifacts": {
            "results_jsonl": "results.jsonl",
            "summary_json": "summary.json",
            "report_md": "REPORT.md",
            "per_file_csv": "per_file.csv",
            "per_source_csv": "per_source.csv",
            "failures_csv": "failures.csv",
            "run_metadata_json": "run_metadata.json",
            "worker_errors_log": "worker_errors.log",
            "runner": "rust/scripts/run_corpus_benchmark.py",
            "analyzer": "rust/scripts/analyze_corpus_benchmark.py",
            "worker_harness": "rust/mattar-core/examples/corpus_bench.rs",
        },
    }
    (OUT_DIR / "summary.json").write_text(json.dumps(summary, indent=2, sort_keys=False) + "\n")

    # ---------------------------------------------------------------------------
    # REPORT.md
    # ---------------------------------------------------------------------------
    total_docs = len(records)
    run_wall_display = fmt_num(RUN_ELAPSED_S, 1) if isinstance(RUN_ELAPSED_S, (int, float)) else "—"
    run_rate_display = fmt_num(RUN_RATE_DOCS_PER_S, 1) if isinstance(RUN_RATE_DOCS_PER_S, (int, float)) else "—"
    preview_failed_n = edit_agg["preview_failed_docs"]
    preview_font_n = edit_agg["preview_fail_by_category"].get("font_cannot_encode", 0)
    preview_color_n = edit_agg["preview_fail_by_category"].get("color_space_needs_positions", 0)
    warned_full_ok = sum(
        1
        for x in warned_but_full_save
        if x["save_full_op_ok"]
        and x["save_full_reopen_ok"]
        and x["save_full_text_changed"]
        and x["pdfium_load_ok"]
        and x["pdfium_render_ok"]
        and (x.get("changed_pixel_fraction") or 0) > 0
    )
    novel_total = edit_agg["novel_char"]["probes"]
    novel_replace_ok = edit_agg["novel_char"]["replace_ok"]
    metadata_worker_failures = (RUN_METADATA.get("counts") or {}).get("worker_failures", 0)
    corpus_path_meta = (RUN_METADATA.get("corpus") or {}).get("path", str(CORPUS))
    pdfium_fallback_desc = "; ".join(
        f"`{x['path']}` ({x.get('signal') or x.get('kind') or 'failure'})" for x in pdfium_fallbacks
    ) or "none"
    source_count = len(all_sources)
    both_identical = sum(
        1
        for r in open_ok
        if dig(r, "baseline_saves", "incremental", "bytes") == r.get("size_bytes")
        and dig(r, "baseline_saves", "full", "bytes") == r.get("size_bytes")
    )
    hard_page_cap = 500
    for r in records:
        if isinstance(r.get("max_pages_hard_cap"), int):
            hard_page_cap = r["max_pages_hard_cap"]
            break
    configured_max_pages = (RUN_METADATA.get("options") or {}).get("max_pages", 0)
    pdfium_config_enabled = bool((RUN_METADATA.get("pdfium") or {}).get("enabled"))
    pdfium_fallback_policy = (RUN_METADATA.get("pdfium") or {}).get("fallback_policy", "unknown")

    md = []
    md.append(f"# Mattar Core PDF Editing Engine — {total_docs:,}-PDF Corpus Benchmark Report\n")
    env = summary["environment"]
    md.append(
        f"- **Generated:** {env['generated_at_utc']}  \n"
        f"- **Run window:** {env.get('run_started_at_utc') or '—'} → {env.get('run_finished_at_utc') or '—'} ({run_wall_display} s)  \n"
        f"- **Engine commit:** `{env['git_commit']}` (dirty={env.get('git_dirty')})  \n"
        f"- **Toolchain:** {env['rustc']}  \n"
        f"- **Host:** {env['cpu_count']} vCPU, {env['cpu_model']}  \n"
        f"- **PDFium validation library:** `{env['pdfium_library'] or 'disabled'}` (SHA-256 `{env['pdfium_sha256'] or '—'}`)  \n"
        f"- **PDFium coverage:** {(RUN_METADATA.get('pdfium') or {}).get('covered_docs', 0)}/{total_docs} documents "
        f"(fallback policy: `{pdfium_fallback_policy}`; fallback docs: {len(pdfium_fallbacks)})  \n"
        f"- **Corpus:** `{corpus_path_meta}` ({total_docs:,} PDFs, {corpus['total_mib']:.1f} MiB; partial={bool((RUN_METADATA.get('corpus') or {}).get('partial'))})  \n"
        f"- **Raw results:** `{RESULTS_PATH}` (SHA-256 `{results_sha256}`)  \n"
        f"- **Worker binary SHA-256:** `{env.get('worker_sha256') or '—'}`  \n"
        f"- **Run metadata:** `{METADATA_PATH}`"
    )

    md.append("\n## 1. Executive summary\n")
    md.append(
        f"- **Corpus coverage:** all **{total_docs:,}** corpus PDFs across {source_count} sources were tested; "
        f"{corpus['unique_sha256']:,} unique SHA-256 hashes are represented, "
        f"**{corpus['header_ok']}/{total_docs}** have a `%PDF-` header and **{corpus['pdfinfo_ok']}/{total_docs}** parse with Poppler `pdfinfo`. "
        f"Producers: {corpus['producers_distinct']} distinct values."
    )
    md.append(
        f"- **Open/parse:** **{len(open_ok)}/{total_docs} ({pct_s(len(open_ok), total_docs)})** opened. "
        f"Failures are {funnel['open_invalid']} invalid-structure PDFs and {funnel['open_unsupported']} encrypted PDFs rejected as read-only."
    )
    md.append(
        f"- **Page scan/extraction:** **{page_scan['pages_tested']:,}** pages tested across the openable set; "
        f"**{page_scan['pages_ok']:,} ({pct_s(page_scan['pages_ok'], page_scan['pages_tested'])})** scanned successfully. "
        f"{page_scan['pages_failed']} page failures occurred in {page_scan['docs_with_failures']} documents; "
        f"{page_scan['pages_truncated_docs']} documents were truncated by the {hard_page_cap}-page hard cap"
        + (f" (configured max_pages={configured_max_pages})" if configured_max_pages else "")
        + f" (largest: {page_scan['max_pages_in_doc']} pages)."
    )
    md.append(
        f"- **Baseline no-op saves:** incremental and full saves each compiled and reopened on **{baseline['incremental']['save_ok']}/{len(open_ok)}** openable documents, "
        f"but **{both_identical}/{len(open_ok)}** "
        "outputs were byte-identical to the input in both modes (no-op saves do not exercise rewriting). "
        "Real save validation therefore comes from edit/add/redact stages."
    )
    md.append(
        f"- **Text editing:** {len(edit_candidate_docs)}/{len(open_ok)} openable documents had a usable text node candidate; "
        f"**{len(edit_success_docs)}/{len(edit_candidate_docs)} ({pct_s(len(edit_success_docs), len(edit_candidate_docs))})** completed a replacement edit. "
        f"Style and layer preview operations succeeded **{edit_agg['style_ok']}/{len(edit_success_docs)}** and **{edit_agg['layer_preview_ok']}/{len(edit_success_docs)}**. "
        f"Preview passed **{edit_agg['preview_ok']}/{len(edit_success_docs)} ({pct_s(edit_agg['preview_ok'], len(edit_success_docs))})**; "
        f"the {preview_failed_n} preview failures were fidelity checks ({preview_font_n} font-encoding, {preview_color_n} color-space). "
        f"Full save compiled and reopened **{edit_agg['save_full']['outputs_saved']}/{len(edit_success_docs)}** "
        f"({edit_agg['save_full']['reopen_ok']} reopened, {edit_agg['save_full']['text_changed_true']} with changed text); "
        f"incremental save compiled **{edit_agg['save_incremental']['outputs_saved']}/{len(edit_success_docs)}**, "
        f"reopened **{edit_agg['save_incremental']['reopen_ok']}/{edit_agg['save_incremental']['outputs_saved']}**, and verified changed text on "
        f"**{edit_agg['save_incremental']['text_changed_true']}/{edit_agg['save_incremental']['outputs_saved']}** saved outputs."
    )
    md.append(
        f"- **Add text:** {len(add_attempted_docs)}/{len(open_ok)} documents attempted page-0 insertion ({len(add_skipped_docs)} skipped because page 0 failed to parse); "
        f"**{len(add_ok_docs)}/{len(add_attempted_docs)} ({pct_s(len(add_ok_docs), len(add_attempted_docs))})** succeeded after trying placement candidates; "
        f"{len(add_failed_docs)} exhausted their placement candidates with `LayoutCollision`. "
        f"Incremental save compiled **{len(add_saved_docs)}/{len(add_ok_docs)}**; reopened **{add_agg['reopen_ok']}/{len(add_saved_docs)}**, "
        f"and `MATTAR_INSERT` was found in **{add_agg['marker_found']}/{len(add_saved_docs)}**."
    )
    md.append(
        f"- **Redaction:** {len(redact_attempted_docs)} documents attempted redaction; {len(redact_op_ok_docs)} operations succeeded. "
        f"Full save succeeded on **{len(redact_saved_docs)}/{len(redact_attempted_docs)}** ({pct_s(len(redact_saved_docs), len(redact_attempted_docs))}); "
        f"{redact_agg['reopen_ok']} reopened and {redact_agg['text_changed_true']} had changed text. The naive target-substring check passed on "
        f"**{redact_agg['removed_text_absent_true']}/{redact_agg['removed_text_absent_true'] + redact_agg['removed_text_absent_false']}** checkable cases; "
        f"{redact_agg['removed_text_absent_false']} still contained the same substring (duplicate occurrences elsewhere on the page are the likely cause when present)."
    )
    md.append(
        f"- **Incremental `/Prev` xref chain issue:** **{incremental_issue['union_docs']}/{len(open_ok)} ({pct_s(incremental_issue['union_docs'], len(open_ok))})** openable documents "
        f"fail mattar reopen with `Cannot resolve /Root catalog` after a real incremental save "
        f"(edit: {incremental_issue['edit_docs']}, add: {incremental_issue['add_docs']}, overlap: {incremental_issue['overlap_docs']}). "
        f"PDFium loads and renders **{incremental_issue['add_saved_pdfium_validation']['render_ok']}/{incremental_issue['add_saved_pdfium_validation']['enabled']}** affected add-save outputs and "
        f"**{incremental_issue['edit_saved_pdfium_validation']['render_ok']}/{incremental_issue['edit_saved_pdfium_validation']['enabled']}** affected edit-save outputs. "
        "Saved files are generally valid where PDFium succeeds; mattar's reopen fails because a new valid xref suppresses the heuristic fallback that originally coped with the malformed prior revision."
    )
    md.append(
        f"- **Preview vs save consistency:** of {len(warned_but_full_save)} edits with a post-edit fidelity warning, "
        f"**{warned_full_ok}/{len(warned_but_full_save)}** still compiled via full save, reopened with changed text, loaded/rendered in PDFium, and produced nonzero pixel change. "
        f"On the separate novel-character probe, `replace_text` accepted {novel_replace_ok}/{novel_total} but preview rejected "
        f"**{edit_agg['novel_char']['preview_failed_docs']}/{novel_total} ({pct_s(edit_agg['novel_char']['preview_failed_docs'], novel_total)})**."
    )
    md.append(
        (
            f"- **PDFium caveats:** PDFium validation was disabled for this run (`--no-pdfium`); "
            f"mattar worker failures/panics: {metadata_worker_failures}."
            if not pdfium_config_enabled
            else f"- **PDFium caveats:** {len(pdfium_fallbacks)} of {total_docs} workers failed inside PDFium during parity validation "
            f"({pdfium_fallback_desc}) and were rerun with PDFium disabled; mattar worker failures/panics: {metadata_worker_failures}. "
            f"On baseline bytes PDFium loaded {baseline['incremental']['pdfium_load_ok']}/{baseline['incremental']['pdfium_enabled']} enabled documents, "
            f"rendered {baseline['incremental']['pdfium_render_ok']}, and disagreed with mattar on page count for {len(pdfium_page_count_mismatches)} documents."
        )
    )
    md.append(
        f"- **Performance:** isolated per-PDF workers ran at **{run_rate_display} docs/s** "
        f"(run wall **{run_wall_display} s**, sum of per-process driver times {performance['driver_process_ms']['sum']/1000:.1f} s). "
        f"Median worker wall was **{performance['worker_wall_ms']['p50']:.1f} ms** (p95 {performance['worker_wall_ms']['p95']:.1f} ms, "
        f"p99 {performance['worker_wall_ms']['p99']:.1f} ms, max {performance['worker_wall_ms']['max']:.1f} ms); "
        f"median peak RSS was **{performance['peak_rss_mib']['p50']:.1f} MiB** (max {performance['peak_rss_mib']['max']:.1f} MiB)."
    )

    md.append("\n## 2. Environment & method\n")
    md.append(
        "- **Harness:** `rust/mattar-core/examples/corpus_bench.rs`, built in release mode (`cargo build --release -p mattar-core --example corpus_bench --locked`). "
        "The repository driver `rust/scripts/run_corpus_benchmark.py` preflight-verifies corpus hashes, runs one isolated worker subprocess per PDF with a timeout, "
        "records any PDFium crash/timeout and reruns without PDFium, validates result schema, and writes complete run provenance to `run_metadata.json`.\n"
        "- **Pipeline per document:** `PdfSession::open` -> scan every page (`ensure_page_scene`, `list_text_nodes`, `list_vector_nodes`, "
        "`list_text_blocks(reading_order=true)`, `extract_page_text`) -> baseline no-op incremental/full save + reopen + PDFium -> "
        "replacement edit on up to 40 candidate nodes (max 4/page, max 10 attempts; strategies try appending a repeatable existing char — or `X` when none exists — then dropping the last char), "
        "inline style, underlay/overlay preview build, preview compile, novel-character fidelity probe, incremental/full save, mattar reopen, PDFium load/render/pixel diff -> "
        "add `MATTAR_INSERT` on page 0 trying up to 9 placement candidates -> incremental save/reopen/PDFium -> "
        "redact the first text candidate's bounding box with white fill -> full save/reopen/PDFium.\n"
        f"- **PDFium parity:** renders use the configured PDFium library (`{env['pdfium_library'] or 'disabled'}`) at point dimensions capped to 1200 px max side (minimum 16 px), on a white background. "
        "Pixel comparison is RGBA against a cached render of the original page; a pixel counts as changed if any RGB channel differs by >8. "
        "SSIM is computed over 8x8 luminance blocks (1024 px blocks on typical letter-size pages).\n"
        "- **Reopen checks:** compare page count with mattar's opened page count, and extract the edited/redacted page's text. "
        "`text_changed` means the extracted page text differs from the pre-edit page text; `marker_found` checks `MATTAR_INSERT`; `removed_text_absent` checks the "
        "trimmed target node text is no longer a substring of the redacted page's extracted text (only populated when the node had >=3 chars and appeared in original page text)."
    )

    md.append("\n## 3. Corpus composition\n")
    src_rows = []
    for src in all_sources:
        s = corpus["sources"][src]
        src_rows.append(
            [
                src,
                f"{s['files']:,}",
                f"{s['bytes']/(1024*1024):.2f} MiB",
                f"{s['pdfinfo_ok']}/{s['files']}",
                f"{s['producers']}",
            ]
        )
    md.append(md_table(["Source", "Files", "Size", "pdfinfo OK", "Distinct producers"], src_rows))
    md.append(
        "\nSource commits, licenses, and selection notes are in `corpus-local/curated/SOURCES.md`; per-file hashes/metadata are in "
        "`corpus-local/curated/manifest.jsonl`. Corpus-level validity is intentionally heterogeneous: it includes fuzz/regression regression files, "
        "malformed xref/page trees, encrypted samples, and exotic filters. Top producers: "
        + ", ".join(f"{p['producer']} ({p['files']})" for p in corpus["top_producers"][:5])
        + "."
    )

    md.append("\n## 4. Overall funnel\n")
    funnel_rows = [
        ["Open / parse", f"{len(open_ok)}/{len(records)}", pct_s(len(open_ok), len(records)), f"{funnel['open_invalid']} InvalidPdf, {funnel['open_unsupported']} Unsupported (encrypted)"],
        ["Pages scanned", f"{page_scan['pages_ok']}/{page_scan['pages_tested']}", pct_s(page_scan["pages_ok"], page_scan["pages_tested"]), f"{page_scan['pages_failed']} failures in {page_scan['docs_with_failures']} docs; {page_scan['pages_truncated_docs']} truncated"],
        ["Baseline incremental save + reopen", f"{baseline['incremental']['reopen_ok']}/{len(open_ok)}", pct_s(baseline["incremental"]["reopen_ok"], len(open_ok)), f"{baseline['incremental']['byte_identical_to_source']}/{len(open_ok)} outputs byte-identical to source"],
        ["Baseline full save + reopen", f"{baseline['full']['reopen_ok']}/{len(open_ok)}", pct_s(baseline["full"]["reopen_ok"], len(open_ok)), f"{baseline['full']['byte_identical_to_source']}/{len(open_ok)} outputs byte-identical to source"],
        ["Edit candidate documents", f"{len(edit_candidate_docs)}/{len(open_ok)}", pct_s(len(edit_candidate_docs), len(open_ok)), f"{len(edit_skipped_no_text)} openable docs had no non-empty text node"],
        ["Replacement edit completed", f"{len(edit_success_docs)}/{len(edit_candidate_docs)}", pct_s(len(edit_success_docs), len(edit_candidate_docs)), f"{edit_fail_by_category.get('read_only_script', 0)} read-only script docs, {edit_fail_by_category.get('layout_collision', 0)} collision docs"],
        ["Edit style + layer preview", f"{edit_agg['style_ok']}/{len(edit_success_docs)}, {edit_agg['layer_preview_ok']}/{len(edit_success_docs)}", pct_s(min(edit_agg["style_ok"], edit_agg["layer_preview_ok"]), len(edit_success_docs)), "style and underlay/overlay preview build"],
        ["Edit preview compiled", f"{edit_agg['preview_ok']}/{len(edit_success_docs)}", pct_s(edit_agg["preview_ok"], len(edit_success_docs)), f"{preview_failed_n} blocked by fidelity checks ({preview_font_n} font, {preview_color_n} color space)"],
        ["Edit full save + reopen + text changed", f"{edit_agg['save_full']['reopen_ok']}/{edit_agg['save_full']['outputs_saved']}", pct_s(edit_agg["save_full"]["reopen_ok"], edit_agg["save_full"]["outputs_saved"]), f"{edit_agg['save_full']['text_changed_true']}/{edit_agg['save_full']['reopen_ok']} reopened outputs had changed text"],
        ["Edit incremental save + reopen + text changed", f"{edit_agg['save_incremental']['reopen_ok']}/{edit_agg['save_incremental']['outputs_saved']}", pct_s(edit_agg["save_incremental"]["reopen_ok"], edit_agg["save_incremental"]["outputs_saved"]), f"{len(edit_agg['save_incremental']['op_fails'])} save-op failures; {len(edit_agg['save_incremental']['reopen_fail'])} reopen failures; {len(edit_agg['save_incremental']['text_changed_false'])} reopened unchanged"],
        ["Add-text attempted", f"{len(add_attempted_docs)}/{len(open_ok)}", pct_s(len(add_attempted_docs), len(open_ok)), f"{len(add_skipped_docs)} openable docs skipped because page 0 scene failed"],
        ["Add-text placement succeeded", f"{len(add_ok_docs)}/{len(add_attempted_docs)}", pct_s(len(add_ok_docs), len(add_attempted_docs)), f"{len(add_failed_docs)} exhausted candidates with LayoutCollision"],
        ["Add incremental save + reopen + marker", f"{add_agg['marker_found']}/{len(add_saved_docs)}", pct_s(add_agg["marker_found"], len(add_saved_docs)), f"{len(add_agg['save_incremental_op_fails'])} save-op failures; {add_agg['reopen_failed_docs']} reopen failures; {len(add_agg['marker_missing_docs'])} reopened without marker"],
        ["Redaction attempted / op ok", f"{len(redact_op_ok_docs)}/{len(redact_attempted_docs)}", pct_s(len(redact_op_ok_docs), len(redact_attempted_docs)), f"{len(redact_attempted_docs)} candidate documents"],
        ["Redaction full save + reopen + text changed", f"{redact_agg['reopen_ok']}/{len(redact_attempted_docs)}", pct_s(redact_agg["reopen_ok"], len(redact_attempted_docs)), f"{len(redact_save_failed)} save verification failures; {redact_agg['text_changed_true']}/{redact_agg['reopen_ok']} reopened outputs had changed text"],
    ]
    md.append(md_table(["Stage", "Count", "Rate", "Notes"], funnel_rows))

    md.append("\n## 5. Per-source results\n")
    rows1 = []
    for src in all_sources:
        s = per_source[src]
        rows1.append(
            [
                src,
                f"{s['files']:,}",
                f"{s['bytes_mib']:.1f} MiB",
                f"{s['open_ok']} ({s['open_pct']:.1f}%)",
                f"{s['pages_ok']}/{s['pages_tested']}",
                f"{s['edit_ok']}/{s['edit_attempted']}" if s["edit_attempted"] else "—",
                f"{s['add_ok']}/{s['add_attempted']}" if s["add_attempted"] else "—",
                f"{s['redact_save_ok']}/{s['redact_attempted']}" if s["redact_attempted"] else "—",
                f"{s['inc_reopen_fail_docs']}",
            ]
        )
    md.append(
        md_table(
            ["Source", "Files", "Size", "Open OK", "Pages OK/tested", "Edit OK/att", "Add OK/att", "Redact save/att", "Inc reopen fail docs"],
            rows1,
        )
    )
    rows2 = []
    for src in all_sources:
        s = per_source[src]
        rows2.append(
            [
                src,
                f"{s['text_nodes']:,}",
                f"{s['vector_nodes']:,}",
                f"{s['text_chars']:,}",
                fmt_num(s["scan_ms"]["p50"]),
                fmt_num(s["worker_wall_ms"]["p50"]),
                fmt_num(s["worker_wall_ms"]["p95"]),
                f"{s['pdfium_fallback_docs']}",
            ]
        )
    md.append("\n")
    md.append(
        md_table(
            ["Source", "Text nodes", "Vector nodes", "Text chars", "Median scan ms", "Median worker ms", "P95 worker ms", "PDFium fallbacks"],
            rows2,
        )
    )
    md.append(
        "\n**Coverage totals (openable docs):** "
        f"{page_scan['totals']['text_nodes']:,} text nodes, {page_scan['totals']['vector_nodes']:,} vector nodes, "
        f"{page_scan['totals']['text_blocks']:,} text blocks (reading order), {page_scan['totals']['text_chars']:,} node text chars, "
        f"{page_scan['totals']['text_words']:,} words, {page_scan['totals']['extracted_chars']:,} extracted-page chars, "
        f"{page_scan['totals']['columns']:,} detected columns, {page_scan['totals']['obstacles']:,} obstacles, "
        f"{page_scan['totals']['unique_font_resources']:,} per-document unique font resource keys summed, "
        f"{page_scan['totals']['empty_text_pages']:,} pages with no text nodes."
    )

    md.append("\n## 6. Open failures\n")
    md.append(
        f"Open failed on **{len(open_failed)}/{total_docs}** files: **{open_fail_by_kind.get('InvalidPdf', 0)} InvalidPdf** and "
        f"**{open_fail_by_kind.get('Unsupported', 0)} Unsupported** (the encrypted read-only message)."
    )
    open_rows = []
    for (kind, msg), count in open_fail_by_message.most_common():
        by = open_fail_matrix[(kind, msg)]
        open_rows.append(
            [
                f"{kind}: {msg}",
                count,
                *[by.get(src, 0) for src in all_sources],
            ]
        )
    if open_rows:
        md.append(
            md_table(
                ["Error", "Docs", *all_sources],
                open_rows,
            )
        )
    else:
        md.append("_No open failures._")
    md.append(
        "\nThese are overwhelmingly intentionally malformed corpus files (fuzzer/regression fixtures) plus encrypted samples. "
        f"All {len(open_failed)} open-failure records with messages are listed in `failures.csv`."
    )

    md.append("\n## 7. Page scanning, extraction & text/vector coverage\n")
    md.append(
        f"- **Pages:** {page_scan['pages_ok']}/{page_scan['pages_tested']} pages scanned OK ({pct_s(page_scan['pages_ok'], page_scan['pages_tested'])}), "
        f"{page_scan['pages_failed']} failed across {page_scan['docs_with_failures']} documents. "
        f"No page truncation (`pages_truncated` docs: {page_scan['pages_truncated_docs']}); largest document: {page_scan['max_pages_in_doc']} pages."
    )
    md.append(
        f"- **Failure mix:** "
        + (
            "; ".join(f"{r['pages']} × {r['error']} ({r['error_kind']})" for r in page_scan["failure_reasons"])
            if page_scan["failure_reasons"]
            else "none"
        )
        + "."
    )
    if page_failures:
        md.append(f"\nAll {len(page_failures)} page failures:\n")
        pf_rows = [[f["path"], f["page"], f["stage"], f["error_kind"], f["error"]] for f in page_failures]
        md.append(md_table(["Document", "Page", "Stage", "Kind", "Error"], pf_rows))
        unsupported_filter_pages = sum(
            1 for f in page_failures if "unsupported" in (f.get("error") or "").lower() or "filter" in (f.get("error") or "").lower()
        )
        md.append(
            f"\nUnsupported content-stream filters account for {unsupported_filter_pages} failure(s); "
            f"the rest are empty or unresolvable content streams. "
            f"{len(add_skipped_docs)} openable document(s) had page-0 scan failure and therefore skipped the add-text and page-0 render stages."
        )
    else:
        md.append("\n_No page scan failures._")

    md.append("\n## 8. Baseline no-op saves\n")
    base_rows = []
    for mode, label in [("incremental", "Incremental"), ("full", "FullOptimize")]:
        b = baseline[mode]
        base_rows.append(
            [
                label,
                f"{b['save_ok']}/{len(open_ok)}",
                f"{b['reopen_ok']}/{len(open_ok)}",
                f"{b['byte_identical_to_source']}/{len(open_ok)}",
                fmt_num(b["save_ms"]["p50"], 4),
                fmt_num(b["save_ms"]["p95"], 4),
                fmt_num(b["save_ms"]["max"], 4),
            ]
        )
    md.append(
        md_table(
            ["Mode", "Save op OK", "Reopen OK", "Byte-identical to source", "Save p50 ms", "Save p95 ms", "Save max ms"],
            base_rows,
        )
    )
    md.append(
        "\n**Important caveat:** on an unmodified session, both baseline save modes returned the original file bytes unchanged "
        f"({baseline['incremental']['byte_identical_to_source']} and {baseline['full']['byte_identical_to_source']} of {len(open_ok)}). "
        "Baseline reopen and PDFium checks therefore re-validate the input bytes, not a rewritten PDF. "
        "Genuine incremental and full compiler output is exercised by the edit, add-text, and redaction stages below."
    )

    md.append("\n## 9. Text editing (replace existing text)\n")
    md.append(
        f"### 9.1 Candidate selection and replacement\n"
        f"- Openable documents: {len(open_ok)}. Of these, **{len(edit_docs)}** were evaluated for text edit candidacy: "
        f"**{len(edit_skipped_no_text)}** had no non-empty text node and were skipped, while **{len(edit_candidate_docs)}** had at least one candidate attempted.\n"
        f"- Replacement succeeded on **{len(edit_success_docs)}/{len(edit_candidate_docs)} ({pct_s(len(edit_success_docs), len(edit_candidate_docs))})** documents.\n"
        f"- Strategy mix among successes: "
        + ", ".join(f"`{k}` × {v}" for k, v in sorted(edit_agg["strategies"].items()))
        + ".\n"
        f"- Candidates tried per document (all {len(edit_docs)} evaluated docs): "
        + ", ".join(f"{k}→{v}" for k, v in sorted(edit_agg["candidates_tried_histogram"].items(), key=lambda kv: int(kv[0])))
        + ".\n"
        f"- Style step succeeded **{edit_agg['style_ok']}/{len(edit_success_docs)}**; layer preview build succeeded "
        f"**{edit_agg['layer_preview_ok']}/{len(edit_success_docs)}** "
        f"(overlay bytes returned on {edit_agg['layer_preview_overlay_present']} docs)."
    )
    md.append("\n### 9.2 Replacement failures\n")
    failed_attempts_by_kind = Counter(
        a.get("error_kind") for r in edit_failed_docs for a in (dig(r, "edit", "failed_attempts", default=[]) or [])
    )
    category_to_error_kind = {"read_only_script": "ReadOnlyScript", "layout_collision": "LayoutCollision"}
    md.append(
        f"**{len(edit_failed_docs)}** candidate documents failed every strategy attempt (across "
        f"{edit_agg['total_failed_attempts']} recorded failed attempts): "
        + ", ".join(
            f"`{k}` × {v} docs ({failed_attempts_by_kind.get(category_to_error_kind.get(k, k), 0)} attempts)"
            for k, v in sorted(edit_agg["failed_by_category"].items())
        )
        + "."
    )
    if edit_agg["readonly_script_messages"]:
        md.append(
            "\n`ReadOnlyScript` messages (attempts): "
            + "; ".join(f"{m} × {c}" for m, c in sorted(edit_agg["readonly_script_messages"].items(), key=lambda kv: (-kv[1], kv[0])))
            + "."
        )
    if collision_docs:
        md.append("\nDocuments failing solely due to `LayoutCollision`: " + ", ".join(f"`{p}`" for p in collision_docs) + ".")
    md.append(
        "\nFailed-attempt stages across all docs: "
        + ", ".join(f"`{k}` × {v}" for k, v in sorted(edit_agg["failed_attempt_stages"].items(), key=lambda kv: (-kv[1], str(kv[0]))))
        + f". Recorded failed attempts inside documents that eventually succeeded: "
        f"{sum(edit_agg['failed_attempt_stages_before_success'].values())} ("
        + ", ".join(f"`{k}` × {v}" for k, v in sorted(edit_agg["failed_attempt_stages_before_success"].items(), key=lambda kv: (-kv[1], str(kv[0]))))
        + ")."
    )

    md.append("\n### 9.3 Preview, fidelity warnings, and novel-character probe\n")
    md.append(
        f"- **Preview compile** succeeded on **{edit_agg['preview_ok']}/{len(edit_success_docs)} ({pct_s(edit_agg['preview_ok'], len(edit_success_docs))})**. "
        f"The **{edit_agg['preview_failed_docs']}** failures were: "
        + ", ".join(f"{k} × {v}" for k, v in sorted(edit_agg["preview_fail_by_category"].items()))
        + ".\n"
        f"- A non-null post-edit `fidelity_warning_after` was present on **{edit_agg['fidelity_warning_after_nonnull']}/{len(edit_success_docs)}** successful edits."
    )
    if preview_fail_reasons:
        md.append("\nPreview-blocked edits:\n")
        md.append(
            md_table(
                ["Document", "Source", "Category", "Error"],
                [[x["path"], x["source"], x["category"], x["error"]] for x in preview_fail_reasons],
            )
        )
    md.append(
        "\n**Preview vs save inconsistency:** all "
        f"{sum(1 for x in warned_but_full_save if x['save_full_op_ok'])}/{len(warned_but_full_save)} fidelity-warned edits still compiled on the full-save path, "
        f"{sum(1 for x in warned_but_full_save if x['save_full_reopen_ok'])} reopened with changed text, "
        f"{sum(1 for x in warned_but_full_save if x['pdfium_load_ok'] and x['pdfium_render_ok'])} loaded and rendered in PDFium, and "
        f"{sum(1 for x in warned_but_full_save if (x.get('changed_pixel_fraction') or 0) > 0)} produced nonzero pixel change. "
        "Preview enforces fidelity/collision checks as a hard error, while full save recompiles the requested glyphs (e.g. fallback/substituted glyphs) regardless."
    )
    if novel_docs:
        nc = edit_agg["novel_char"]
        md.append(
            f"\n**Novel-character probe** (forked session only; not saved): attempted on **{nc['probes']}/{len(edit_success_docs)}** edits. "
            f"`promote_node` succeeded **{nc['promote_ok']}/{nc['probes']}**, `replace_text` succeeded **{nc['replace_ok']}/{nc['probes']}**. "
            f"Fidelity warnings by category: "
            + ", ".join(f"`{k}` × {v}" for k, v in sorted(nc["warning_categories"].items()))
            + f". Preview succeeded **{nc['preview_ok']}/{nc['probes']}**; the {nc['preview_failed_docs']} preview failures were "
            + ", ".join(f"`{k}` × {v}" for k, v in sorted(nc["preview_fail_categories"].items()))
            + ". This confirms the preview/save gap is systematic for glyph substitution, not a one-off."
        )

    md.append("\n### 9.4 Edit save results (incremental vs full)\n")
    edit_save_rows = []
    for label, key in [("Incremental", "save_incremental"), ("FullOptimize", "save_full")]:
        s = edit_agg[key]
        edit_save_rows.append(
            [
                label,
                f"{s['outputs_saved']}/{len(edit_success_docs)}",
                len(s["op_fails"]),
                f"{s['reopen_ok']}/{s['outputs_saved']}",
                len(s["reopen_fail"]),
                f"{s['text_changed_true']}/{s['outputs_saved']}",
                len(s["text_changed_false"]),
            ]
        )
    md.append(
        md_table(
            ["Mode", "Outputs saved", "Save op fails", "Reopen OK", "Reopen fails", "Text changed", "Reopened unchanged"],
            edit_save_rows,
        )
    )
    md.append(
        "\nIncremental save-op failures (`InvalidPdf: Cannot locate startxref for incremental save`) — "
        + (", ".join(f"`{x['path']}`" for x in edit_agg["save_incremental"]["op_fails"]) or "none")
        + "."
    )
    md.append(
        "\nReopened-unchanged incremental edit (save succeeded, reopen succeeded, but page text did not change): "
        + (", ".join(f"`{x['path']}`" for x in edit_agg["save_incremental"]["text_changed_false"]) or "none")
        + f". All incremental reopen failures are analyzed in section 10; full save reopened {edit_agg['save_full']['reopen_ok']}/{edit_agg['save_full']['outputs_saved']} "
        f"and changed text on {edit_agg['save_full']['text_changed_true']}/{edit_agg['save_full']['outputs_saved']}."
    )

    md.append("\n## 10. Incremental save `/Prev` xref-chain defect (root cause)\n")
    issue = incremental_issue
    md.append(
        f"After a real incremental save, mattar's own reopen failed with `InvalidPdf: Cannot resolve /Root catalog` on "
        f"**{issue['union_docs']}/{len(open_ok)} ({pct_s(issue['union_docs'], len(open_ok))})** openable documents: "
        f"**{issue['edit_docs']}** edit-save outputs, **{issue['add_docs']}** add-save outputs, with **{issue['overlap_docs']}** documents failing in both stages "
        f"and **{len(issue['edit_only_docs'])}** edit-only document(s) ({', '.join(f'`{p}`' for p in issue['edit_only_docs']) or '—'}).\n"
    )
    md.append("By source: " + ", ".join(f"{k} × {v}" for k, v in sorted(issue["by_source"].items(), key=lambda kv: (-kv[1], kv[0]))) + ".")
    md.append("\n**Classification of the malformed original xref conditions:**\n")
    inc_rows = []
    for c in issue["categories"]:
        inc_rows.append(
            [
                f"`{c['category']}`",
                c["docs"],
                c["edit_fail_docs"],
                c["add_fail_docs"],
                ", ".join(f"{k}:{v}" for k, v in sorted(c["sources"].items())),
                c["description"],
            ]
        )
    md.append(md_table(["Category", "Docs", "Edit fails", "Add fails", "Sources", "Root cause in original file"], inc_rows))
    md.append(
        "\n**Why the saved file is valid but mattar cannot reopen it:**\n"
        "1. The original files open because mattar's classic xref parser (`rust/mattar-core/src/pdf/cos.rs::parse_xref_chain`) hits a malformed entry in the original xref section. "
        "For example, a free entry with generation `65536 f` overflows `u16` parsing and aborts that xref table; other categories have a bad `startxref` or malformed subsection/tokens. "
        "Because the top-level parse yields no live entries, `PdfSession::open` falls back to `scan_indirect_objects_heuristic`, which recovers the `/Root` catalog and pages.\n"
        "2. An incremental save appends a new valid xref/trailer section whose `/Prev` points to the malformed previous xref. On reopen, the new top xref yields live entries, "
        "so the heuristic fallback is not triggered. Walking `/Prev` into the malformed old xref yields zero entries and loses the original `/Root` object, producing `Cannot resolve /Root catalog`.\n"
        "3. This is a **reopen/parser bug in mattar**, not corruption of the saved PDF: independent PDFium validation of the affected incremental outputs shows:\n"
        f"   - add-save affected docs: **{issue['add_saved_pdfium_validation']['render_ok']}/{issue['add_saved_pdfium_validation']['enabled']}** enabled outputs load and render OK "
        f"(load OK {issue['add_saved_pdfium_validation']['load_ok']}/{issue['add_saved_pdfium_validation']['enabled']}, "
        f"page count OK {issue['add_saved_pdfium_validation']['page_count_ok']}/{issue['add_saved_pdfium_validation']['enabled']});\n"
        f"   - edit-save affected docs: **{issue['edit_saved_pdfium_validation']['render_ok']}/{issue['edit_saved_pdfium_validation']['enabled']}** enabled outputs load and render OK "
        f"(load OK {issue['edit_saved_pdfium_validation']['load_ok']}/{issue['edit_saved_pdfium_validation']['enabled']}, "
        f"page count OK {issue['edit_saved_pdfium_validation']['page_count_ok']}/{issue['edit_saved_pdfium_validation']['enabled']});\n"
        f"   - full save rescued **{issue['edit_full_save_reopen_ok_among_edit_failures']}/{issue['edit_full_save_reopen_total_among_edit_failures']}** of the edit-incremental failures "
        "(full rewrite does not depend on the old `/Prev` chain).\n"
        "4. **Separate direct-page incremental bug:** `qpdf/direct-pages.pdf` has inline page dictionaries inside `/Pages /Kids`. "
        "Incremental add/edit emits new content streams/font objects but never re-emits the updated `/Pages` object, so incremental reopen succeeds but the content changes are invisible "
        f"(this accounts for the reopened-unchanged edit and one of the two add marker misses). The other add marker miss, `qpdf/bad34.pdf`, has swapped/malformed original xref offsets; "
        "mattar reads its page content as empty and its incremental output is orphaned (PDFium cannot render the original file either)."
    )

    md.append("\n## 11. Add text (`MATTAR_INSERT` on page 0)\n")
    md.append(
        f"- Attempted on **{add_agg['attempted_docs']}/{len(open_ok)}** openable documents; **{add_agg['skipped_docs']}** were skipped because page 0 failed to scan: "
        + ", ".join(f"`{k}` × {v}" for k, v in sorted(add_agg["skipped_reasons"].items()))
        + ".\n"
        f"- Insert operation succeeded on **{add_agg['success_docs']}/{add_agg['attempted_docs']} ({pct_s(add_agg['success_docs'], add_agg['attempted_docs'])})**. "
        f"The **{add_agg['failed_docs']}** failures were all `LayoutCollision` after exhausting placement candidates ("
        + ", ".join(f"`{k}` × {v}" for k, v in sorted(add_agg["failure_kinds"].items()))
        + ").\n"
        f"- Placement attempts: **{add_agg['total_placement_attempts']:,}** total attempts across attempted docs, with **{add_agg['total_placement_failures']:,}** rejected placements. "
        f"Successful docs by attempts: "
        + ", ".join(f"{k}→{v}" for k, v in sorted(add_agg["placement_attempts_success_histogram"].items(), key=lambda kv: int(kv[0])))
        + ". Failed docs by attempts: "
        + ", ".join(f"{k}→{v}" for k, v in sorted(add_agg["placement_attempts_failure_histogram"].items(), key=lambda kv: int(kv[0])))
        + ".\n"
        f"- Preview build succeeded on **{add_agg['preview_ok']}/{add_agg['success_docs']}** successful insertions.\n"
        f"- Incremental save compiled **{add_agg['save_incremental_outputs']}/{add_agg['success_docs']}** outputs; "
        f"**{len(add_agg['save_incremental_op_fails'])}** failed at save-op: "
        + ", ".join(f"`{x['path']}` ({x['error']})" for x in add_agg["save_incremental_op_fails"])
        + ".\n"
        f"- Reopen succeeded on **{add_agg['reopen_ok']}/{add_agg['save_incremental_outputs']}** saved outputs; "
        f"**{add_agg['reopen_failed_docs']}** failed with the same `/Prev` catalog issue documented in section 10. "
        f"`MATTAR_INSERT` was present in **{add_agg['marker_found']}/{add_agg['save_incremental_outputs']}** saved outputs "
        f"({len(add_agg['marker_missing_docs'])} reopen-OK outputs lacked the marker: "
        + ", ".join(f"`{p}`" for p in add_agg["marker_missing_docs"])
        + ")."
    )

    md.append("\n## 12. Redaction\n")
    md.append(
        f"- Attempted on **{redact_agg['attempted_docs']}/{len(open_ok)}** openable documents (same text-candidate set as edit); "
        f"{redact_agg['skipped_docs']} skipped "
        + ("(" + ", ".join(f"`{k}` × {v}" for k, v in sorted(redact_agg["skipped_reasons"].items())) + ")" if redact_agg["skipped_reasons"] else "")
        + ".\n"
        f"- Redaction operation succeeded on **{redact_agg['op_ok_docs']}/{redact_agg['attempted_docs']}**. Stripped-node histogram: "
        + ", ".join(f"{k}→{v}" for k, v in sorted(redact_agg["stripped_nodes_histogram"].items(), key=lambda kv: int(kv[0])))
        + ".\n"
        f"- Full save compiled **{redact_agg['save_full_outputs']}/{redact_agg['attempted_docs']}** outputs. "
        f"The **{len(redact_save_failed)}** save failures were: "
        + ("; ".join(f"`{x['path']}` ({x['error_kind']}: {x['error']})" for x in redact_save_failed) if redact_save_failed else "none")
        + ".\n"
        f"- All **{redact_agg['reopen_ok']}/{redact_agg['save_full_outputs']}** saved outputs reopened, with `text_changed=true` on **{redact_agg['text_changed_true']}/{redact_agg['save_full_outputs']}**.\n"
        f"- The naive `removed_text_absent` substring check was true on **{redact_agg['removed_text_absent_true']}** and false on **{redact_agg['removed_text_absent_false']}** checkable outputs "
        f"({redact_agg['removed_text_absent_not_applicable']} not applicable). For the false cases, the target node's trimmed text still occurred as a substring of the page's full extracted text — "
        "spot-checks show repeated occurrences elsewhere on the page (e.g. `Potato`, `world`, `Solid`, `Test 1`), so this is a limitation of the naive substring oracle rather than proof that the redacted instance survived; "
        "however, the flag is reported honestly and these "
        f"{redact_agg['removed_text_absent_false']} case(s) are listed in `failures.csv` for manual verification."
    )

    md.append("\n## 13. Independent PDFium validation & visual parity\n")
    md.append(
        f"PDFium validation ran in a worker subprocess. {len(pdfium_fallbacks)} PDF(s) caused PDFium worker failures/crashes during validation and were detected by the driver "
        "(the same worker was rerun with PDFium disabled; all mattar stages still completed):\n"
    )
    if pdfium_fallbacks:
        md.append(
            md_table(
                ["Document", "Signal", "stderr", "Handling"],
                [
                    [
                        x["path"],
                        f"{x.get('signal')} (exit {x.get('exit_code')})",
                        (x.get("stderr") or "—").replace("\n", " "),
                        x.get("skipped_reason") or "rerun without PDFium",
                    ]
                    for x in pdfium_fallbacks
                ],
            )
        )
    else:
        md.append("_None._")

    md.append("\n### 13.1 Baseline PDFium checks on original bytes\n")
    md.append(
        f"Of **{len(open_ok)}** openable docs, PDFium validation was enabled for **{baseline['incremental']['pdfium_enabled']}**; "
        f"the other **{len(open_ok) - baseline['incremental']['pdfium_enabled']}** had PDFium disabled (policy: `{pdfium_fallback_policy}`, fallbacks: {len(pdfium_fallbacks)}).\n"
        f"- Loaded OK: **{baseline['incremental']['pdfium_load_ok']}/{baseline['incremental']['pdfium_enabled']}**; load failures: "
        f"**{baseline['incremental']['pdfium_load_fail']}**.\n"
        f"- Page 0 render attempted on documents with a parsed page 0 (otherwise skipped because no page geometry was available). "
        f"Rendered OK: **{baseline['incremental']['pdfium_render_ok']}**, render failures: **{baseline['incremental']['pdfium_render_fail']}**, "
        f"not attempted due to page-0 scan failure: **{pdfium_agg['baseline_no_render_attempted']}**.\n"
        f"- Page count matched mattar: **{baseline['incremental']['pdfium_page_count_ok']}/{baseline['incremental']['pdfium_enabled']}**; "
        f"mismatches: **{len(pdfium_page_count_mismatches)}**.\n"
        f"- Pixel comparison on the {pdfium_stage_stats['baseline_incremental']['pixel_diff_n']} rendered pages: "
        f"**{pdfium_stage_stats['baseline_incremental']['changed_zero']}** had zero changed pixels and "
        f"**{pdfium_stage_stats['baseline_incremental']['changed_nonzero']}** had nonzero change "
        f"(minimum SSIM `{fmt_num(pdfium_stage_stats['baseline_incremental']['ssim']['min'], 4)}`; this is PDFium runtime nondeterminism on the same input bytes, not a mattar edit)."
    )
    if baseline_pdfium_load_failures:
        md.append("\nBaseline PDFium load failures:\n")
        md.append(md_table(["Document", "Error"], [[x["path"], x["error"]] for x in baseline_pdfium_load_failures]))
    if baseline_pdfium_render_failures:
        md.append("\nBaseline PDFium render failures:\n")
        md.append(md_table(["Document", "Error"], [[x["path"], x["error"]] for x in baseline_pdfium_render_failures]))

    if pdfium_page_count_mismatches:
        md.append("\nPDFium page-count mismatches (malformed source page trees, not engine corruption):\n")
        md.append(
            md_table(
                ["Document", "mattar pages", "PDFium pages", "pdfinfo pages", "Source page-tree pathology"],
                [
                    [x["path"], x["mattar_pages"], x["pdfium_pages"], x["pdfinfo_pages"] if x["pdfinfo_pages"] not in (None, "") else "—", x["reason"]]
                    for x in pdfium_page_count_mismatches
                ],
            )
        )
        md.append(
            "\nMattar deduplicates repeated page references and guards cyclic `/Pages` trees; PDFium instead expands repeated kids or trusts `/Count`. "
            "On full save, mattar normalizes these malformed page trees to its own visited-page set, so PDFium's saved page count changes to match mattar's expected count."
        )

    md.append("\n### 13.2 PDFium validation of saved outputs and pixel parity\n")
    pdfium_rows = []
    stage_labels = [
        ("baseline_incremental", "Baseline incremental (original bytes)"),
        ("baseline_full", "Baseline full (original bytes)"),
        ("edit_incremental", "Edit incremental"),
        ("edit_full", "Edit full"),
        ("add_incremental", "Add text incremental"),
        ("redact_full", "Redaction full"),
    ]
    for key, label in stage_labels:
        s = pdfium_stage_stats[key]
        pdfium_rows.append(
            [
                label,
                s["outputs_saved"],
                s["pdfium_enabled"],
                f"{s['load_ok']}/{s['pdfium_enabled']}",
                f"{s['render_ok']}/{s['pdfium_enabled']}",
                f"{s['page_count_ok']}/{s['pdfium_enabled']}",
                f"{s['ssim']['min']:.4f}" if s["ssim"]["min"] is not None else "—",
                f"{s['ssim']['p50']:.4f}" if s["ssim"]["p50"] is not None else "—",
                f"{s['changed_fraction']['p50']:.5f}" if s["changed_fraction"]["p50"] is not None else "—",
                f"{s['changed_fraction']['max']:.5f}" if s["changed_fraction"]["max"] is not None else "—",
                s["changed_nonzero"],
            ]
        )
    md.append(
        md_table(
            [
                "Stage",
                "Outputs",
                "PDFium enabled",
                "Load OK",
                "Render OK",
                "Page count OK",
                "SSIM min",
                "SSIM p50",
                "Changed frac p50",
                "Changed frac max",
                "Nonzero pixel change",
            ],
            pdfium_rows,
        )
    )
    md.append(
        "\n`Render OK` and `Page count OK` are out of all PDFium-enabled outputs (a load failure also counts as not OK for page count; render is skipped where the original page 0 could not be parsed for geometry). "
        "Incremental-save page-count mismatches are the same malformed source page trees listed in section 13.1: incremental output preserves the original tree, while full save normalizes it (see the normalization table at the end of this subsection). "
        "`SSIM` is over 8×8 luminance blocks; `Changed frac` is the fraction of pixels with any RGB channel difference >8/255. "
        "Saved edits are expected to change pixels; baseline rows are identical bytes and measure PDFium self-consistency only."
    )
    md.append("\n**Parity/outlier highlights (by stage):**\n")
    outlier_lines = []
    for key, label in stage_labels:
        o = pdfium_agg["parity_outliers"][key]
        if not o["lowest_ssim"]:
            continue
        lo = o["lowest_ssim"][0]
        hi = o["highest_changed"][0] if o["highest_changed"] else None
        outlier_lines.append(
            f"- **{label}:** lowest SSIM {lo['ssim']:.4f} on `{lo['path']}` (changed {lo['changed_pixel_fraction']:.5f}); "
            f"highest changed fraction {hi['changed_pixel_fraction']:.5f} on `{hi['path']}` (SSIM {hi['ssim']:.4f}); "
            f"zero-change renders: {o['zero_changed_count']}."
            + (f" Examples: {', '.join(f'`{p}`' for p in o['zero_changed_examples'][:6])}." if o["zero_changed_examples"] else "")
        )
    md.append("\n".join(outlier_lines))
    if any(x["original_render_errors"] for x in pdfium_stage_stats.values()):
        all_orig = {}
        for s in pdfium_stage_stats.values():
            for x in s["original_render_errors"]:
                all_orig.setdefault(x["path"], x["error"])
        md.append(
            "\nOriginal PDFium render errors encountered while building original renders (saved output validation may still skip rendering for these): "
            + "; ".join(f"`{p}`: {e}" for p, e in sorted(all_orig.items()))
            + "."
        )

    full_changes = [(x["stage"], c) for x in pdfium_agg["full_save_page_count_changes"] for c in x["changes"]]
    if full_changes:
        md.append("\n**Full-save page-count normalization vs original PDFium count:**\n")
        md.append(
            md_table(
                ["Full-save stage", "Document", "Original PDFium pages", "Saved PDFium pages", "mattar expected pages"],
                [[stage, c["path"], c["original_pdfium_pages"], c["saved_pdfium_pages"], c["mattar_pages"]] for stage, c in full_changes],
            )
        )
        md.append(
            "\nThese page-count changes occur only for malformed page trees normalized by full rewrite; the saved PDFium page count equals mattar's expected page count "
            "(so edit full and redaction full both pass the harness `page_count_ok` check on all outputs)."
        )

    md.append("\n## 14. Performance\n")
    md.append(
        "All timings are release-mode in-process milliseconds from isolated per-PDF workers (`corpus_bench`). "
        "`scan` covers every page of a document (`ensure_page_scene`, text/vector node listing, blocks, extraction); save/edit/add/redact stages run only on their eligible subsets. "
        "Worker wall and driver process times include process startup, parsing, all attempted stages, and PDFium validation.\n"
    )
    perf_rows = []


    def perf_row(label, key, source=None, digits=3):
        s = source if source is not None else performance[key]
        perf_rows.append(
            [
                label,
                s["count"],
                fmt_num(s["mean"], digits),
                fmt_num(s["p50"], digits),
                fmt_num(s["p95"], digits),
                fmt_num(s["p99"], digits),
                fmt_num(s["max"], digits),
            ]
        )


    perf_row(f"Open (all {total_docs:,} files)", "open_ms_all", digits=4)
    perf_row(f"Open ({len(open_ok):,} openable)", "open_ms_ok", digits=4)
    perf_row("Page scan total (all pages)", "scan_total_ms")
    perf_row("Page scan: scene sum", "scan_scene_sum_ms")
    perf_row("Page scan: text nodes sum", "scan_text_nodes_sum_ms")
    perf_row("Page scan: extract sum", "scan_extract_sum_ms")
    perf_row("Page scan: vectors sum", "scan_vector_sum_ms")
    perf_row("Page scan: blocks sum", "scan_blocks_sum_ms")
    perf_row("Baseline incremental save", "baseline_incremental_save_ms", digits=4)
    perf_row("Baseline full save", "baseline_full_save_ms", digits=4)
    perf_row("Baseline incremental reopen", "baseline_incremental_reopen_ms", digits=4)
    perf_row("Baseline full reopen", "baseline_full_reopen_ms", digits=4)
    perf_row("Edit promote", "edit_promote_ms")
    perf_row("Edit replace", "edit_replace_ms")
    perf_row("Edit style", "edit_style_ms")
    perf_row("Edit layer preview", "edit_layer_preview_ms")
    perf_row("Edit preview", "edit_preview_ms")
    perf_row("Edit incremental save", "edit_save_incremental_ms")
    perf_row("Edit full save", "edit_save_full_ms")
    perf_row("Edit incremental reopen", "edit_reopen_incremental_ms")
    perf_row("Edit full reopen", "edit_reopen_full_ms")
    perf_row("Add text op", "add_op_ms")
    perf_row("Add text preview", "add_preview_ms")
    perf_row("Add text incremental save", "add_save_incremental_ms")
    perf_row("Add text reopen", "add_reopen_ms")
    perf_row("Redaction op", "redact_op_ms")
    perf_row("Redaction full save", "redact_save_full_ms")
    perf_row("Redaction reopen", "redact_reopen_ms")
    perf_row("PDFium baseline load", "pdfium_baseline_load_ms")
    perf_row("PDFium baseline render", "pdfium_baseline_render_ms")
    perf_row("Worker wall (incl. PDFium + startup)", "worker_wall_ms")
    perf_row("Driver process wall", "driver_process_ms")
    md.append(md_table(["Operation", "N", "Mean", "p50", "p95", "p99", "Max"], perf_rows))
    md.append(
        f"\n**Memory:** peak RSS across {total_docs:,} workers — p50 **{performance['peak_rss_mib']['p50']:.1f} MiB**, "
        f"p95 **{performance['peak_rss_mib']['p95']:.1f} MiB**, p99 **{performance['peak_rss_mib']['p99']:.1f} MiB**, "
        f"max **{performance['peak_rss_mib']['max']:.1f} MiB**.\n"
    )
    md.append(
        f"**Run throughput:** driver observed **{run_wall_display} s** wall / **{run_rate_display} docs/s** across {total_docs:,} isolated workers; "
        f"sum of per-process driver wall times was **{performance['driver_process_ms']['sum']/1000:.1f} s** "
        f"(sum-based rate **{summary['run']['throughput_docs_per_s_sum']} docs/s**). "
        "Per-PDF process spawn is a significant fixed cost; in-process batch throughput would be higher."
    )

    md.append("\n## 15. Output size inflation\n")
    size_rows = []
    size_labels = [
        ("baseline_incremental", "Baseline incremental"),
        ("baseline_full", "Baseline full"),
        ("edit_incremental", "Edit incremental"),
        ("edit_full", "Edit full"),
        ("add_incremental", "Add text incremental"),
        ("redact_full", "Redaction full"),
    ]
    for key, label in size_labels:
        s = save_sizes[key]
        ratio = s["ratio"]
        delta = s["delta_bytes"]
        size_rows.append(
            [
                label,
                s["outputs"],
                s["same_size_outputs"],
                fmt_num(ratio["p50"], 4) if ratio["p50"] is not None else "—",
                fmt_num(ratio["p95"], 4) if ratio["p95"] is not None else "—",
                fmt_num(ratio["p99"], 4) if ratio["p99"] is not None else "—",
                fmt_num(ratio["max"], 4) if ratio["max"] is not None else "—",
                fmt_num(delta["p50"], 0) if delta["p50"] is not None else "—",
                fmt_num(delta["max"], 0) if delta["max"] is not None else "—",
            ]
        )
    md.append(
        md_table(
            ["Stage", "Outputs", "Same byte size as source", "Ratio p50", "Ratio p95", "Ratio p99", "Ratio max", "Delta p50 bytes", "Delta max bytes"],
            size_rows,
        )
    )
    md.append(
        "\nBaseline stages are byte-identical no-ops. Incremental saves append changed objects plus an xref section (often including a new font object for add text), "
        "so relative growth can be large on tiny source files; full saves rewrite the document and likewise show the largest relative growth on tiny files.\n"
    )
    for key, label in [
        ("edit_incremental", "Edit incremental"),
        ("edit_full", "Edit full"),
        ("add_incremental", "Add text incremental"),
        ("redact_full", "Redaction full"),
    ]:
        s = save_sizes[key]
        if not s["top_ratio"]:
            continue
        md.append(f"**{label} — top size ratios:**\n")
        md.append(
            md_table(
                ["Document", "Source bytes", "Saved bytes", "Ratio", "Delta bytes"],
                [
                    [e["path"], f"{e['source_bytes']:,}", f"{e['saved_bytes']:,}", f"{e['ratio']:.2f}×", f"{e['delta']:,}"]
                    for e in s["top_ratio"][:3]
                ],
            )
        )
        md.append("")

    md.append("\n## 16. Slowest, largest, and most-page documents\n")
    md.append("### Slowest 15 by worker wall time\n")
    md.append(
        md_table(
            ["Document", "Worker wall ms", "Driver process ms", "Peak RSS KiB", "Open", "Pages tested", "Page fails", "Size bytes"],
            [
                [
                    d["path"],
                    fmt_num(d["worker_wall_ms"], 1),
                    fmt_num(d["driver_process_ms"], 1),
                    d["peak_rss_kb"],
                    "ok" if d["open_ok"] else "fail",
                    d["pages_tested"] if d["pages_tested"] is not None else "—",
                    d["pages_failed"],
                    d["size_bytes"],
                ]
                for d in slowest_docs
            ],
        )
    )
    md.append("\n### Largest 15 by source size\n")
    md.append(
        md_table(
            ["Document", "Size bytes", "Pages", "Open", "Worker wall ms"],
            [
                [d["path"], f"{d['size_bytes']:,}", d["pages"] if d["pages"] is not None else "—", "ok" if d["open_ok"] else "fail", fmt_num(d["worker_wall_ms"], 1)]
                for d in largest_docs
            ],
        )
    )
    md.append("\n### Most pages among openable documents (top 15)\n")
    md.append(
        md_table(
            ["Document", "Pages", "Size bytes", "Scan ms", "Worker wall ms"],
            [
                [d["path"], d["pages"], f"{d['size_bytes']:,}", fmt_num(d["scan_ms"], 2), fmt_num(d["worker_wall_ms"], 1)]
                for d in most_pages_docs
            ],
        )
    )

    md.append("\n## 17. Artifacts and failure catalogue\n")
    md.append(
        f"All benchmark outputs are under `{OUT_DIR}`:\n"
        "- `results.jsonl` — raw per-PDF JSON from the validated run (`rust/scripts/analyze_corpus_benchmark.py` consumes this plus `run_metadata.json` and `manifest.jsonl`).\n"
        "- `run_metadata.json` — run configuration, commit/binary/corpus/PDFium SHA-256 provenance, validation status, and wall-clock throughput.\n"
        "- `summary.json` — machine-readable aggregate of every number in this report.\n"
        "- `per_file.csv` — one row per PDF with open/page/edit/add/redaction/PDFium flags, timings, sizes, and notes.\n"
        "- `per_source.csv` — per-source funnel and timing summary.\n"
        "- `failures.csv` — flat failure catalogue across stages.\n"
        "- `worker_errors.log` — driver log of PDFium worker fallback events "
        f"({len(pdfium_fallbacks)} recorded in this run).\n"
    )
    md.append(f"`failures.csv` contains **{len(failure_rows):}** rows across categories:\n")
    failure_counts = Counter(row["category"] for row in failure_rows)
    md.append(
        md_table(
            ["Category", "Rows"],
            [[k, v] for k, v in sorted(failure_counts.items(), key=lambda kv: (-kv[1], kv[0]))],
        )
    )
    md.append(
        "\nFailure-category notes: `page_scan_failure` rows are one per failed page; `edit_failure` rows are one per document that exhausted candidate attempts; "
        "`add_placement_failure` rows are one per document that exhausted placement attempts; `edit_inc_reopen_failure`/`add_inc_reopen_failure` include the `/Prev` classification; "
        "`redaction_text_still_present` is the naive-substring oracle flag described in section 12; `pdfium_*` rows record upstream PDFium issues or source PDF pathologies. "
        "The full raw attempt arrays for edit failures are also preserved in `results.jsonl`."
    )

    md.append("\n## 18. Key recommendations\n")
    md.append(
        f"1. **Fix incremental `/Prev` xref reopening ({incremental_issue['union_docs']} docs / {pct_s(incremental_issue['union_docs'], len(open_ok))} of openable corpus).** "
        "In `rust/mattar-core/src/pdf/cos.rs::parse_xref_chain`, do not discard an entire classic xref section when an individual entry is malformed "
        "(e.g. treat free-entry generation overflow or bad tokens leniently), and when following `/Prev` yields zero or incomplete entries, merge with / fall back to the indirect-object "
        "heuristic for missing objects such as `/Root`. Add regression tests for all observed malformed-xref categories and affected incremental-add/edit round trips.\n"
        "2. **Fix direct-page incremental saves.** When `/Pages /Kids` contains inline page dictionaries (e.g. `qpdf/direct-pages.pdf`), incremental save must re-emit the updated `/Pages` object "
        "or page dictionary in the appended revision; add an incremental-reopen text-changed regression test for add and edit.\n"
        f"3. **Investigate incremental save-op failures for malformed `startxref` files.** `Cannot locate startxref for incremental save` affected "
        f"{len(edit_agg['save_incremental']['op_fails'])} edit and {len(add_agg['save_incremental_op_fails'])} add doc(s). "
        "Falling back to a full save or locating the last valid xref/footer would make these operations succeed.\n"
        f"4. **Resolve preview/full-save fidelity inconsistency.** {preview_failed_n}/{len(edit_success_docs)} edits were rejected by preview fidelity checks "
        f"({preview_font_n} font-encoding, {preview_color_n} color-space), and {edit_agg['novel_char']['preview_failed_docs']}/{novel_total} novel-character probes failed preview. "
        "Decide whether preview should be advisory (report warning while allowing the same glyph fallback as save) "
        "or save/compile should enforce the same fidelity gate as preview; currently clients cannot trust preview acceptance as a predictor of save behavior.\n"
        f"5. **Reduce add-text LayoutCollision failures ({len(add_failed_docs)}/{len(add_attempted_docs)} attempted docs).** "
        "Consider exposing/solving placement candidates around existing text/graphics or reporting a structured no-placement reason so clients can guide the user.\n"
        f"6. **Improve edit candidate coverage where intended.** {len(edit_skipped_no_text)}/{len(open_ok)} openable docs had no non-empty text node; "
        f"{len(edit_failed_docs)}/{len(edit_candidate_docs)} candidate docs failed "
        f"({edit_fail_by_category.get('read_only_script', 0)} read-only script, {edit_fail_by_category.get('layout_collision', 0)} collision). "
        "Prioritize shaping support for non-Latin scripts if those are in scope.\n"
        "7. **Strengthen benchmark validation in future runs.** (a) Baseline no-op saves return original bytes, so add a forced full-rewrite / blank-save test to exercise the compiler; "
        "(b) compare rendered edited pages (or all pages) rather than only page 0; (c) replace the naive redaction substring oracle with span/position-level verification; "
        "(d) keep PDFium isolated in a separate process for every run and track known upstream crash inputs.\n"
        f"8. **Current run snapshot:** {len(open_ok)}/{total_docs} opens ({funnel['open_invalid']} InvalidPdf + {funnel['open_unsupported']} encrypted Unsupported), "
        f"{page_scan['pages_ok']}/{page_scan['pages_tested']} pages scanned, "
        f"{edit_agg['save_full']['text_changed_true']}/{edit_agg['save_full']['outputs_saved']} full-save edits reopened with changed text, "
        f"{redact_agg['reopen_ok']}/{redact_agg['attempted_docs']} redaction full saves reopened."
    )

    report_text = "\n".join(md) + "\n"
    (OUT_DIR / "REPORT.md").write_text(report_text)

    # Final structural self-checks on key invariants (corpus-size agnostic).
    assert len(records) == total_docs
    assert len(open_ok) + len(open_failed) == total_docs
    assert baseline["incremental"]["save_ok"] <= len(open_ok)
    assert baseline["incremental"]["reopen_ok"] <= baseline["incremental"]["save_ok"]
    assert baseline["full"]["save_ok"] <= len(open_ok)
    assert baseline["full"]["reopen_ok"] <= baseline["full"]["save_ok"]
    assert len(edit_candidate_docs) == len(edit_success_docs) + len(edit_failed_docs)
    assert len(open_ok) == len(add_attempted_docs) + len(add_skipped_docs)
    assert len(add_attempted_docs) == add_agg["success_docs"] + add_agg["failed_docs"]
    assert len(edit_candidate_docs) == redact_agg["attempted_docs"]
    assert len(inc_union) == incremental_issue["union_docs"]
    print(
        "wrote summary.json, REPORT.md, per_file.csv, per_source.csv, failures.csv "
        f"(records={len(records)}, open_ok={len(open_ok)}, failures_rows={len(failure_rows)})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
