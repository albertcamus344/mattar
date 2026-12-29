#!/usr/bin/env python3
"""Fetch the pinned 1,000-PDF curated corpus from upstream open-source repos.

No third-party PDF binaries are committed to this repository. Instead, this
script downloads the exact files listed in ``rust/corpus/manifest.jsonl`` from
their pinned upstream commits and verifies every file's SHA-256 hash.

Usage:
    python3 rust/scripts/fetch_corpus.py
    python3 rust/scripts/fetch_corpus.py --out-dir corpus-local/curated --jobs 12
    python3 rust/scripts/fetch_corpus.py --verify-only --out-dir corpus-local/curated
"""

from __future__ import annotations

import argparse
import base64
import concurrent.futures
import datetime
import email.utils
import hashlib
import http.client
import json
import random
import shutil
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_MANIFEST = REPO_ROOT / "rust" / "corpus" / "manifest.jsonl"
DEFAULT_SOURCES = REPO_ROOT / "rust" / "corpus" / "SOURCES.md"
DEFAULT_OUT_DIR = REPO_ROOT / "corpus-local" / "curated"

DEFAULT_RETRIES = 6
DEFAULT_MAX_BACKOFF_SECS = 60.0
DEFAULT_HOST_CONCURRENCY_LIMITS: dict[str, int] = {
    "pdfium.googlesource.com": 2,
    "raw.githubusercontent.com": 8,
}

# Pinned upstream commit URLs matching rust/corpus/SOURCES.md.
SOURCE_SPECS: dict[str, dict[str, Any]] = {
    "pdf20examples": {
        "base": "https://raw.githubusercontent.com/pdf-association/pdf20examples/c20f2c17bfcc4baab7cfe62e70fae64caf14d5fa/",
        "base64": False,
        "suffix": "",
    },
    "pdfbox": {
        "base": "https://raw.githubusercontent.com/apache/pdfbox/39ce5956fbfe44f8e6684ff057347178ef01499c/pdfbox/src/test/resources/",
        "base64": False,
        "suffix": "",
    },
    "pdfium": {
        "base": "https://pdfium.googlesource.com/pdfium/+/8d9f8aba18d48f3433103eae6851cde525821a26/testing/resources/",
        "base64": True,
        "suffix": "?format=TEXT",
    },
    "qpdf": {
        "base": "https://raw.githubusercontent.com/qpdf/qpdf/007cd91a12f33407b403da68f8610afaf9eefca5/qpdf/qtest/qpdf/",
        "base64": False,
        "suffix": "",
    },
    "pdfjs": {
        "base": "https://raw.githubusercontent.com/mozilla/pdf.js/fee7cd0a70f98f3b3daed070ea6a3e16596b842d/test/pdfs/",
        "base64": False,
        "suffix": "",
    },
    "verapdf": {
        "base": "https://raw.githubusercontent.com/veraPDF/veraPDF-corpus/bb75f4f0073d9350dfd058c0162a367e6fadf25e/",
        "base64": False,
        "suffix": "",
    },
}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def build_url(source: str, relpath: str) -> tuple[str, bool]:
    spec = SOURCE_SPECS.get(source)
    if spec is None:
        raise ValueError(f"Unknown corpus source: {source!r}")
    quoted = urllib.parse.quote(relpath, safe="/")
    return f"{spec['base']}{quoted}{spec['suffix']}", bool(spec["base64"])


def parse_retry_after(
    header_value: str | None,
    *,
    now: float | None = None,
    max_seconds: float = DEFAULT_MAX_BACKOFF_SECS,
) -> float | None:
    """Parse an HTTP Retry-After header (delta-seconds or HTTP-date), clamped to [0, max_seconds]."""
    if header_value is None:
        return None
    raw = header_value.strip()
    if not raw:
        return None
    try:
        delay = float(raw)
        return min(max_seconds, max(0.0, delay))
    except ValueError:
        pass
    try:
        dt = email.utils.parsedate_to_datetime(raw)
    except (TypeError, ValueError):
        return None
    if dt is None:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=datetime.timezone.utc)
    current = time.time() if now is None else now
    delay = dt.timestamp() - current
    return min(max_seconds, max(0.0, delay))


