#!/usr/bin/env python3
"""Unit tests for rust/scripts/fetch_corpus.py."""

from __future__ import annotations

import concurrent.futures
import datetime
import email.message
import email.utils
import hashlib
import io
import sys
import tempfile
import threading
import time
import unittest
import urllib.error
from pathlib import Path
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parent
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import fetch_corpus  # noqa: E402


class _FakeResponse:
    def __init__(self, payload: bytes) -> None:
        self._payload = payload

    def read(self) -> bytes:
        return self._payload

    def __enter__(self) -> _FakeResponse:
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        return None


def _make_http_error(code: int, retry_after: str | None = None) -> urllib.error.HTTPError:
    headers = email.message.Message()
    if retry_after is not None:
        headers["Retry-After"] = retry_after
    return urllib.error.HTTPError(
        url="https://pdfium.googlesource.com/pdfium/+/test.pdf?format=TEXT",
        code=code,
        msg="Too Many Requests" if code == 429 else "Error",
        hdrs=headers,
        fp=io.BytesIO(b""),
    )


class ParseRetryAfterTests(unittest.TestCase):
    def test_delta_seconds_integer(self) -> None:
        self.assertEqual(fetch_corpus.parse_retry_after("12"), 12.0)
        self.assertEqual(fetch_corpus.parse_retry_after("  0  "), 0.0)

    def test_delta_seconds_clamped_to_max(self) -> None:
        self.assertEqual(fetch_corpus.parse_retry_after("999", max_seconds=60.0), 60.0)
        self.assertEqual(fetch_corpus.parse_retry_after("-5", max_seconds=60.0), 0.0)

    def test_http_date_future_and_clamped(self) -> None:
        now = 1_700_000_000.0
        future_25s = email.utils.format_datetime(
            datetime.datetime.fromtimestamp(now + 25.0, tz=datetime.timezone.utc),
            usegmt=True,
        )
        self.assertAlmostEqual(
            fetch_corpus.parse_retry_after(future_25s, now=now, max_seconds=60.0),
            25.0,
            places=2,
        )

        future_300s = email.utils.format_datetime(
            datetime.datetime.fromtimestamp(now + 300.0, tz=datetime.timezone.utc),
            usegmt=True,
        )
        self.assertEqual(
            fetch_corpus.parse_retry_after(future_300s, now=now, max_seconds=60.0),
            60.0,
        )

    def test_http_date_past_clamped_to_zero(self) -> None:
        now = 1_700_000_000.0
        past = email.utils.format_datetime(
            datetime.datetime.fromtimestamp(now - 30.0, tz=datetime.timezone.utc),
            usegmt=True,
        )
        self.assertEqual(fetch_corpus.parse_retry_after(past, now=now), 0.0)

    def test_invalid_or_missing_values(self) -> None:
        self.assertIsNone(fetch_corpus.parse_retry_after(None))
        self.assertIsNone(fetch_corpus.parse_retry_after(""))
        self.assertIsNone(fetch_corpus.parse_retry_after("not-a-date-or-int"))


class PerHostConcurrencyTests(unittest.TestCase):
    def test_pdfium_host_capped_to_two_concurrent_requests(self) -> None:
        payload = b"%PDF-1.4\n%%EOF\n"
        import base64

        encoded = base64.b64encode(payload)
        expected_sha = hashlib.sha256(payload).hexdigest()

        lock = threading.Lock()
        in_flight = 0
        max_in_flight = 0

        def fake_urlopen(req, timeout=30):
            nonlocal in_flight, max_in_flight
            with lock:
                in_flight += 1
                if in_flight > max_in_flight:
                    max_in_flight = in_flight
            time.sleep(0.03)
            with lock:
                in_flight -= 1
            return _FakeResponse(encoded)

        throttle = fetch_corpus.HostThrottle(
            host_limits={"pdfium.googlesource.com": 2},
            default_limit=8,
        )

        with tempfile.TemporaryDirectory() as tmpdir:
            out_dir = Path(tmpdir)
            entries = [
                {
                    "source": "pdfium",
                    "source_relpath": f"doc_{i}.pdf",
                    "local_path": f"pdfium/doc_{i}.pdf",
                    "sha256": expected_sha,
                }
                for i in range(8)
            ]

            with mock.patch("urllib.request.urlopen", side_effect=fake_urlopen):
                with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
                    results = list(
                        pool.map(
                            lambda e: fetch_corpus.fetch_one(
                                e,
                                out_dir,
                                verify_only=False,
                                retries=3,
                                throttle=throttle,
                            ),
                            entries,
                        )
                    )

            self.assertTrue(all(status == "downloaded" for status, _ in results))
            self.assertLessEqual(max_in_flight, 2)
            self.assertEqual(max_in_flight, 2)


