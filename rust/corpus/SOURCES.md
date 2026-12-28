# Curated PDF corpus

Downloaded: 2026-12-23

Total files: 1000 unique PDFs (38.5 MB)

| Source | Files | Repository | Commit | License |
|---|---:|---|---|---|
| pdf20examples | 7 | https://github.com/pdf-association/pdf20examples | `c20f2c17bfcc4baab7cfe62e70fae64caf14d5fa` | See repository LICENSE.md |
| pdfbox | 139 | https://github.com/apache/pdfbox | `39ce5956fbfe44f8e6684ff057347178ef01499c` | Apache-2.0 (individual test files may vary) |
| pdfium | 351 | https://pdfium.googlesource.com/pdfium | `8d9f8aba18d48f3433103eae6851cde525821a26` | BSD-3-Clause (individual test files may vary) |
| qpdf | 150 | https://github.com/qpdf/qpdf | `007cd91a12f33407b403da68f8610afaf9eefca5` | Apache-2.0 (individual test files may vary) |
| pdfjs | 250 | https://github.com/mozilla/pdf.js | `fee7cd0a70f98f3b3daed070ea6a3e16596b842d` | Apache-2.0 (individual test files may vary) |
| verapdf | 103 | https://github.com/veraPDF/veraPDF-corpus | `bb75f4f0073d9350dfd058c0162a367e6fadf25e` | CC-BY-4.0 |

Selection: all unique files from pdf20examples, pdfbox, and pdfium; deterministic even samples from qpdf (150) and pdf.js (250); stratified sample from veraPDF (103 across specification groups). Duplicate content across sources was removed by SHA-256. See `manifest.tsv` / `manifest.jsonl` for per-file hashes and metadata.
