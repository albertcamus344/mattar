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
import hashlib
import http.client
import json
import random
import shutil
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_MANIFEST = REPO_ROOT / "rust" / "corpus" / "manifest.jsonl"
DEFAULT_SOURCES = REPO_ROOT / "rust" / "corpus" / "SOURCES.md"
DEFAULT_OUT_DIR = REPO_ROOT / "corpus-local" / "curated"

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


def fetch_one(
    entry: dict[str, Any],
    out_dir: Path,
    verify_only: bool,
    retries: int = 3,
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
    last_err: Exception | None = None
    for attempt in range(1, retries + 1):
        tmp: Path | None = None
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "mattar-fetch-corpus/1.0"})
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
            if exc.code == 404 or attempt == retries:
                break
            time.sleep(min(8.0, (0.5 * (2 ** (attempt - 1))) + random.uniform(0.0, 0.3)))
        except (urllib.error.URLError, http.client.HTTPException, TimeoutError, ValueError, OSError) as exc:
            last_err = exc
            if attempt == retries:
                break
            time.sleep(min(8.0, (0.5 * (2 ** (attempt - 1))) + random.uniform(0.0, 0.3)))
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

    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, args.jobs)) as pool:
        futures = [
            pool.submit(fetch_one, entry, args.out_dir, args.verify_only)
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
