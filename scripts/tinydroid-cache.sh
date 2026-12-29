#!/usr/bin/env bash
# Only a manual main build publishes these caches. Never unpack into ~/.gradle.
set -euo pipefail
cache=${CCACHE_DIR:?}
name=tinydroid-arm64-debug-v1
if [[ $1 == gradle ]]; then
  [[ ${TINYDROID_NO_GRADLE_CACHE:-0} != 1 ]] || exit 0
  cache=${TINYDROID_BUILD_CACHE:?}
  cache=${cache%/tasks}
  name=tinydroid-gradle-v1
fi
mkdir -p "${cache%/*}"
tmp=$(mktemp -d "${cache%/*}/.seed.XXXXXX")
trap 'rm -rf "$tmp"' EXIT

if [[ $1 != prepare && ! -d $cache ]]; then
  repo=BABA983/nativedo
  api="repos/$repo/actions"
  run=$(timeout 15 gh api "$api/workflows/tinydroid-cache.yml/runs?branch=main&event=workflow_dispatch&status=success&per_page=1" \
    --jq '.workflow_runs[0] | select(.head_repository.full_name == "BABA983/nativedo" and .path == ".github/workflows/tinydroid-cache.yml") | .id')
  [[ $run =~ ^[0-9]+$ ]] || exit 1
  artifact=$(timeout 15 gh api "$api/runs/$run/artifacts" \
    --jq ".artifacts[] | select(.name == \"$name\" and .expired == false) | [.id, .digest, .size_in_bytes] | @tsv")
  read -r id digest size <<<"$artifact"
  [[ $id =~ ^[0-9]+$ && $digest =~ ^sha256:[0-9a-f]{64}$ && $size =~ ^[1-9][0-9]*$ ]] || exit 1
  # A single transfer takes over a minute on small orbs. Verify the complete
  # archive before extraction, including when a server ignores a Range header.
  for i in 0 1 2 3; do
    range="$((size*i/4))-$((size*(i+1)/4-1))"
    timeout 90 gh api -H "Range: bytes=$range" "$api/artifacts/$id/zip" >"$tmp/part$i" &
    pids[i]=$!
  done
  failed=0
  for pid in "${pids[@]}"; do wait "$pid" || failed=1; done
  (( ! failed )) || exit 1
  cat "$tmp"/part* >"$tmp/cache.zip"
  echo "${digest#sha256:}  $tmp/cache.zip" | sha256sum -c -
  # Only Gradle task keys, dependency files/metadata or ccache entries. No
  # init scripts, properties, lock files or project-local incremental state.
  python3 - "$tmp" "$1" <<'PY'
import re, sys, zipfile
from pathlib import Path

root = Path(sys.argv[1])
entries = root / 'entries'
allowed = r'[0-9a-f]/[0-9a-f]/[0-9a-f]{38}'
if sys.argv[2] == 'gradle':
    allowed = (r'tasks/[0-9a-f]{32}|modules-2/(?:'
               r'files-2\.1/[^/]+/[^/]+/[^/]+/[0-9a-f]{1,40}/[^/]+\.(?:jar|aar|pom|module)|'
               r'metadata-2\.\d+/(?:(?:module-artifact|module-metadata|resource-at-url)\.bin|'
               r'descriptors/[^/]+/[^/]+/[^/]+/[0-9a-f]+/descriptor\.bin))')
with zipfile.ZipFile(root / 'cache.zip') as archive:
    for name in archive.namelist():
        if '..' not in Path(name).parts and re.fullmatch(allowed, name):
            archive.extract(name, entries)
if sys.argv[2] == 'gradle' and not all((entries / d).is_dir() for d in ('tasks', 'modules-2')):
    sys.exit('Incomplete Gradle seed')
PY
  mv -T "$tmp/entries" "$cache"
  echo "Restored $name from https://github.com/$repo/actions/runs/$run"
fi

[[ $1 != gradle ]] || exit 0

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
