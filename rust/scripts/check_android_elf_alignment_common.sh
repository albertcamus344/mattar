#!/usr/bin/env bash
# Shared ELF 16 KB LOAD alignment verification for Android APK and AAB archives.
# Sourced by check_android_apk_alignment.sh and check_android_aab_alignment.sh.

verify_android_archive_elf_alignment() {
    local archive_path=${1:?archive_path required}
    local lib_prefix=${2:?lib_prefix required}
    local archive_label=${3:?archive_label required}

    if ! command -v readelf >/dev/null 2>&1; then
        echo 'readelf is required to inspect ELF LOAD alignments.' >&2
        return 1
    fi

    (
        set -euo pipefail
        scratch_dir=$(mktemp -d)
        trap 'rm -rf -- "$scratch_dir"' EXIT

        unzip -q "$archive_path" "${lib_prefix}/*/*.so" -d "$scratch_dir"

        for abi_dir in "$scratch_dir"/"$lib_prefix"/*; do
            [[ -d "$abi_dir" ]] || continue
            abi=$(basename "$abi_dir")
            case "$abi" in
                arm64-v8a|armeabi-v7a|x86_64) ;;
                *)
                    echo "Unexpected orphan ABI directory in ${archive_label}: ${lib_prefix}/${abi}" >&2
                    exit 1
                    ;;
            esac
        done

        for abi in arm64-v8a armeabi-v7a x86_64; do
            if [[ ! -f "$scratch_dir/${lib_prefix}/${abi}/libmattar_ffi.so" ]]; then
                echo "Missing packaged libmattar_ffi.so for ${abi} in ${archive_label}" >&2
                exit 1
            fi
        done

        # Android's 16 KB devices use 64-bit ABIs. Also check Mattar's own 32-bit build.
        for library in \
            "$scratch_dir"/"$lib_prefix"/{arm64-v8a,x86_64}/*.so \
            "$scratch_dir/${lib_prefix}/armeabi-v7a/libmattar_ffi.so"; do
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
    )
}
