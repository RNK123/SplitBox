#!/usr/bin/env bash
set -euo pipefail
if ! command -v adb >/dev/null 2>&1; then
  echo "adb non installé." >&2
  exit 1
fi
if ! adb get-state >/dev/null 2>&1; then
  echo "Aucun appareil Android connecté via adb."
  exit 0
fi
adb shell "run-as com.splitbox.installer tail -n 50 files/diagnostics.log" 2>/dev/null || \
  adb logcat -d -v time | grep -i "splitbox" | tail -n 50 || echo "Aucun log SplitBox trouvé."
