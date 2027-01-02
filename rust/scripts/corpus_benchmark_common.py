#!/usr/bin/env python3
"""Shared schema constants and validation for the mattar-core corpus benchmark.

Both ``run_corpus_benchmark.py`` (after each worker invocation and for the
complete result set) and ``analyze_corpus_benchmark.py`` (before generating any
report artifacts) use these validators. Keeping one schema definition here
ensures the runner and analyzer cannot drift apart.
"""

from __future__ import annotations

import json
import math
from pathlib import Path

WORKER_SCHEMA_VERSION = 1
METADATA_SCHEMA_VERSION = 1

REQUIRED_RECORD_KEYS = (
    "schema_version",
    "path",
    "source",
    "size_bytes",
    "worker_wall_ms",
    "peak_rss_kb",
    "pdfium_enabled",
    "pdfium_bind_error",
    "open",
)

REQUIRED_OPEN_OK_KEYS = (
    "page_count",
    "pages_tested",
    "pages_truncated",
    "page_scan",
    "baseline_saves",
    "edit",
    "add_text",
    "redact",
)

PAGE_SCAN_INT_KEYS = (
    "ok_pages",
    "failed_pages",
    "empty_text_pages",
    "text_nodes",
    "vector_nodes",
    "text_blocks",
    "text_chars",
    "text_words",
    "extracted_chars",
    "columns",
    "obstacles",
    "unique_font_resources",
)

PAGE_SCAN_NUMBER_KEYS = (
    "total_ms",
    "scene_ms_sum",
    "text_nodes_ms_sum",
    "extract_ms_sum",
    "vector_ms_sum",
    "blocks_ms_sum",
)


def _is_number(value) -> bool:
    return (
        isinstance(value, (int, float))
        and not isinstance(value, bool)
        and math.isfinite(value)
    )


def _is_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_optional_str(value) -> bool:
    return value is None or isinstance(value, str)


def dig(obj: object, *path: object, default: object = None) -> object:
    """Safely traverse nested dicts by key sequence.

    Accepts either variadic keys ``dig(obj, "a", "b")`` or a single tuple/list
    key path ``dig(obj, ("a", "b"))``.
    """
    keys = path[0] if len(path) == 1 and isinstance(path[0], (tuple, list)) else path
    cur = obj
    for key in keys:
        if isinstance(cur, dict) and key in cur:
            cur = cur[key]
        else:
            return default
    return cur


def md_table(headers: list[object], rows: list[list[object]]) -> str:
    """Render a GitHub-flavored Markdown table from header and row sequences."""
    lines = [
        "| " + " | ".join(str(h) for h in headers) + " |",
        "|" + "|".join("---" for _ in headers) + "|",
    ]
    for row in rows:
        lines.append("| " + " | ".join(str(c) for c in row) + " |")
    return "\n".join(lines)


def load_json_object(path: Path, label: str) -> dict:
    """Read a JSON object from ``path``, exiting with a clear error message on failure."""
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except OSError as exc:
        raise SystemExit(f"ERROR: cannot read {label} ({path}): {exc}") from exc
    except json.JSONDecodeError as exc:
        raise SystemExit(f"ERROR: invalid JSON in {label} ({path}): {exc}") from exc
    if not isinstance(data, dict):
        raise SystemExit(f"ERROR: {label} must be a JSON object: {path}")
    return data


def _validate_op(op, where: str) -> str | None:
    if not isinstance(op, dict):
        return f"{where} must be an object"
    if not isinstance(op.get("ok"), bool):
        return f"{where}.ok must be a boolean"
    if not _is_number(op.get("ms")) or op["ms"] < 0:
        return f"{where}.ms must be a non-negative number"
    if not _is_optional_str(op.get("error_kind")):
        return f"{where}.error_kind must be a string or null"
    if not _is_optional_str(op.get("error")):
        return f"{where}.error must be a string or null"
    if op["ok"] is False and not (isinstance(op.get("error_kind"), str) and op["error_kind"]):
        return f"{where}.error_kind must be a non-empty string when ok=false"
    return None


