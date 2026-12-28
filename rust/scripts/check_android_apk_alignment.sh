#!/usr/bin/env bash
set -euo pipefail

apk=${1:?Usage: check_android_apk_alignment.sh path/to/app.apk}
if [[ ! -f "$apk" ]]; then
    echo "APK not found: $apk" >&2
    exit 1
fi
if ! command -v readelf >/dev/null 2>&1; then
    echo 'readelf is required to inspect ELF LOAD alignments.' >&2
    exit 1
fi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
zipalign=${ZIPALIGN:-}
if [[ -z "$zipalign" && -n "$sdk" && -d "$sdk/build-tools" ]]; then
    zipalign=$(find "$sdk/build-tools" -type f -name zipalign 2>/dev/null | sort -V | tail -n 1 || true)
fi
if [[ -z "$zipalign" ]]; then
    zipalign=$(command -v zipalign || true)
fi
if [[ -z "$zipalign" ]]; then
    echo 'Set ANDROID_HOME or ZIPALIGN to find the Android build-tools zipalign.' >&2
    exit 1
fi

scratch_dir=$(mktemp -d)
trap 'rm -rf -- "$scratch_dir"' EXIT
unzip -q "$apk" 'lib/*/*.so' -d "$scratch_dir"
for abi_dir in "$scratch_dir"/lib/*; do
    [[ -d "$abi_dir" ]] || continue
    abi=$(basename "$abi_dir")
    case "$abi" in
        arm64-v8a|armeabi-v7a|x86_64) ;;
        *)
            echo "Unexpected orphan ABI directory in APK: lib/$abi" >&2
            exit 1
            ;;
    esac
done
for abi in arm64-v8a armeabi-v7a x86_64; do
    if [[ ! -f "$scratch_dir/lib/$abi/libmattar_ffi.so" ]]; then
        echo "Missing packaged libmattar_ffi.so for $abi" >&2
        exit 1
    fi
done

# Android's 16 KB devices use 64-bit ABIs. Also check Mattar's own 32-bit build.
for library in "$scratch_dir"/lib/{arm64-v8a,x86_64}/*.so "$scratch_dir/lib/armeabi-v7a/libmattar_ffi.so"; do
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

"$zipalign" -c -P 16 4 "$apk"
echo 'Packaged native libraries and APK ZIP entries passed 16 KB alignment checks.'