def compute_backoff(
    attempt: int,
    retry_after: float | None = None,
    *,
    max_seconds: float = DEFAULT_MAX_BACKOFF_SECS,
) -> float:
    if retry_after is not None:
        return min(max_seconds, max(0.0, retry_after))
    base = 1.0 * (2 ** max(0, attempt - 1))
    return min(max_seconds, base + random.uniform(0.0, 0.5))


class HostThrottle:
    """Per-host concurrency caps and shared cooldown timestamps for rate-limited hosts."""

    def __init__(
        self,
        host_limits: dict[str, int] | None = None,
        *,
        default_limit: int = 8,
        clock: Callable[[], float] = time.monotonic,
        sleeper: Callable[[float], None] = time.sleep,
    ) -> None:
        self._host_limits = dict(
            DEFAULT_HOST_CONCURRENCY_LIMITS if host_limits is None else host_limits
        )
        self._default_limit = max(1, default_limit)
        self._clock = clock
        self._sleeper = sleeper
        self._lock = threading.Lock()
        self._semaphores: dict[str, threading.BoundedSemaphore] = {}
        self._cooldown_until: dict[str, float] = {}

    def semaphore(self, host: str) -> threading.BoundedSemaphore:
        with self._lock:
            sem = self._semaphores.get(host)
            if sem is None:
                limit = max(1, self._host_limits.get(host, self._default_limit))
                sem = threading.BoundedSemaphore(limit)
                self._semaphores[host] = sem
            return sem

    def wait_for_cooldown(self, host: str) -> None:
        while True:
            with self._lock:
                until = self._cooldown_until.get(host, 0.0)
                remaining = until - self._clock()
            if remaining <= 0.0:
                return
            self._sleeper(remaining)

    def record_cooldown(self, host: str, delay_seconds: float) -> None:
        if delay_seconds <= 0.0:
            return
        with self._lock:
            target = self._clock() + delay_seconds
            current = self._cooldown_until.get(host, 0.0)
            if target > current:
                self._cooldown_until[host] = target

    def sleep(self, delay_seconds: float) -> None:
        if delay_seconds > 0.0:
            self._sleeper(delay_seconds)