class SharedCooldownOn429Tests(unittest.TestCase):
    def test_429_sets_shared_cooldown_and_retries_successfully(self) -> None:
        payload = b"%PDF-1.7\n%%EOF\n"
        import base64

        encoded = base64.b64encode(payload)
        expected_sha = hashlib.sha256(payload).hexdigest()

        now_lock = threading.Lock()
        fake_now = [100.0]
        sleeps: list[float] = []

        def fake_clock() -> float:
            with now_lock:
                return fake_now[0]

        def fake_sleep(seconds: float) -> None:
            with now_lock:
                sleeps.append(seconds)
                fake_now[0] += seconds

        throttle = fetch_corpus.HostThrottle(
            host_limits={"pdfium.googlesource.com": 2},
            default_limit=4,
            clock=fake_clock,
            sleeper=fake_sleep,
        )

        attempts = [0]

        def fake_urlopen(req, timeout=30):
            attempts[0] += 1
            if attempts[0] == 1:
                raise _make_http_error(429, retry_after="5")
            return _FakeResponse(encoded)

        with tempfile.TemporaryDirectory() as tmpdir:
            out_dir = Path(tmpdir)
            entry_a = {
                "source": "pdfium",
                "source_relpath": "a.pdf",
                "local_path": "pdfium/a.pdf",
                "sha256": expected_sha,
            }

            with mock.patch("urllib.request.urlopen", side_effect=fake_urlopen):
                status, detail = fetch_corpus.fetch_one(
                    entry_a,
                    out_dir,
                    verify_only=False,
                    retries=6,
                    throttle=throttle,
                )

            self.assertEqual(status, "downloaded", detail)
            self.assertEqual(attempts[0], 2)
            # First worker slept for the Retry-After duration (5s).
            self.assertIn(5.0, sleeps)

            # Verify shared cooldown pauses another worker on the same host
            # when cooldown is active.
            throttle.record_cooldown("pdfium.googlesource.com", 7.0)
            before = len(sleeps)
            throttle.wait_for_cooldown("pdfium.googlesource.com")
            self.assertEqual(sleeps[before:], [7.0])


class Sha256MismatchTests(unittest.TestCase):
    def test_sha256_mismatch_fails_without_retry_or_partial_file(self) -> None:
        bad_payload = b"corrupted pdf bytes"
        expected_sha = "0" * 64
        calls = [0]

        def fake_urlopen(req, timeout=30):
            calls[0] += 1
            return _FakeResponse(bad_payload)

        with tempfile.TemporaryDirectory() as tmpdir:
            out_dir = Path(tmpdir)
            entry = {
                "source": "pdfbox",
                "source_relpath": "bad.pdf",
                "local_path": "pdfbox/bad.pdf",
                "sha256": expected_sha,
            }

            with mock.patch("urllib.request.urlopen", side_effect=fake_urlopen):
                status, detail = fetch_corpus.fetch_one(
                    entry,
                    out_dir,
                    verify_only=False,
                    retries=6,
                )

            self.assertEqual(status, "error")
            self.assertIn("sha256 mismatch", detail)
            self.assertEqual(calls[0], 1)
            self.assertFalse((out_dir / "pdfbox" / "bad.pdf").exists())
            self.assertFalse((out_dir / "pdfbox" / "bad.pdf.tmp").exists())


if __name__ == "__main__":
    unittest.main()
