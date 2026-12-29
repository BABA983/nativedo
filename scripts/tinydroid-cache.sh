#!/usr/bin/env bash
# Prepare a dedicated compiler cache. Only a manual main build publishes it.
set -euo pipefail
cache=${CCACHE_DIR:?}
mkdir -p "${cache%/*}"
tmp=$(mktemp -d "${cache%/*}/.seed.XXXXXX")
trap 'rm -rf "$tmp"' EXIT

if [[ $1 == restore && ! -d $cache ]]; then
  repo=BABA983/nativedo
  api="repos/$repo/actions"
  run=$(timeout 15 gh api "$api/workflows/tinydroid-cache.yml/runs?branch=main&event=workflow_dispatch&status=success&per_page=1" \
    --jq '.workflow_runs[0] | select(.head_repository.full_name == "BABA983/nativedo" and .path == ".github/workflows/tinydroid-cache.yml") | .id')
  [[ $run =~ ^[0-9]+$ ]] || exit 1
  artifact=$(timeout 15 gh api "$api/runs/$run/artifacts" \
    --jq '.artifacts[] | select(.name == "tinydroid-arm64-debug-v1" and .expired == false) | [.id, .digest] | @tsv')
  read -r id digest <<<"$artifact"
  [[ $id =~ ^[0-9]+$ && $digest =~ ^sha256:[0-9a-f]{64}$ ]] || exit 1
  timeout 180 gh api "$api/artifacts/$id/zip" >"$tmp/cache.zip"
  echo "${digest#sha256:}  $tmp/cache.zip" | sha256sum -c -
  # Only result and manifest files, never ccache.conf, symlinks or executables.
  python3 - "$tmp" <<'PY'
import re, sys, zipfile
from pathlib import Path

root = Path(sys.argv[1])
with zipfile.ZipFile(root / 'cache.zip') as archive:
    for name in archive.namelist():
        if re.fullmatch(r'[0-9a-f]/[0-9a-f]/[0-9a-f]{38}', name):
            archive.extract(name, root / 'entries')
PY
  mv -T "$tmp/entries" "$cache"
  echo "Restored ARM64 Debug compiler cache from https://github.com/$repo/actions/runs/$run"
fi

# Identical ccache format on Ubuntu runners and Debian orbs.
tool=${cache%/*}/ccache
if [[ ! -x $tool ]]; then
  archive=ccache-4.14.4-linux-x86_64-musl-static
  curl --compressed -fsSL --max-time 45 -o "$tmp/tool.tar.xz" \
    "https://github.com/ccache/ccache/releases/download/v4.14.4/$archive.tar.xz"
  echo "fd8e69ccb112308b60e4d2af96dab4f862f92118d115a10510bd6bfd8f52285b  $tmp/tool.tar.xz" | sha256sum -c -
  tar -xJf "$tmp/tool.tar.xz" -C "$tmp" "$archive/ccache"
  mv "$tmp/$archive/ccache" "$tool"
fi