def _validate_pdfium(pv, where: str, expected_enabled: bool) -> str | None:
    if not isinstance(pv, dict):
        return f"{where} must be an object"
    if not isinstance(pv.get("enabled"), bool):
        return f"{where}.enabled must be a boolean"
    if pv["enabled"] is not expected_enabled:
        return (
            f"{where}.enabled={pv['enabled']!r} does not match worker "
            f"pdfium_enabled={expected_enabled!r}"
        )
    if not pv["enabled"]:
        if "error" in pv and not _is_optional_str(pv.get("error")):
            return f"{where}.error must be a string or null"
        return None
    if not isinstance(pv.get("load_ok"), bool):
        return f"{where}.load_ok must be a boolean"
    if not _is_number(pv.get("load_ms")) or pv["load_ms"] < 0:
        return f"{where}.load_ms must be a non-negative number"
    if pv["load_ok"] is False:
        if not _is_optional_str(pv.get("error")):
            return f"{where}.error must be a string or null"
        return None
    if not _is_int(pv.get("page_count")) or pv["page_count"] < 0:
        return f"{where}.page_count must be a non-negative integer"
    if not isinstance(pv.get("page_count_ok"), bool):
        return f"{where}.page_count_ok must be a boolean"
    if "render_ok" in pv:
        if not isinstance(pv.get("render_ok"), bool):
            return f"{where}.render_ok must be a boolean"
        if not _is_number(pv.get("render_ms")) or pv["render_ms"] < 0:
            return f"{where}.render_ms must be a non-negative number"
        if pv["render_ok"] is False and not isinstance(pv.get("render_error"), str):
            return f"{where}.render_error must be a string when render_ok=false"
        if pv["render_ok"] is True:
            for dim in ("rendered_width", "rendered_height"):
                if not _is_int(pv.get(dim)) or pv[dim] <= 0:
                    return f"{where}.{dim} must be a positive integer"
    return None


def _validate_reopen(ro, where: str) -> str | None:
    if not isinstance(ro, dict):
        return f"{where} must be an object"
    if not isinstance(ro.get("ok"), bool):
        return f"{where}.ok must be a boolean"
    if not _is_number(ro.get("ms")) or ro["ms"] < 0:
        return f"{where}.ms must be a non-negative number"
    if ro["ok"] is False:
        if not isinstance(ro.get("error_kind"), str) or not ro["error_kind"]:
            return f"{where}.error_kind must be a non-empty string when ok=false"
        if not isinstance(ro.get("error"), str):
            return f"{where}.error must be a string when ok=false"
    else:
        if not _is_int(ro.get("page_count")) or ro["page_count"] < 0:
            return f"{where}.page_count must be a non-negative integer"
        if not isinstance(ro.get("page_count_ok"), bool):
            return f"{where}.page_count_ok must be a boolean"
    return None


def _validate_save_result(block, where: str, pdfium_expected: bool) -> str | None:
    if not isinstance(block, dict):
        return f"{where} must be an object"
    op_error = _validate_op(block.get("op"), f"{where}.op")
    if op_error:
        return op_error
    if block["op"]["ok"] is False:
        return None
    if not _is_int(block.get("bytes")) or block["bytes"] < 0:
        return f"{where}.bytes must be a non-negative integer"
    reopen_error = _validate_reopen(block.get("reopen"), f"{where}.reopen")
    if reopen_error:
        return reopen_error
    pdfium_error = _validate_pdfium(
        block.get("pdfium"), f"{where}.pdfium", pdfium_expected
    )
    if pdfium_error:
        return pdfium_error
    return None


