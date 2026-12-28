#!/usr/bin/env bash
set -euo pipefail

aab=${1:?Usage: check_android_aab_alignment.sh path/to/app.aab}
if [[ ! -f "$aab" ]]; then
    echo "AAB not found: $aab" >&2
    exit 1
fi
if ! command -v readelf >/dev/null 2>&1; then
    echo 'readelf is required to inspect ELF LOAD alignments.' >&2
    exit 1
fi

scratch_dir=$(mktemp -d)
trap 'rm -rf -- "$scratch_dir"' EXIT
unzip -q "$aab" 'base/lib/*/*.so' -d "$scratch_dir"
for abi_dir in "$scratch_dir"/base/lib/*; do
    [[ -d "$abi_dir" ]] || continue
    abi=$(basename "$abi_dir")
    case "$abi" in
        arm64-v8a|armeabi-v7a|x86_64) ;;
        *)
            echo "Unexpected orphan ABI directory in AAB: base/lib/$abi" >&2
            exit 1
            ;;
    esac
done
for abi in arm64-v8a armeabi-v7a x86_64; do
    if [[ ! -f "$scratch_dir/base/lib/$abi/libmattar_ffi.so" ]]; then
        echo "Missing packaged libmattar_ffi.so for $abi in AAB" >&2
        exit 1
    fi
done

# Android's 16 KB devices use 64-bit ABIs. Also check Mattar's own 32-bit build.
for library in "$scratch_dir"/base/lib/{arm64-v8a,x86_64}/*.so "$scratch_dir/base/lib/armeabi-v7a/libmattar_ffi.so"; do
    alignments=$(LC_ALL=C readelf -lW "$library" | awk '$1 == "LOAD" {print $NF}')
    if [[ -z "$alignments" ]]; then
        echo "No ELF LOAD segments in ${library#"$scratch_dir/"}" >&2
        exit 1
    fi
    for alignment in $alignments; do
        if (( alignment < 16384 )); then
            echo "Unaligned ELF LOAD segment in ${library#"$scratch_dir/"} ($alignment)" >&2
            exit 1
        fi
    done
done

echo 'Packaged AAB native libraries passed 16 KB ELF LOAD alignment checks.'
