#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
# shellcheck source=check_android_elf_alignment_common.sh
source "$script_dir/check_android_elf_alignment_common.sh"

aab=${1:?Usage: check_android_aab_alignment.sh path/to/app.aab}
if [[ ! -f "$aab" ]]; then
    echo "AAB not found: $aab" >&2
    exit 1
fi

verify_android_archive_elf_alignment "$aab" 'base/lib' 'AAB'

echo 'Packaged AAB native libraries passed 16 KB ELF LOAD alignment checks.'
