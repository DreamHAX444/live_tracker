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
./gradlew :core:common:test :core:domain:test testDebugUnitTest
./gradlew lintDebug
./gradlew detekt ktlintCheck
if adb devices 2>/dev/null | grep -q "device$"; then
  ANDROID_MODULES=(
    "app-tracker"
    "app-controller"
    "core/data-local"
    "core/data-supabase"
    "core/design-system"
    "core/navigation"
    "feature/auth"
    "feature/diagnostics"
    "feature/files"
    "feature/map"
    "feature/media"
    "feature/updates"
  )
  for mod in "${ANDROID_MODULES[@]}"; do
    if [ ! -d "${mod}/src/androidTest" ] || ! find "${mod}/src/androidTest" -type f \( -name "*.kt" -o -name "*.java" \) | grep -q .; then
      echo "connectedDebugAndroidTest SKIPPED for :${mod//\//:} (no src/androidTest sources)."
      continue
    fi
    gradle_mod=":${mod//\//:}"
    echo "Running ${gradle_mod}:connectedDebugAndroidTest sequentially..."
    ./gradlew "${gradle_mod}:connectedDebugAndroidTest" --no-daemon --max-workers=1
    xml_dir="${mod}/build/outputs/androidTest-results/connected/debug"
    xml_found=0
    if [ -d "$xml_dir" ]; then
      for xml in "$xml_dir"/TEST-*.xml; do
        [ -f "$xml" ] || continue
        xml_found=1
        if grep -Eq 'failures="[1-9]|errors="[1-9]' "$xml"; then
          echo "ERROR: Instrumentation failures/errors found in $xml:"
          cat "$xml"
          exit 1
        fi
        echo "OK: $xml passed (0 failures, 0 errors)."
      done
    fi
    if [ "$xml_found" -eq 0 ]; then
      echo "ERROR: No TEST-*.xml produced for ${gradle_mod}:connectedDebugAndroidTest"
      exit 1
    fi
  done
else
  echo "No device/emulator attached — instrumented tests SKIPPED and recorded as blocked."
  echo "Record the block in PROGRESS.md with device/emulator details; do not silently skip."
fi
echo "verify-phase.sh: GATE GREEN"
