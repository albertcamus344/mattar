#!/usr/bin/env python3
"""Compare a corpus benchmark summary.json against a known baseline.

By default this implements the conventional CI split:
  - Correctness / support-rate regressions (worker failures, invalid run
    metadata, new PDFium crashes, or drops in open/scan/edit/save/reopen
    counts) are HARD failures (exit code 1).
  - Latency, peak RSS, and output-size ratio increases above a configurable
    threshold are SOFT warnings (reported in Markdown/JSON, exit code 0 unless
    ``--fail-on-perf`` is passed) so noisy CI runners do not cause flaky PRs.
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

CORRECTNESS_HIGHER_IS_BETTER = (
    ("Open OK", ("overall_funnel", "open_ok")),
    ("Pages OK", ("overall_funnel", "pages_ok")),
    ("Edit OK", ("overall_funnel", "edit_ok")),
    ("Edit preview OK", ("overall_funnel", "edit_preview_ok")),
    ("Edit full save outputs", ("overall_funnel", "edit_full_save_outputs")),
    ("Edit full reopen OK", ("overall_funnel", "edit_full_reopen_ok")),
    ("Edit full text changed", ("edit", "save_full", "text_changed_true")),
    ("Edit incremental save outputs", ("overall_funnel", "edit_inc_save_outputs")),
    ("Edit incremental reopen OK", ("overall_funnel", "edit_inc_reopen_ok")),
    (
        "Edit incremental text changed",
        ("edit", "save_incremental", "text_changed_true"),
    ),
    ("Add OK", ("overall_funnel", "add_ok")),
    ("Add incremental save outputs", ("overall_funnel", "add_inc_save_outputs")),
    ("Add incremental reopen OK", ("overall_funnel", "add_inc_reopen_ok")),
    ("Add marker found", ("overall_funnel", "add_marker_found")),
    ("Redact op OK", ("overall_funnel", "redact_op_ok")),
    ("Redact full save outputs", ("overall_funnel", "redact_save_outputs")),
    ("Redact full reopen OK", ("overall_funnel", "redact_reopen_ok")),
    ("Redact full text changed", ("redact", "text_changed_true")),
)

CORRECTNESS_LOWER_IS_BETTER = (
    ("Open failed docs", ("run", "open_failed_docs")),
    ("Pages failed", ("run", "pages_failed")),
    ("PDFium fallbacks", ("run", "pdfium_fallbacks")),
)

PERF_LATENCY_METRICS = (
    ("Open OK p95 (ms)", ("performance", "open_ms_ok", "p95")),
    ("Page scan p95 (ms)", ("performance", "scan_total_ms", "p95")),
    ("Edit full save p95 (ms)", ("performance", "edit_save_full_ms", "p95")),
    (
        "Edit inc save p95 (ms)",
        ("performance", "edit_save_incremental_ms", "p95"),
    ),
    (
        "Add inc save p95 (ms)",
        ("performance", "add_save_incremental_ms", "p95"),
    ),
    ("Redact full save p95 (ms)", ("performance", "redact_save_full_ms", "p95")),
    ("Worker wall p95 (ms)", ("performance", "worker_wall_ms", "p95")),
)

PERF_MEMORY_METRICS = (
    ("Peak RSS p95 (MiB)", ("performance", "peak_rss_mib", "p95")),
    ("Peak RSS max (MiB)", ("performance", "peak_rss_mib", "max")),
)

PERF_SIZE_METRICS = (
    ("Edit inc size ratio p95", ("save_sizes", "edit_incremental", "ratio", "p95")),
    ("Edit full size ratio p95", ("save_sizes", "edit_full", "ratio", "p95")),
    ("Add inc size ratio p95", ("save_sizes", "add_incremental", "ratio", "p95")),
    ("Redact full size ratio p95", ("save_sizes", "redact_full", "ratio", "p95")),
)


def dig(obj: object, path: tuple[str, ...]):
    cur = obj
    for key in path:
        if isinstance(cur, dict) and key in cur:
            cur = cur[key]
        else:
            return None
    return cur


def _is_num(value: object) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _fmt(value: object, digits: int = 2) -> str:
    if not _is_num(value):
        return "—"
    if isinstance(value, int):
        return f"{value:,}"
    return f"{value:,.{digits}f}"


def _pct_delta(base: float, cand: float) -> float | None:
    if base == 0:
        return None if cand == 0 else float("inf")
    return 100.0 * (cand - base) / base


def _load_json(path: Path, label: str) -> dict:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except OSError as exc:
        raise SystemExit(f"ERROR: cannot read {label} ({path}): {exc}") from exc
    except json.JSONDecodeError as exc:
        raise SystemExit(f"ERROR: invalid JSON in {label} ({path}): {exc}") from exc
    if not isinstance(data, dict):
        raise SystemExit(f"ERROR: {label} must be a JSON object: {path}")
    return data


def _md_table(headers: list[str], rows: list[list[str]]) -> str:
    lines = [
        "| " + " | ".join(headers) + " |",
        "|" + "|".join("---" for _ in headers) + "|",
    ]
    for row in rows:
        lines.append("| " + " | ".join(row) + " |")
    return "\n".join(lines)


def _check_perf_group(
    metrics: tuple[tuple[str, tuple[str, ...]], ...],
    baseline: dict,
    candidate: dict,
    *,
    warn_pct: float,
    min_abs_delta: float,
    digits: int,
) -> tuple[list[dict], list[str]]:
    rows: list[dict] = []
    warnings: list[str] = []
    for label, path in metrics:
        b = dig(baseline, path)
        c = dig(candidate, path)
        if not (_is_num(b) and _is_num(c)):
            continue
        delta = float(c) - float(b)
        pct = _pct_delta(float(b), float(c))
        status = "unchanged"
        if delta > 0 and delta >= min_abs_delta and (pct is None or pct >= warn_pct):
            status = "warning"
            pct_str = "∞" if pct == float("inf") else f"{pct:+.1f}%"
            warnings.append(
                f"{label}: {_fmt(b, digits)} → {_fmt(c, digits)} ({pct_str})"
            )
        elif delta < 0 and abs(delta) >= min_abs_delta and (
            pct is not None and pct <= -warn_pct
        ):
            status = "improved"
        rows.append(
            {
                "metric": label,
                "baseline": b,
                "candidate": c,
                "delta": round(delta, 4),
                "delta_pct": None if pct in (None, float("inf")) else round(pct, 2),
                "status": status,
            }
        )
    return rows, warnings


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument(
        "--candidate",
        type=Path,
        required=True,
        help="candidate summary.json path",
    )
    parser.add_argument(
        "--baseline",
        type=Path,
        required=True,
        help="baseline summary.json path",
    )
    parser.add_argument(
        "--metadata",
        type=Path,
        default=None,
        help="candidate run_metadata.json path (verifies validation.ok and worker_failures==0)",
    )
    parser.add_argument(
        "--corpus-mismatch",
        choices=("fail", "warn"),
        default="fail",
        help="behavior when baseline and candidate corpus sizes/hashes differ",
    )
    parser.add_argument(
        "--baseline-missing",
        choices=("warn", "fail"),
        default="warn",
        help="behavior when baseline summary.json does not exist yet",
    )
    parser.add_argument(
        "--perf-warn-pct",
        type=float,
        default=25.0,
        help="percentage regression threshold for soft latency/RSS/size warnings",
    )
    parser.add_argument(
        "--min-perf-delta-ms",
        type=float,
        default=2.0,
        help="minimum absolute latency regression in ms before warning",
    )
    parser.add_argument(
        "--min-rss-delta-mib",
        type=float,
        default=5.0,
        help="minimum absolute RSS regression in MiB before warning",
    )
    parser.add_argument(
        "--min-ratio-delta",
        type=float,
        default=0.05,
        help="minimum absolute size-ratio regression before warning",
    )
    parser.add_argument(
        "--fail-on-perf",
        action="store_true",
        help="treat performance/RSS/size warnings as hard failures",
    )
    parser.add_argument(
        "--markdown-out",
        type=Path,
        default=None,
        help="write a Markdown comparison report to this path",
    )
    parser.add_argument(
        "--json-out",
        type=Path,
        default=None,
        help="write a machine-readable JSON comparison report to this path",
    )
    return parser.parse_args()


def _write_optional(path: Path | None, text: str) -> None:
    if path is None:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")


def main() -> int:
    args = parse_args()
    candidate = _load_json(args.candidate.expanduser().resolve(), "candidate summary")

    hard_failures: list[str] = []
    warnings: list[str] = []

    if args.metadata is not None:
        meta = _load_json(args.metadata.expanduser().resolve(), "candidate metadata")
        worker_failures = dig(meta, ("counts", "worker_failures"))
        if worker_failures != 0:
            hard_failures.append(f"worker_failures={worker_failures!r} (expected 0)")
        val_ok = dig(meta, ("validation", "ok"))
        if val_ok is not True:
            hard_failures.append(f"run_metadata validation.ok={val_ok!r} (expected true)")

    baseline_path = args.baseline.expanduser().resolve()
    if not baseline_path.is_file():
        msg = f"baseline summary not found at {baseline_path}; skipping diff"
        if args.baseline_missing == "fail":
            hard_failures.append(msg)
        else:
            warnings.append(msg)
        status = "FAIL" if hard_failures else "NO_BASELINE"
        md_lines = [
            f"### Corpus Benchmark Comparison ({status})",
            "",
            f"- Candidate: `{args.candidate}` ({dig(candidate, ('corpus', 'files'))} PDFs)",
            f"- Baseline: `{baseline_path}` (not found)",
        ]
        if hard_failures:
            md_lines.extend(["", "**Hard failures:**"] + [f"- {x}" for x in hard_failures])
        if warnings:
            md_lines.extend(["", "**Notes:**"] + [f"- {x}" for x in warnings])
        md = "\n".join(md_lines) + "\n"
        _write_optional(args.markdown_out, md)
        _write_optional(
            args.json_out,
            json.dumps(
                {
                    "status": status,
                    "hard_failures": hard_failures,
                    "warnings": warnings,
                    "baseline_found": False,
                },
                indent=2,
            )
            + "\n",
        )
        print(md, end="")
        return 1 if hard_failures else 0

    baseline = _load_json(baseline_path, "baseline summary")

    b_files = dig(baseline, ("corpus", "files"))
    c_files = dig(candidate, ("corpus", "files"))
    b_sha = dig(baseline, ("corpus", "unique_sha256"))
    c_sha = dig(candidate, ("corpus", "unique_sha256"))
    if b_files != c_files or b_sha != c_sha:
        msg = (
            f"corpus mismatch: baseline files={b_files} unique_sha256={b_sha}, "
            f"candidate files={c_files} unique_sha256={c_sha}"
        )
        if args.corpus_mismatch == "fail":
            hard_failures.append(msg)
        else:
            warnings.append(msg)

    correctness_rows: list[dict] = []
    for label, path in CORRECTNESS_HIGHER_IS_BETTER:
        b = dig(baseline, path)
        c = dig(candidate, path)
        if not (_is_num(b) and _is_num(c)):
            continue
        delta = int(c) - int(b)
        if delta < 0:
            row_status = "regression"
            hard_failures.append(f"{label} regressed: {b:,} → {c:,} ({delta:+d})")
        elif delta > 0:
            row_status = "improved"
        else:
            row_status = "unchanged"
        correctness_rows.append(
            {
                "metric": label,
                "baseline": b,
                "candidate": c,
                "delta": delta,
                "status": row_status,
            }
        )

    for label, path in CORRECTNESS_LOWER_IS_BETTER:
        b = dig(baseline, path)
        c = dig(candidate, path)
        if not (_is_num(b) and _is_num(c)):
            continue
        delta = int(c) - int(b)
        if delta > 0:
            row_status = "regression"
            hard_failures.append(f"{label} regressed: {b:,} → {c:,} ({delta:+d})")
        elif delta < 0:
            row_status = "improved"
        else:
            row_status = "unchanged"
        correctness_rows.append(
            {
                "metric": label,
                "baseline": b,
                "candidate": c,
                "delta": delta,
                "status": row_status,
            }
        )

    lat_rows, lat_warnings = _check_perf_group(
        PERF_LATENCY_METRICS,
        baseline,
        candidate,
        warn_pct=args.perf_warn_pct,
        min_abs_delta=args.min_perf_delta_ms,
        digits=2,
    )
    mem_rows, mem_warnings = _check_perf_group(
        PERF_MEMORY_METRICS,
        baseline,
        candidate,
        warn_pct=args.perf_warn_pct,
        min_abs_delta=args.min_rss_delta_mib,
        digits=1,
    )
    size_rows, size_warnings = _check_perf_group(
        PERF_SIZE_METRICS,
        baseline,
        candidate,
        warn_pct=args.perf_warn_pct,
        min_abs_delta=args.min_ratio_delta,
        digits=4,
    )
    perf_rows = lat_rows + mem_rows + size_rows
    perf_warnings = lat_warnings + mem_warnings + size_warnings
    warnings.extend(perf_warnings)
    if args.fail_on_perf and perf_warnings:
        hard_failures.extend(f"[perf] {w}" for w in perf_warnings)

    status = "FAIL" if hard_failures else ("WARN" if warnings else "PASS")
    b_commit = str(dig(baseline, ("environment", "git_commit")) or "unknown")[:12]
    c_commit = str(dig(candidate, ("environment", "git_commit")) or "unknown")[:12]

    md_lines = [
        f"### Corpus Benchmark Comparison ({status})",
        "",
        f"- **Baseline:** `{b_commit}` ({_fmt(b_files)} PDFs) — `{baseline_path}`",
        f"- **Candidate:** `{c_commit}` ({_fmt(c_files)} PDFs) — `{args.candidate}`",
        f"- **Soft warning threshold:** +{args.perf_warn_pct:.0f}% (latency/RSS/size; "
        f"{'blocking' if args.fail_on_perf else 'non-blocking'})",
    ]
    if hard_failures:
        md_lines.extend(
            ["", "**Hard failures:**"] + [f"- {msg}" for msg in hard_failures]
        )
    if warnings:
        md_lines.extend(["", "**Warnings:**"] + [f"- {msg}" for msg in warnings])

    corr_table_rows = [
        [
            r["metric"],
            _fmt(r["baseline"]),
            _fmt(r["candidate"]),
            f"{r['delta']:+d}",
            r["status"],
        ]
        for r in correctness_rows
    ]
    md_lines.extend(
        [
            "",
            "#### Correctness / Support-Rate Counts",
            "",
            _md_table(
                ["Metric", "Baseline", "Candidate", "Delta", "Status"],
                corr_table_rows,
            ),
        ]
    )

    if perf_rows:
        perf_table_rows = []
        for r in perf_rows:
            pct = "—" if r["delta_pct"] is None else f"{r['delta_pct']:+.1f}%"
            perf_table_rows.append(
                [
                    r["metric"],
                    _fmt(r["baseline"], 3),
                    _fmt(r["candidate"], 3),
                    pct,
                    r["status"],
                ]
            )
        md_lines.extend(
            [
                "",
                "#### Performance, Memory & Output Size Trends (Soft Warning)",
                "",
                _md_table(
                    ["Metric", "Baseline", "Candidate", "Delta %", "Status"],
                    perf_table_rows,
                ),
            ]
        )

    md = "\n".join(md_lines) + "\n"
    _write_optional(args.markdown_out, md)
    _write_optional(
        args.json_out,
        json.dumps(
            {
                "status": status,
                "baseline_found": True,
                "baseline_commit": dig(baseline, ("environment", "git_commit")),
                "candidate_commit": dig(candidate, ("environment", "git_commit")),
                "hard_failures": hard_failures,
                "warnings": warnings,
                "correctness": correctness_rows,
                "performance": perf_rows,
            },
            indent=2,
        )
        + "\n",
    )
    print(md, end="")
    return 1 if hard_failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
