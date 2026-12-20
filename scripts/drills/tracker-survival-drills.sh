#!/usr/bin/env bash
# scripts/drills/tracker-survival-drills.sh — Sub-Phase 4c / B11 ADB survival drills.
# Exercises Doze, force-stop, Restricted standby bucket, Data Saver, network handoff,
# FGS count check, zero-notification check, and historical exit reasons.
# Usage: ./scripts/drills/tracker-survival-drills.sh [device_serial]

set -euo pipefail

PKG="com.livetracker.tracker"
ADB=(adb)
if [[ $# -ge 1 && -n "${1}" ]]; then
  ADB=(adb -s "${1}")
fi

echo "==> Checking attached device"
"${ADB[@]}" get-state

echo "==> 1. Verifying :bg services & zero FGS in SLEEP_STANDBY"
"${ADB[@]}" shell dumpsys activity services "${PKG}" | sed -n '1,60p'

echo "==> 2. Verifying zero active notifications for ${PKG}"
"${ADB[@]}" shell dumpsys notification --noredact | grep -i "${PKG}" || echo "OK: zero notifications"

echo "==> 3. Doze deep-idle drill"
"${ADB[@]}" shell dumpsys battery unplug
"${ADB[@]}" shell dumpsys deviceidle force-idle
"${ADB[@]}" shell dumpsys deviceidle get deep
"${ADB[@]}" shell dumpsys deviceidle unforce
"${ADB[@]}" shell dumpsys battery reset

echo "==> 4. Standby bucket drill (restricted -> active)"
"${ADB[@]}" shell am set-standby-bucket "${PKG}" restricted
"${ADB[@]}" shell am get-standby-bucket "${PKG}"
"${ADB[@]}" shell am set-standby-bucket "${PKG}" active

echo "==> 5. Data Saver drill (restrict-background)"
"${ADB[@]}" shell cmd netpolicy set restrict-background true
"${ADB[@]}" shell cmd netpolicy get restrict-background
"${ADB[@]}" shell cmd netpolicy set restrict-background false

echo "==> 6. Network handoff drill (airplane on -> off)"
"${ADB[@]}" shell cmd connectivity airplane-mode enable
sleep 3
"${ADB[@]}" shell cmd connectivity airplane-mode disable

echo "==> 7. Force-stop drill (expect REASON_USER_STOPPED recorded on next wake)"
"${ADB[@]}" shell am force-stop "${PKG}"
"${ADB[@]}" shell dumpsys activity exit-info "${PKG}" | sed -n '1,40p'

echo "==> 8. JobScheduler / WorkManager check"
"${ADB[@]}" shell dumpsys jobscheduler | grep -A 5 "${PKG}" || echo "WARN: no scheduled jobs found"

echo "==> Drills complete for ${PKG}"
