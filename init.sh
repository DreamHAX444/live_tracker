#!/usr/bin/env bash
# init.sh — Phase 0 initializer / session-start smoke script.
# Placeholder for Phase 1: until the module skeleton exists, this only checks
# the toolchain and prints the next step. Every session runs it FIRST.
set -euo pipefail

echo "== Trace init =="
echo "Java:  $(java -version 2>&1 | head -n 1 || echo 'NOT FOUND')"
echo "Gradle wrapper: $(test -f gradlew && echo present || echo MISSING — Phase 1 creates it)"
echo "Android SDK: ${ANDROID_HOME:-${ANDROID_SDK_ROOT:-NOT SET}}"
echo "Supabase CLI: $(command -v supabase >/dev/null 2>&1 && echo present || echo 'not installed (Phase 2)')"

if [ -f gradlew ]; then
  echo "== Baseline build =="
  ./gradlew :app-tracker:assembleDebug :app-controller:assembleDebug
  ./gradlew testDebugUnitTest lintDebug
  echo "Baseline OK."
else
  echo "No Gradle wrapper yet — Phase 0 pack only. Next step: Phase 1 foundation"
  echo "(module skeleton + Gradle wrapper), then re-run ./init.sh."
fi