def validate_worker_record(
    record,
    expected_source: str | None = None,
    expected_path: Path | None = None,
    pdfium_expected: bool | None = None,
) -> str | None:
    """Validate one raw worker JSON object.

    Returns a human-readable error string, or ``None`` when the record matches
    the versioned worker schema. ``expected_path`` is optional so callers can
    validate before adding driver metadata; the runner supplies the manifest
    path via ``expected_path`` as well.
    """
    if not isinstance(record, dict):
        return "worker output was not a JSON object"
    if "panic" in record:
        return f"worker panicked: {record.get('panic')}"
    for key in REQUIRED_RECORD_KEYS:
        if key not in record:
            return f"record missing required key {key!r}"
    if record.get("schema_version") != WORKER_SCHEMA_VERSION:
        return (
            f"unsupported worker schema_version: {record.get('schema_version')!r} "
            f"(expected {WORKER_SCHEMA_VERSION})"
        )
    if not isinstance(record.get("path"), str) or not record["path"]:
        return "record path must be a non-empty string"
    if not isinstance(record.get("source"), str) or not record["source"]:
        return "record source must be a non-empty string"
    if expected_source is not None and record["source"] != expected_source:
        return (
            f"record source mismatch: expected {expected_source!r}, "
            f"got {record['source']!r}"
        )
    if expected_path is not None:
        try:
            recorded_path = Path(record["path"]).resolve()
        except Exception:
            return f"record path is invalid: {record['path']!r}"
        if recorded_path != expected_path.resolve():
            return f"record path mismatch: expected {expected_path}, got {recorded_path}"
    if not _is_int(record.get("size_bytes")) or record["size_bytes"] < 0:
        return "record size_bytes must be a non-negative integer"
    if not _is_number(record.get("worker_wall_ms")) or record["worker_wall_ms"] < 0:
        return "record worker_wall_ms must be a non-negative number"
    if not _is_int(record.get("peak_rss_kb")) or record["peak_rss_kb"] < -1:
        return "record peak_rss_kb must be an integer >= -1"
    if not isinstance(record.get("pdfium_enabled"), bool):
        return "record pdfium_enabled must be a boolean"
    if not isinstance(record.get("pdfium_bind_error"), str):
        return "record pdfium_bind_error must be a string"
    if pdfium_expected is True:
        if record["pdfium_enabled"] is not True:
            return "expected PDFium to be enabled, but worker reported pdfium_enabled=false"
        if record["pdfium_bind_error"]:
            return f"PDFium bind failed in worker: {record['pdfium_bind_error']}"
    elif pdfium_expected is False:
        if record["pdfium_enabled"] is not False:
            return "expected PDFium to be disabled, but worker reported pdfium_enabled=true"

    open_data = record.get("open")
    open_error = _validate_op(open_data, "open")
    if open_error:
        return open_error
    if open_data["ok"] is False:
        return None

    for key in REQUIRED_OPEN_OK_KEYS:
        if key not in record:
            return f"openable record missing required key {key!r}"
    page_count = record.get("page_count")
    pages_tested = record.get("pages_tested")
    if not _is_int(page_count) or page_count < 0:
        return "record page_count must be a non-negative integer"
    if not _is_int(pages_tested) or pages_tested < 0 or pages_tested > page_count:
        return "record pages_tested must be an integer between 0 and page_count"
    if not isinstance(record.get("pages_truncated"), bool):
        return "record pages_truncated must be a boolean"

    page_scan = record.get("page_scan")
    if not isinstance(page_scan, dict):
        return "record page_scan must be an object"
    for key in PAGE_SCAN_NUMBER_KEYS:
        if not _is_number(page_scan.get(key)) or page_scan[key] < 0:
            return f"page_scan.{key} must be a non-negative number"
    for key in PAGE_SCAN_INT_KEYS:
        if not _is_int(page_scan.get(key)) or page_scan[key] < 0:
            return f"page_scan.{key} must be a non-negative integer"
    if not isinstance(page_scan.get("page_failures"), list):
        return "page_scan.page_failures must be a list"
    if page_scan["ok_pages"] + page_scan["failed_pages"] != pages_tested:
        return "page_scan ok_pages + failed_pages must equal pages_tested"

    pdfium_flag = record["pdfium_enabled"]
    baseline_saves = record.get("baseline_saves")
    if not isinstance(baseline_saves, dict):
        return "record baseline_saves must be an object"
    for mode in ("incremental", "full"):
        if mode not in baseline_saves:
            return f"baseline_saves missing {mode!r}"
        err = _validate_save_result(
            baseline_saves[mode], f"baseline_saves.{mode}", pdfium_flag
        )
        if err:
            return err
        reopen = baseline_saves[mode].get("reopen")
        if reopen is not None:
            reopen_error = _validate_reopen(reopen, f"baseline_saves.{mode}.reopen")
            if reopen_error:
                return reopen_error

    edit = record.get("edit")
    if not isinstance(edit, dict):
        return "record edit must be an object"
    candidates_tried = edit.get("candidates_tried")
    if not _is_int(candidates_tried) or candidates_tried < 0:
        return "edit.candidates_tried must be a non-negative integer"
    if not isinstance(edit.get("failed_attempts", []), list):
        return "edit.failed_attempts must be a list"
    if candidates_tried == 0:
        if not isinstance(edit.get("skip_reason"), str) or not edit["skip_reason"]:
            return "edit.skip_reason must be a non-empty string when candidates_tried=0"
    elif edit.get("strategy") is not None:
        if not isinstance(edit.get("strategy"), str) or not edit["strategy"]:
            return "edit.strategy must be a non-empty string when present"
        for key in ("promote", "replace", "style"):
            err = _validate_op(edit.get(key), f"edit.{key}")
            if err:
                return err
        layer_preview = edit.get("layer_preview")
        if not isinstance(layer_preview, dict):
            return "edit.layer_preview must be an object"
        err = _validate_op(layer_preview.get("op"), "edit.layer_preview.op")
        if err:
            return err
        preview = edit.get("preview")
        if not isinstance(preview, dict):
            return "edit.preview must be an object"
        err = _validate_op(preview.get("op"), "edit.preview.op")
        if err:
            return err
        for key in ("save_incremental", "save_full"):
            err = _validate_save_result(edit.get(key), f"edit.{key}", pdfium_flag)
            if err:
                return err
        novel = edit.get("novel_char")
        if not isinstance(novel, dict):
            return "edit.novel_char must be an object"
        err = _validate_op(novel.get("promote"), "edit.novel_char.promote")
        if err:
            return err
        if novel.get("replace") is not None:
            err = _validate_op(novel.get("replace"), "edit.novel_char.replace")
            if err:
                return err

    add_text = record.get("add_text")
    if not isinstance(add_text, dict):
        return "record add_text must be an object"
    if not isinstance(add_text.get("attempted"), bool):
        return "add_text.attempted must be a boolean"
    if add_text["attempted"] is False:
        if not isinstance(add_text.get("skip_reason"), str) or not add_text["skip_reason"]:
            return "add_text.skip_reason must be a non-empty string when attempted=false"
    else:
        if not _is_int(add_text.get("placement_attempts")) or add_text["placement_attempts"] < 0:
            return "add_text.placement_attempts must be a non-negative integer"
        err = _validate_op(add_text.get("op"), "add_text.op")
        if err:
            return err
        if add_text["op"]["ok"] is True:
            for key in ("x_pt", "y_pt"):
                if not _is_number(add_text.get(key)):
                    return f"add_text.{key} must be a number"
            if not _is_int(add_text.get("frame_bytes")) or add_text["frame_bytes"] < 0:
                return "add_text.frame_bytes must be a non-negative integer"
            preview = add_text.get("preview")
            if not isinstance(preview, dict):
                return "add_text.preview must be an object"
            err = _validate_op(preview.get("op"), "add_text.preview.op")
            if err:
                return err
            err = _validate_save_result(
                add_text.get("save_incremental"),
                "add_text.save_incremental",
                pdfium_flag,
            )
            if err:
                return err
        elif not isinstance(add_text.get("placement_failures"), list):
            return "add_text.placement_failures must be a list when add op fails"

    redact = record.get("redact")
    if not isinstance(redact, dict):
        return "record redact must be an object"
    if not isinstance(redact.get("attempted"), bool):
        return "redact.attempted must be a boolean"
    if redact["attempted"] is False:
        if not isinstance(redact.get("skip_reason"), str) or not redact["skip_reason"]:
            return "redact.skip_reason must be a non-empty string when attempted=false"
    else:
        if not _is_int(redact.get("page")) or redact["page"] < 0:
            return "redact.page must be a non-negative integer"
        if not _is_int(redact.get("node_chars")) or redact["node_chars"] < 0:
            return "redact.node_chars must be a non-negative integer"
        err = _validate_op(redact.get("op"), "redact.op")
        if err:
            return err
        if redact["op"]["ok"] is True:
            if not _is_int(redact.get("stripped_nodes")) or redact["stripped_nodes"] < 0:
                return "redact.stripped_nodes must be a non-negative integer"
            if not _is_int(redact.get("frame_bytes")) or redact["frame_bytes"] < 0:
                return "redact.frame_bytes must be a non-negative integer"
            err = _validate_save_result(
                redact.get("save_full"), "redact.save_full", pdfium_flag
            )
            if err:
                return err
    return None