def fetch_one(
    entry: dict[str, Any],
    out_dir: Path,
    verify_only: bool,
    retries: int = DEFAULT_RETRIES,
    throttle: HostThrottle | None = None,
) -> tuple[str, str]:
    local_rel = Path(entry["local_path"])
    if not entry["local_path"] or local_rel == Path(".") or local_rel.is_absolute() or ".." in local_rel.parts:
        return "error", f"unsafe local_path: {entry['local_path']}"
    dest = out_dir / local_rel
    expected_sha = entry["sha256"]

    if dest.is_file() and sha256_file(dest) == expected_sha:
        return "cached", str(local_rel)

    if verify_only:
        reason = "missing" if not dest.is_file() else "sha256 mismatch"
        return "error", f"{local_rel}: {reason}"

    url, is_b64 = build_url(entry["source"], entry["source_relpath"])
    host = urllib.parse.urlsplit(url).hostname or ""
    last_err: Exception | None = None
    attempts = max(1, retries)
    for attempt in range(1, attempts + 1):
        tmp: Path | None = None
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "mattar-fetch-corpus/1.0"})
            if throttle is not None:
                throttle.wait_for_cooldown(host)
                with throttle.semaphore(host):
                    throttle.wait_for_cooldown(host)
                    with urllib.request.urlopen(req, timeout=30) as resp:
                        raw = resp.read()
            else:
                with urllib.request.urlopen(req, timeout=30) as resp:
                    raw = resp.read()
            data = base64.b64decode(raw) if is_b64 else raw
            actual_sha = sha256_bytes(data)
            if actual_sha != expected_sha:
                return "error", f"{local_rel} ({url}): sha256 mismatch: expected {expected_sha}, got {actual_sha}"
            dest.parent.mkdir(parents=True, exist_ok=True)
            tmp = dest.with_suffix(dest.suffix + ".tmp")
            tmp.write_bytes(data)
            tmp.replace(dest)
            tmp = None
            return "downloaded", str(local_rel)
        except urllib.error.HTTPError as exc:
            last_err = exc
            if exc.code == 404 or attempt == attempts:
                break
            retry_after: float | None = None
            if exc.code in (429, 503) and exc.headers is not None:
                retry_after = parse_retry_after(exc.headers.get("Retry-After"))
            delay = compute_backoff(attempt, retry_after)
            if throttle is not None:
                if exc.code == 429:
                    throttle.record_cooldown(host, delay)
                throttle.sleep(delay)
            else:
                time.sleep(delay)
        except (urllib.error.URLError, http.client.HTTPException, TimeoutError, ValueError, OSError) as exc:
            last_err = exc
            if attempt == attempts:
                break
            delay = compute_backoff(attempt)
            if throttle is not None:
                throttle.sleep(delay)
            else:
                time.sleep(delay)
        finally:
            if tmp is not None:
                tmp.unlink(missing_ok=True)
    return "error", f"{local_rel} ({url}): {last_err}"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=DEFAULT_MANIFEST)
    parser.add_argument("--sources", type=Path, default=DEFAULT_SOURCES)
    parser.add_argument("--out-dir", type=Path, default=DEFAULT_OUT_DIR)
    parser.add_argument("--jobs", type=int, default=8, help="concurrent download workers")
    parser.add_argument("--retries", type=int, default=DEFAULT_RETRIES, help="max download attempts per file")
    parser.add_argument("--limit", type=int, default=0, help="optional max entries to process (for smoke tests)")
    parser.add_argument("--source", action="append", default=[], help="optional source filter (repeatable)")
    parser.add_argument("--verify-only", action="store_true", help="only verify already-present files")
    args = parser.parse_args()

    entries = [
        json.loads(line)
        for line in args.manifest.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]
    if args.source:
        wanted = set(args.source)
        entries = [e for e in entries if e["source"] in wanted]
    if args.limit > 0:
        entries = entries[: args.limit]

    args.out_dir.mkdir(parents=True, exist_ok=True)

    counts = {"cached": 0, "downloaded": 0, "error": 0}
    errors: list[str] = []
    max_workers = max(1, args.jobs)
    retries = max(1, args.retries)
    throttle = HostThrottle(default_limit=max_workers)

    with concurrent.futures.ThreadPoolExecutor(max_workers=max_workers) as pool:
        futures = [
            pool.submit(fetch_one, entry, args.out_dir, args.verify_only, retries, throttle)
            for entry in entries
        ]
        for idx, fut in enumerate(concurrent.futures.as_completed(futures), 1):
            status, detail = fut.result()
            counts[status] += 1
            if status == "error":
                errors.append(detail)
            if idx % 100 == 0 or idx == len(entries):
                print(
                    f"[{idx}/{len(entries)}] cached={counts['cached']} "
                    f"downloaded={counts['downloaded']} errors={counts['error']}",
                    flush=True,
                )

    if errors:
        print(f"\nFailed ({len(errors)}):", file=sys.stderr)
        for msg in errors[:20]:
            print(f"  - {msg}", file=sys.stderr)
        if len(errors) > 20:
            print(f"  ... and {len(errors) - 20} more", file=sys.stderr)
        return 1
    if not args.verify_only and not args.limit and not args.source:
        shutil.copy2(args.manifest, args.out_dir / "manifest.jsonl")
        if args.sources.is_file():
            shutil.copy2(args.sources, args.out_dir / "SOURCES.md")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
