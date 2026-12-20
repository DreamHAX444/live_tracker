# Glossary — Trace

One definition each. Prevents the agent inventing synonyms that become
duplicate code.

- **Tracker** — the headless app on a tracked phone. No account, no pairing,
  no UI, zero notifications.
- **Controller** — the app the owner uses to watch and control the fleet.
  Google sign-in, PIN/biometric lock.
- **Device** — one tracked phone (one tracker installation).
- **User** — a person with a role (owner or user). Not a device.
- **Owner** — the fleet owner (role). Full control.
- **Fleet** — all devices belonging to one owner.
- **Viewer lease** — a renewable 60 s server record that a controller holds
  while viewing a tracker; the tracker stays awake while any lease exists.
- **Keep Awake hold** — an explicit 15-min owner hold on a tracker.
- **Hard wake-ceiling** — the tracker's independent 15-min local limit; it
  can never stay awake forever.
- **TrackerPowerState** — the 3-state tracker power machine:
  SLEEP_STANDBY / AWAKE_LIVE / MEDIA_ACTIVE.
- **DeviceHealthState** — the 4 named controller display states:
  ONLINE_LIVE / IDLE_HEALTHY / DEGRADED / OFFLINE_UNKNOWN.
- **Outbox** — the tracker's transactional local queue of unsynced rows.
- **Heartbeat** — the tracker's compact telemetry ping (30 s while awake;
  15–30 min check-ins in sleep).
- **FGS** — Android foreground service.
- **Enrollment window** — the 10-minute Owner-controlled window during
  which a fresh anonymous tracker can be approved into the fleet.
- **Snapshot fallback** — the encrypted periodic JPEG shown when live video
  cannot connect (double-symmetric CGNAT).
- **Ack watermark** — the point up to which geofence crossings have been
  acknowledged; only fresh events past it raise alarms.