def validate_result_record(
    record,
    manifest_record: dict,
    *,
    corpus_path: Path | None = None,
    metadata: dict | None = None,
) -> str | None:
    """Validate one driver-written result record against its manifest entry."""
    if not isinstance(record, dict):
        return "result record is not an object"
    rel = manifest_record["local_path"]
    source = manifest_record["source"]
    expected_path = (corpus_path / rel) if corpus_path is not None else None
    # Determine expected top-level PDFium flag from metadata/fallback markers.
    pdfium_expected = None
    if metadata is not None:
        pdfium_enabled = (metadata.get("pdfium") or {}).get("enabled")
        if pdfium_enabled is False:
            pdfium_expected = False
        elif pdfium_enabled is True and not record.get("pdfium_skipped_reason"):
            pdfium_expected = True
    err = validate_worker_record(
        record,
        expected_source=source,
        expected_path=expected_path,
        pdfium_expected=pdfium_expected,
    )
    if err:
        return err
    if record.get("local_path") != rel:
        return f"local_path mismatch: expected {rel!r}, got {record.get('local_path')!r}"
    if record.get("source") != source:
        return f"source mismatch for {rel}: expected {source!r}"
    embedded = record.get("manifest")
    if not isinstance(embedded, dict):
        return f"manifest metadata missing for {rel}"
    if manifest_record.get("sha256") is not None and embedded.get("sha256") != manifest_record.get("sha256"):
        return f"manifest sha256 mismatch for {rel}"
    if manifest_record.get("bytes") is not None and embedded.get("bytes") != manifest_record.get("bytes"):
        return f"manifest bytes mismatch for {rel}"
    if record.get("worker_exit_code") != 0:
        return f"worker_exit_code must be 0 for {rel}, got {record.get('worker_exit_code')!r}"
    if not _is_number(record.get("driver_process_ms")) or record["driver_process_ms"] < 0:
        return f"driver_process_ms must be a non-negative number for {rel}"
    if not _is_int(record.get("schema_version")) or record.get("schema_version") != WORKER_SCHEMA_VERSION:
        return f"invalid worker schema_version for {rel}"
    if metadata is not None:
        pdfium_meta = metadata.get("pdfium") or {}
        options = metadata.get("options") or {}
        if pdfium_meta.get("enabled") is False:
            if record.get("pdfium_enabled") is not False:
                return f"PDFium must be disabled for {rel} but worker reported enabled=true"
        elif pdfium_meta.get("enabled") is True:
            if record.get("pdfium_enabled") is True:
                if record.get("pdfium_bind_error"):
                    return f"PDFium bind error for {rel}: {record['pdfium_bind_error']}"
            else:
                if not record.get("pdfium_skipped_reason"):
                    return f"PDFium disabled for {rel} without a recorded fallback reason"
                if not isinstance(record.get("pdfium_worker_failure"), dict):
                    return f"PDFium fallback for {rel} is missing pdfium_worker_failure details"
                if pdfium_meta.get("required") or options.get("fallback_enabled") is False:
                    return f"PDFium fallback is forbidden but was used for {rel}"
    return None


