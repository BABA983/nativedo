#!/usr/bin/env bash
# Check host hooks and UI access changes against the original subtree snapshot.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export NATIVEDO_ROOT="$ROOT"
exec python3 "$ROOT/scripts/telegram_hook_guard.py" "$@"
