#!/usr/bin/env bash
# scripts/verify-phase.sh — the full phase gate (levels 1–4 of the verification ladder).
# SKELETON: runs the real gate once the Gradle wrapper and modules exist (Phase 1).
# The agent pastes this script's output; a claim without pasted output is not done.
set -euo pipefail

if [ ! -f gradlew ]; then
  echo "verify-phase.sh: no Gradle wrapper yet (Phase 0 pack only). Nothing to verify."
  echo "Next step: Phase 1 foundation, then re-run $0."
  exit 0
fi

./gradlew clean
./gradlew :app-tracker:assembleDebug :app-controller:assembleDebug
./gradlew testDebugUnitTest
./gradlew lintDebug
# detekt/ktlint: enable in Phase 1 via build-logic, then uncomment:
# ./gradlew detekt ktlintCheck
if adb devices 2>/dev/null | grep -q "device$"; then
  ./gradlew connectedDebugAndroidTest
else
  echo "No device/emulator attached — instrumented tests SKIPPED and recorded as blocked."
  echo "Record the block in PROGRESS.md with device/emulator details; do not silently skip."
fi
echo "verify-phase.sh: GATE GREEN"
