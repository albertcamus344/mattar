#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=check_android_elf_alignment_common.sh
source "$script_dir/check_android_elf_alignment_common.sh"

apk=${1:?Usage: check_android_apk_alignment.sh path/to/app.apk}
if [[ ! -f "$apk" ]]; then
    echo "APK not found: $apk" >&2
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

verify_android_archive_elf_alignment "$apk" 'lib' 'APK'

"$zipalign" -c -P 16 4 "$apk"
echo 'Packaged native libraries and APK ZIP entries passed 16 KB alignment checks.'
