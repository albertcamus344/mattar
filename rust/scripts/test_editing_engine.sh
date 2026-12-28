#!/usr/bin/env bash
set -euo pipefail

manifest="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/Cargo.toml"
visual=(cargo test --manifest-path "$manifest" -p mattar-core --locked --test pdfium_visual_rendering)
visual_list=$("${visual[@]}" -- --list)
visual_tests=()
while IFS= read -r case_name; do
    visual_tests+=("$case_name")
done < <(awk -F ': ' '$2 == "test" {print $1}' <<< "$visual_list")
if [[ ${#visual_tests[@]} -eq 0 ]]; then
    echo 'No PDFium visual rendering tests found.' >&2
    exit 1
fi

skip_visual=()
for case_name in "${visual_tests[@]}"; do
    skip_visual+=(--skip "$case_name")
done

result=0
cargo test --manifest-path "$manifest" --workspace --locked -- --nocapture "${skip_visual[@]}" || result=1
# Each test gets its own PDFium lock. An assertion cannot hide other failures.
for case_name in "${visual_tests[@]}"; do
    "${visual[@]}" -- --exact "$case_name" --nocapture || result=1
done
exit "$result"