def load_manifest_records(manifest_path: Path) -> list[dict]:
    """Load manifest.jsonl, raising ValueError on malformed content."""
    records: list[dict] = []
    for line_no, line in enumerate(manifest_path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        try:
            record = json.loads(line)
        except json.JSONDecodeError as exc:
            raise ValueError(f"invalid JSON in {manifest_path}:{line_no}: {exc}") from exc
        if not isinstance(record, dict):
            raise ValueError(f"manifest record at line {line_no} is not an object")
        for key in ("local_path", "source"):
            if not isinstance(record.get(key), str) or not record.get(key):
                raise ValueError(f"manifest record at line {line_no} is missing {key!r}")
        records.append(record)
    if not records:
        raise ValueError(f"manifest contains no records: {manifest_path}")
    return records


def validate_result_set(
    records: list[dict],
    manifest: list[dict],
    metadata: dict,
    *,
    corpus_path: Path | None = None,
) -> list[str]:
    """Validate the complete result set against manifest, metadata, and policy."""
    errors: list[str] = []
    if metadata.get("schema_version") != METADATA_SCHEMA_VERSION:
        errors.append(
            f"unsupported metadata schema_version {metadata.get('schema_version')!r} "
            f"(expected {METADATA_SCHEMA_VERSION})"
        )
    meta_corpus = metadata.get("corpus") or {}
    options = metadata.get("options") or {}
    limit = options.get("limit")
    selected_manifest = manifest[:limit] if isinstance(limit, int) else manifest
    expected_manifest_docs = meta_corpus.get("manifest_docs")
    if expected_manifest_docs is not None and expected_manifest_docs != len(manifest):
        errors.append(
            f"metadata corpus.manifest_docs={expected_manifest_docs} does not match "
            f"manifest records={len(manifest)}"
        )
    expected_selected = meta_corpus.get("selected_docs")
    if expected_selected is not None and expected_selected != len(selected_manifest):
        errors.append(
            f"metadata corpus.selected_docs={expected_selected} does not match "
            f"selected manifest records={len(selected_manifest)}"
        )
    expected_docs = meta_corpus.get("expected_docs")
    if expected_docs is not None:
        if len(manifest) != expected_docs:
            errors.append(
                f"manifest has {len(manifest)} records but expected_docs={expected_docs}"
            )
        if len(selected_manifest) != expected_docs:
            errors.append(
                f"selected {len(selected_manifest)} records but expected_docs={expected_docs}"
            )
    counts = metadata.get("counts") or {}
    if counts.get("documents") != len(selected_manifest):
        errors.append(
            f"metadata counts.documents={counts.get('documents')} does not match "
            f"selected manifest records={len(selected_manifest)}"
        )
    if counts.get("worker_failures") != 0:
        errors.append(f"metadata reports worker_failures={counts.get('worker_failures')}")
    if len(records) != len(selected_manifest):
        errors.append(
            f"result count {len(records)} does not match selected manifest count "
            f"{len(selected_manifest)}"
        )
    recorded_paths = [r.get("local_path") for r in records if isinstance(r, dict)]
    if len(recorded_paths) != len(records):
        errors.append("some result records are not JSON objects")
    if len(set(recorded_paths)) != len(recorded_paths):
        errors.append("duplicate local_path entries in results.jsonl")
    expected_paths = [r["local_path"] for r in selected_manifest]
    if recorded_paths != expected_paths:
        missing = sorted(set(expected_paths) - set(recorded_paths))
        extra = sorted(set(recorded_paths) - set(expected_paths))
        if missing:
            errors.append(f"missing result IDs: {missing[:5]}")
        if extra:
            errors.append(f"unexpected result IDs: {extra[:5]}")
        if not missing and not extra:
            errors.append("result record order does not match manifest order")
    else:
        for record, manifest_record in zip(records, selected_manifest):
            err = validate_result_record(
                record,
                manifest_record,
                corpus_path=corpus_path,
                metadata=metadata,
            )
            if err:
                errors.append(f"{manifest_record['local_path']}: {err}")
    fallback_records = [
        r for r in records if isinstance(r, dict) and r.get("pdfium_enabled") is False
    ]
    if (metadata.get("pdfium") or {}).get("enabled") is True:
        actual_fallbacks = [
            r for r in fallback_records if r.get("pdfium_skipped_reason")
        ]
        if counts.get("pdfium_fallbacks_recovered") != len(actual_fallbacks):
            errors.append(
                f"metadata counts.pdfium_fallbacks_recovered="
                f"{counts.get('pdfium_fallbacks_recovered')} does not match "
                f"recorded fallbacks={len(actual_fallbacks)}"
            )
    pdfium_counts = metadata.get("pdfium") or {}
    expected_covered = pdfium_counts.get("covered_docs")
    if expected_covered is not None:
        actual_covered = sum(
            1 for r in records if isinstance(r, dict) and r.get("pdfium_enabled") is True
        )
        if expected_covered != actual_covered:
            errors.append(
                f"metadata pdfium.covered_docs={expected_covered} does not match "
                f"records with pdfium_enabled=true: {actual_covered}"
            )
    return errors
