#!/usr/bin/env python3
"""Reliable end-to-end benchmark runner for the mattar-core PDF corpus.

The pipeline performs the following steps:
  1. Preflight-validates the corpus manifest, PDF coverage, file sizes, and
     SHA-256 hashes.
  2. Optionally builds the release ``corpus_bench`` worker with Cargo.
  3. Runs one isolated worker subprocess per PDF with a timeout. If a
     PDFium-enabled worker dies or times out, it records the failure and retries
     without PDFium so the mattar-core lifecycle still completes (unless
     ``--no-fallback`` or ``--require-pdfium`` is set).
  4. Validates every worker JSON record against the versioned schema in
     ``corpus_benchmark_common.py``.
  5. Atomically writes ``results.jsonl``, ``worker_errors.log``, and
     ``run_metadata.json`` containing complete run provenance and validation
     status.
  6. Re-validates the complete result set (exact manifest IDs, order, schema,
     embedded hashes, PDFium coverage/fallback policy) and refuses to proceed on
     any violation.
  7. Runs ``analyze_corpus_benchmark.py`` to generate ``summary.json``,
     ``REPORT.md``, and CSV artifacts (disable with ``--no-analyze``).

The runner exits non-zero on corpus validation failures, build errors, worker
failures/timeouts, schema errors, PDFium policy violations, or analyzer
failures. PDFium fallbacks are recorded explicitly rather than silently treated
as full PDFium validation.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import signal
import subprocess
import sys
import time
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

SCRIPT_DIR = Path(__file__).resolve().parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))

from corpus_benchmark_common import (  # noqa: E402
    METADATA_SCHEMA_VERSION,
    WORKER_SCHEMA_VERSION,
    load_manifest_records,
    validate_result_set,
    validate_worker_record,
)

def _default_worker_path() -> Path:
    target_dir = os.environ.get("CARGO_TARGET_DIR", "").strip()
    if target_dir:
        return Path(target_dir).expanduser() / "release" / "examples" / "corpus_bench"
    return REPO_ROOT / "rust" / "target" / "release" / "examples" / "corpus_bench"


REPO_ROOT = SCRIPT_DIR.parents[1]
DEFAULT_CORPUS = REPO_ROOT / "corpus-local" / "curated"
DEFAULT_OUT_DIR = REPO_ROOT / "corpus-local" / "benchmarks"
DEFAULT_WORKER = _default_worker_path()
DEFAULT_MANIFEST_PATH = REPO_ROOT / "rust" / "Cargo.toml"
DEFAULT_ANALYZER = SCRIPT_DIR / "analyze_corpus_benchmark.py"


def utc_now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def command_output(cmd: list[str], cwd: Path | None = None) -> str:
    try:
        return subprocess.check_output(
            cmd,
            cwd=str(cwd) if cwd else None,
            text=True,
            stderr=subprocess.DEVNULL,
        ).strip()
    except Exception:
        return ""


def tail_text(value, limit: int = 2000) -> str:
    if value is None:
        return ""
    if isinstance(value, bytes):
        value = value.decode("utf-8", "replace")
    return value[-limit:]


def fail(message: str) -> None:
    print(f"ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)


def _safe_manifest_path(rel: str) -> bool:
    path = Path(rel)
    return not path.is_absolute() and ".." not in path.parts


def load_manifest(manifest_path: Path) -> list[dict]:
    if not manifest_path.is_file():
        fail(f"corpus manifest not found: {manifest_path}")
    try:
        records = load_manifest_records(manifest_path)
    except ValueError as exc:
        fail(str(exc))
    paths = [r["local_path"] for r in records]
    bad_paths = [p for p in paths if not _safe_manifest_path(p)]
    if bad_paths:
        fail(f"manifest contains unsafe local_path entries: {bad_paths[:5]}")
    duplicates = [p for p, count in Counter(paths).items() if count > 1]
    if duplicates:
        fail(f"manifest contains duplicate local_path entries: {duplicates[:5]}")
    return records


def check_manifest_covers_corpus(corpus: Path, manifest: list[dict]) -> dict:
    manifest_paths = {r["local_path"] for r in manifest}
    actual_paths = {
        p.relative_to(corpus).as_posix()
        for p in corpus.rglob("*")
        if p.is_file() and p.suffix.lower() == ".pdf"
    }
    unlisted = sorted(actual_paths - manifest_paths)
    missing = sorted(manifest_paths - actual_paths)
    if unlisted or missing:
        fail(
            "manifest does not exactly cover corpus PDFs: "
            f"unlisted={len(unlisted)} {unlisted[:5]}, missing={len(missing)} {missing[:5]}"
        )
    return {
        "pdf_files_on_disk": len(actual_paths),
        "manifest_match_disk": True,
    }


def preflight_corpus(corpus: Path, selected: list[dict], verify_hashes: bool) -> dict:
    missing = 0
    size_mismatches = 0
    hash_mismatches = 0
    total_bytes = 0
    hashes: set[str] = set()
    for record in selected:
        rel = record["local_path"]
        path = corpus / rel
        if not path.is_file():
            missing += 1
            if missing <= 5:
                print(f"ERROR: missing PDF: {path}", file=sys.stderr)
            continue
        size = path.stat().st_size
        total_bytes += size
        expected_bytes = record.get("bytes")
        if expected_bytes is not None and size != expected_bytes:
            size_mismatches += 1
            if size_mismatches <= 5:
                print(
                    f"ERROR: size mismatch for {rel}: manifest={expected_bytes}, actual={size}",
                    file=sys.stderr,
                )
            continue
        expected_sha = record.get("sha256")
        if isinstance(expected_sha, str) and expected_sha:
            hashes.add(expected_sha)
        if verify_hashes:
            if not expected_sha:
                hash_mismatches += 1
                if hash_mismatches <= 5:
                    print(f"ERROR: manifest missing sha256 for {rel}", file=sys.stderr)
                continue
            actual_sha = sha256_file(path)
            if actual_sha != expected_sha:
                hash_mismatches += 1
                if hash_mismatches <= 5:
                    print(
                        f"ERROR: SHA-256 mismatch for {rel}: manifest={expected_sha}, actual={actual_sha}",
                        file=sys.stderr,
                    )
    if missing or size_mismatches or hash_mismatches:
        fail(
            "corpus preflight failed: "
            f"missing={missing}, size_mismatches={size_mismatches}, hash_mismatches={hash_mismatches}"
        )
    return {
        "selected_docs": len(selected),
        "selected_bytes": total_bytes,
        "selected_unique_sha256": len(hashes),
        "hash_verified": bool(verify_hashes),
    }


def _worker_exit_kind(proc: subprocess.CompletedProcess) -> tuple[str, str | None]:
    rc = proc.returncode
    if rc is not None and rc < 0:
        try:
            return "signal", signal.Signals(-rc).name
        except ValueError:
            return "signal", str(-rc)
    return "no_json_output", None


def run_worker(
    worker: Path,
    path: Path,
    source: str,
    env: dict,
    timeout: float,
    expect_pdfium: bool,
) -> dict:
    t0 = time.monotonic()
    try:
        proc = subprocess.run(
            [str(worker), str(path), source],
            capture_output=True,
            text=True,
            env=env,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired as exc:
        return {
            "ok": False,
            "elapsed_ms": (time.monotonic() - t0) * 1000.0,
            "failure": {
                "kind": "timeout",
                "timeout_s": timeout,
                "stdout": tail_text(exc.stdout),
                "stderr": tail_text(exc.stderr),
            },
        }
    except Exception as exc:  # pragma: no cover - defensive
        return {
            "ok": False,
            "elapsed_ms": (time.monotonic() - t0) * 1000.0,
            "failure": {"kind": "driver_error", "error": repr(exc)},
        }

    elapsed_ms = (time.monotonic() - t0) * 1000.0
    parsed = None
    if proc.returncode == 0:
        stdout = proc.stdout.strip()
        if stdout:
            for line in reversed(stdout.splitlines()):
                line = line.strip()
                if not line.startswith("{"):
                    continue
                try:
                    parsed = json.loads(line)
                    break
                except json.JSONDecodeError:
                    continue

    if parsed is not None:
        schema_error = validate_worker_record(
            parsed,
            expected_source=source,
            expected_path=path,
            pdfium_expected=expect_pdfium,
        )
        if schema_error is None:
            return {
                "ok": True,
                "elapsed_ms": elapsed_ms,
                "exit_code": proc.returncode,
                "record": parsed,
            }
        return {
            "ok": False,
            "elapsed_ms": elapsed_ms,
            "exit_code": proc.returncode,
            "failure": {
                "kind": "invalid_record",
                "error": schema_error,
                "stdout": tail_text(proc.stdout),
                "stderr": tail_text(proc.stderr),
            },
        }

    kind, sig = _worker_exit_kind(proc)
    return {
        "ok": False,
        "elapsed_ms": elapsed_ms,
        "exit_code": proc.returncode,
        "failure": {
            "kind": kind,
            "exit_code": proc.returncode,
            "signal": sig,
            "stdout": tail_text(proc.stdout),
            "stderr": tail_text(proc.stderr),
        },
    }


def make_base(record: dict) -> dict:
    return {
        "local_path": record["local_path"],
        "source": record["source"],
        "manifest": {
            "source_relpath": record.get("source_relpath"),
            "sha256": record.get("sha256"),
            "bytes": record.get("bytes"),
            "header_ok": record.get("header_ok"),
            "pdfinfo_pages": record.get("pages"),
            "producer": record.get("producer"),
            "pdfinfo_ok": record.get("pdfinfo_ok"),
        },
    }


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument(
        "--corpus", type=Path, default=DEFAULT_CORPUS, help="curated corpus directory"
    )
    parser.add_argument(
        "--out-dir", type=Path, default=DEFAULT_OUT_DIR, help="benchmark output directory"
    )
    parser.add_argument(
        "--worker",
        type=Path,
        default=DEFAULT_WORKER,
        help="path to release corpus_bench binary",
    )
    parser.add_argument(
        "--pdfium-lib",
        default=os.environ.get("MATTAR_PDFIUM_LIB", ""),
        help="path to libpdfium.so (default: MATTAR_PDFIUM_LIB environment variable)",
    )
    parser.add_argument(
        "--no-pdfium",
        action="store_true",
        help="disable PDFium validation entirely (overrides MATTAR_PDFIUM_LIB)",
    )
    parser.add_argument(
        "--require-pdfium",
        action="store_true",
        help="require PDFium validation for every PDF and forbid fallback runs",
    )
    parser.add_argument(
        "--timeout-s", type=float, default=60.0, help="per-worker timeout in seconds"
    )
    parser.add_argument(
        "--max-pages",
        type=int,
        default=0,
        help="maximum pages scanned per PDF (0 = all pages; harness hard cap 500)",
    )
    parser.add_argument(
        "--expected-docs",
        type=int,
        default=None,
        help="fail unless the manifest and selected set contain exactly this many PDFs",
    )
    parser.add_argument(
        "--limit",
        type=int,
        default=None,
        help="only run the first N manifest documents (quick subset run; marks run partial)",
    )
    parser.add_argument(
        "--no-build", action="store_true", help="do not rebuild corpus_bench before running"
    )
    parser.add_argument(
        "--no-fallback",
        action="store_true",
        help="do not rerun failed PDFium workers without PDFium",
    )
    parser.add_argument(
        "--no-analyze", action="store_true", help="skip analysis/report generation"
    )
    parser.add_argument(
        "--skip-hash-verify",
        action="store_true",
        help="skip corpus SHA-256 preflight verification",
    )
    parser.add_argument(
        "--cargo", default=os.environ.get("CARGO", "cargo"), help="cargo executable"
    )
    parser.add_argument(
        "--manifest-path",
        type=Path,
        default=DEFAULT_MANIFEST_PATH,
        help="rust/Cargo.toml path",
    )
    parser.add_argument(
        "--analyzer", type=Path, default=DEFAULT_ANALYZER, help="analysis script path"
    )
    args = parser.parse_args()
    if args.timeout_s <= 0:
        parser.error("--timeout-s must be positive")
    if args.max_pages < 0:
        parser.error("--max-pages must be non-negative")
    if args.limit is not None and args.limit <= 0:
        parser.error("--limit must be positive")
    if args.expected_docs is not None and args.expected_docs <= 0:
        parser.error("--expected-docs must be positive")
    if args.require_pdfium and args.no_pdfium:
        parser.error("--require-pdfium cannot be combined with --no-pdfium")
    return args


def main() -> int:
    args = parse_args()
    pipeline_t0 = time.monotonic()
    pipeline_started = utc_now()

    corpus = args.corpus.expanduser().resolve()
    out_dir = args.out_dir.expanduser().resolve()
    worker = args.worker.expanduser().resolve()
    manifest_path = corpus / "manifest.jsonl"

    manifest = load_manifest(manifest_path)
    coverage = check_manifest_covers_corpus(corpus, manifest)
    if args.expected_docs is not None:
        if len(manifest) != args.expected_docs:
            fail(
                f"manifest has {len(manifest)} documents but --expected-docs={args.expected_docs}"
            )
    selected = manifest[: args.limit] if args.limit is not None else manifest
    if args.expected_docs is not None and len(selected) != args.expected_docs:
        fail(
            f"selected {len(selected)} documents but --expected-docs={args.expected_docs} "
            "(do not combine --limit with a full-corpus expectation)"
        )
    preflight = preflight_corpus(
        corpus, selected, verify_hashes=not args.skip_hash_verify
    )

    pdfium_path: Path | None = None
    if not args.no_pdfium:
        pdfium_arg = (args.pdfium_lib or "").strip()
        if not pdfium_arg:
            fail(
                "PDFium validation requires --pdfium-lib or MATTAR_PDFIUM_LIB; "
                "pass --no-pdfium for engine-only runs"
            )
        pdfium_path = Path(pdfium_arg).expanduser().resolve()
        if not pdfium_path.is_file():
            fail(f"PDFium library not found: {pdfium_path}")

    fallback_enabled = not (args.no_fallback or args.require_pdfium)
    fallback_policy = (
        "disabled"
        if pdfium_path is None
        else ("allowed" if fallback_enabled else "forbidden")
    )
    partial = len(selected) != len(manifest)
    if args.limit is not None:
        partial = True

    build_cmd: list[str] | None = None
    if not args.no_build:
        build_cmd = [
            args.cargo,
            "build",
            "--release",
            "--manifest-path",
            str(args.manifest_path.expanduser().resolve()),
            "-p",
            "mattar-core",
            "--example",
            "corpus_bench",
            "--locked",
        ]
        print("Building release corpus_bench worker...", flush=True)
        build_proc = subprocess.run(build_cmd, cwd=str(REPO_ROOT))
        if build_proc.returncode != 0:
            fail(f"cargo build failed with exit code {build_proc.returncode}")
    if not worker.is_file():
        fail(f"worker binary not found: {worker} (run without --no-build or build it first)")

    out_dir.mkdir(parents=True, exist_ok=True)
    results_path = out_dir / "results.jsonl"
    worker_errors_path = out_dir / "worker_errors.log"
    metadata_path = out_dir / "run_metadata.json"
    partial_results_path = out_dir / ".results.jsonl.partial"
    partial_errors_path = out_dir / ".worker_errors.log.partial"
    partial_metadata_path = out_dir / ".run_metadata.json.partial"
    for partial_path in (
        partial_results_path,
        partial_errors_path,
        partial_metadata_path,
    ):
        if partial_path.exists():
            partial_path.unlink()
    partial_results_path.write_text("", encoding="utf-8")
    partial_errors_path.write_text("", encoding="utf-8")

    env_pdfium = os.environ.copy()
    if pdfium_path is not None:
        env_pdfium["MATTAR_PDFIUM_LIB"] = str(pdfium_path)
    else:
        env_pdfium.pop("MATTAR_PDFIUM_LIB", None)
    env_pdfium["MATTAR_BENCH_MAX_PAGES"] = str(args.max_pages)

    env_nopdfium = os.environ.copy()
    env_nopdfium.pop("MATTAR_PDFIUM_LIB", None)
    env_nopdfium["MATTAR_BENCH_MAX_PAGES"] = str(args.max_pages)

    worker_sha = sha256_file(worker)
    pdfium_sha = sha256_file(pdfium_path) if pdfium_path is not None else ""
    run_started = utc_now()
    run_t0 = time.monotonic()
    fallback_attempts = 0
    pdfium_fallbacks_recovered = 0
    worker_failures = 0
    pdfium_enabled_docs = 0
    pdfium_disabled_docs = 0

    print(
        f"Running {len(selected)} PDFs (timeout={args.timeout_s}s, "
        f"max_pages={args.max_pages or 'all'}, "
        f"pdfium={'on' if pdfium_path else 'off'}, fallback={fallback_policy})...",
        flush=True,
    )

    with partial_results_path.open("a", encoding="utf-8") as out_f:
        for idx, rec in enumerate(selected, 1):
            rel = rec["local_path"]
            path = corpus / rel
            t0 = time.monotonic()
            base = make_base(rec)
            first = run_worker(
                worker,
                path,
                rec["source"],
                env_pdfium,
                args.timeout_s,
                expect_pdfium=pdfium_path is not None,
            )
            failure_for_log = None
            if first["ok"]:
                record = first["record"]
                record.update(base)
                record["worker_exit_code"] = first["exit_code"]
            else:
                failure_for_log = {"pdfium_worker_failure": first["failure"]}
                if (
                    pdfium_path is not None
                    and fallback_enabled
                    and first["failure"].get("kind") in {"signal", "timeout", "no_json_output"}
                ):
                    fallback_attempts += 1
                    second = run_worker(
                        worker,
                        path,
                        rec["source"],
                        env_nopdfium,
                        args.timeout_s,
                        expect_pdfium=False,
                    )
                    if second["ok"]:
                        pdfium_fallbacks_recovered += 1
                        record = second["record"]
                        record.update(base)
                        record["worker_exit_code"] = second["exit_code"]
                        record["pdfium_skipped_reason"] = (
                            "PDFium-enabled worker failed; rerun with PDFium disabled"
                        )
                        record["pdfium_worker_failure"] = first["failure"]
                        failure_for_log["pdfium_skipped_reason"] = record[
                            "pdfium_skipped_reason"
                        ]
                    else:
                        worker_failures += 1
                        failure_for_log["worker_failure"] = second["failure"]
                        record = dict(base)
                        record["path"] = str(path)
                        record["pdfium_worker_failure"] = first["failure"]
                        record["worker_failure"] = second["failure"]
                        record["worker_exit_code"] = second.get("exit_code")
                else:
                    worker_failures += 1
                    failure_for_log["worker_failure"] = first["failure"]
                    record = dict(base)
                    record["path"] = str(path)
                    record["worker_failure"] = first["failure"]
                    record["worker_exit_code"] = first.get("exit_code")

            if first["ok"] and first["record"].get("pdfium_enabled") is True:
                pdfium_enabled_docs += 1
            elif record.get("pdfium_enabled") is True:
                pdfium_enabled_docs += 1
            elif record.get("pdfium_enabled") is False:
                pdfium_disabled_docs += 1

            record["driver_process_ms"] = (time.monotonic() - t0) * 1000.0
            out_f.write(json.dumps(record, ensure_ascii=False) + "\n")
            out_f.flush()

            if failure_for_log is not None:
                with partial_errors_path.open("a", encoding="utf-8") as log_f:
                    log_f.write(
                        rel + "\t" + json.dumps(failure_for_log, ensure_ascii=False) + "\n"
                    )

            if idx % 100 == 0 or idx == len(selected):
                elapsed_s = time.monotonic() - run_t0
                rate = idx / elapsed_s if elapsed_s > 0 else 0.0
                print(
                    f"[{idx}/{len(selected)}] rate={rate:.1f} docs/s "
                    f"elapsed={elapsed_s:.1f}s pdfium_fallbacks={pdfium_fallbacks_recovered} "
                    f"worker_failures={worker_failures}",
                    flush=True,
                )

    run_elapsed_s = time.monotonic() - run_t0
    run_finished = utc_now()
    os.replace(partial_results_path, results_path)
    os.replace(partial_errors_path, worker_errors_path)
    results_sha = sha256_file(results_path)

    cpu_model = ""
    try:
        for line in Path("/proc/cpuinfo").read_text(encoding="utf-8").splitlines():
            if line.lower().startswith("model name"):
                cpu_model = line.split(":", 1)[1].strip()
                break
    except OSError:
        pass
    git_status = command_output(["git", "status", "--porcelain"], cwd=REPO_ROOT)
    analyzer_resolved = args.analyzer.expanduser().resolve()
    coverage_pct = (
        round(100.0 * pdfium_enabled_docs / len(selected), 2) if selected else None
    )
    metadata = {
        "schema_version": METADATA_SCHEMA_VERSION,
        "worker_schema_version": WORKER_SCHEMA_VERSION,
        "pipeline": str(Path(__file__).resolve()),
        "pipeline_sha256": sha256_file(Path(__file__).resolve()),
        "analyzer_sha256": sha256_file(analyzer_resolved)
        if analyzer_resolved.is_file()
        else "",
        "pipeline_started_at_utc": pipeline_started,
        "pipeline_finished_at_utc": utc_now(),
        "pipeline_elapsed_s": round(time.monotonic() - pipeline_t0, 6),
        "run_started_at_utc": run_started,
        "run_finished_at_utc": run_finished,
        "run_elapsed_s": round(run_elapsed_s, 6),
        "throughput_docs_per_s": round(len(selected) / run_elapsed_s, 4)
        if run_elapsed_s > 0
        else None,
        "corpus": {
            "path": str(corpus),
            "manifest_path": str(manifest_path),
            "manifest_sha256": sha256_file(manifest_path),
            "manifest_docs": len(manifest),
            "selected_docs": len(selected),
            "expected_docs": args.expected_docs,
            "partial": partial,
            **coverage,
            **preflight,
        },
        "worker": {
            "path": str(worker),
            "sha256": worker_sha,
            "built": build_cmd is not None,
            "build_command": build_cmd,
        },
        "pdfium": {
            "enabled": pdfium_path is not None,
            "required": args.require_pdfium,
            "library": str(pdfium_path) if pdfium_path is not None else None,
            "sha256": pdfium_sha,
            "fallback_policy": fallback_policy,
            "covered_docs": pdfium_enabled_docs,
            "fallback_docs": pdfium_fallbacks_recovered,
            "coverage_pct": coverage_pct,
        },
        "options": {
            "limit": args.limit,
            "expected_docs": args.expected_docs,
            "timeout_s": args.timeout_s,
            "max_pages": args.max_pages,
            "fallback_enabled": fallback_enabled,
            "no_pdfium": args.no_pdfium,
            "require_pdfium": args.require_pdfium,
            "no_build": args.no_build,
            "hash_verified": not args.skip_hash_verify,
        },
        "environment": {
            "git_commit": command_output(["git", "rev-parse", "HEAD"], cwd=REPO_ROOT),
            "git_dirty": bool(git_status),
            "git_status": git_status.splitlines(),
            "rustc": command_output(["rustc", "--version"]),
            "cargo": command_output([args.cargo, "--version"]),
            "python": sys.version.split()[0],
            "platform": platform.platform(),
            "hostname": platform.node(),
            "cpu_model": cpu_model,
            "cpu_count": os.cpu_count(),
        },
        "results_file": "results.jsonl",
        "results_sha256": results_sha,
        "worker_errors_file": "worker_errors.log",
        "worker_errors_sha256": sha256_file(worker_errors_path),
        "counts": {
            "documents": len(selected),
            "worker_failures": worker_failures,
            "fallback_attempts": fallback_attempts,
            "pdfium_fallbacks_recovered": pdfium_fallbacks_recovered,
            "pdfium_enabled_docs": pdfium_enabled_docs,
            "pdfium_disabled_docs": pdfium_disabled_docs,
        },
    }

    result_records: list[dict] = []
    if not worker_failures:
        try:
            result_records = [
                json.loads(line)
                for line in results_path.read_text(encoding="utf-8").splitlines()
                if line.strip()
            ]
        except json.JSONDecodeError as exc:
            validation_errors = [f"results.jsonl is not valid JSONL: {exc}"]
        else:
            validation_errors = validate_result_set(
                result_records, manifest, metadata, corpus_path=corpus
            )
    else:
        validation_errors = [
            f"{worker_failures} worker failure(s); result schema validation skipped"
        ]
    metadata["validation"] = {
        "ok": not validation_errors,
        "errors": validation_errors,
    }
    partial_metadata_path.write_text(
        json.dumps(metadata, indent=2) + "\n", encoding="utf-8"
    )
    os.replace(partial_metadata_path, metadata_path)

    if worker_failures:
        print(
            f"ERROR: {worker_failures} worker failure(s); results and metadata were "
            "preserved for diagnosis",
            file=sys.stderr,
        )
        return 1
    if validation_errors:
        print(
            "ERROR: result-set validation failed; refusing to analyze:",
            file=sys.stderr,
        )
        for err in validation_errors[:20]:
            print(f"  - {err}", file=sys.stderr)
        if len(validation_errors) > 20:
            print(f"  ... and {len(validation_errors) - 20} more", file=sys.stderr)
        return 1

    print(
        f"Done: {len(selected)} results in {run_elapsed_s:.1f}s "
        f"({metadata['throughput_docs_per_s']} docs/s); "
        f"pdfium_covered={pdfium_enabled_docs}/{len(selected)} "
        f"pdfium_fallbacks={pdfium_fallbacks_recovered}; worker_failures=0",
        flush=True,
    )

    if not args.no_analyze:
        if not analyzer_resolved.is_file():
            fail(f"analyzer script not found: {analyzer_resolved}")
        analyze_cmd = [
            sys.executable,
            str(analyzer_resolved),
            "--results",
            str(results_path),
            "--out-dir",
            str(out_dir),
            "--corpus",
            str(corpus),
            "--worker-errors",
            str(worker_errors_path),
            "--metadata",
            str(metadata_path),
        ]
        print("Generating report and summary artifacts...", flush=True)
        analyze_proc = subprocess.run(analyze_cmd, cwd=str(REPO_ROOT))
        if analyze_proc.returncode != 0:
            return analyze_proc.returncode

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
