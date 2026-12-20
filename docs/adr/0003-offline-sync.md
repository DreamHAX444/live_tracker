# ADR-0003 — Offline / sync strategy

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** user (approved in final-plan.md 2026-12-20 00:46)

## Context

Trackers lose network constantly (Doze, tunnels, dead zones). Location and
events must never be lost and never duplicated, and the controller must show
something useful while offline.

## Decision

- Tracker: transactional Room Outbox, 50-row batches via idempotent RPC,
  `ON CONFLICT (device_id, recorded_at, seq) DO NOTHING`.
- Spatio-temporal dedupe before the outbox (≥20 m / ≥15° / ≥15 min).
- FLP hardware batching + WorkManager check-ins (15–30 min) in sleep.
- Controller: Room past-day cache for trails (−93% egress); camera cache
  (D5) read-first; hydrate from Room first on resume.
- Single source of truth: server `now()` for leases/crossings; monotonic
  `state_seq` fences stale state.

## Considered options

1. **Outbox + idempotent RPC (chosen)** — exactly-once effect, survives
   any kill path, cheap on the free tier.
2. Fire-and-forget live send only — rejected: data loss on every network gap.
3. Local-first with conflict resolution — rejected: overkill for v1; the
   server is the single source of truth and the tracker is append-only.

## Consequences

- The outbox is the law: no feature writes location/events straight to the
  network.
- Offline auth-refresh failure = paused, never logout (FR-8).
