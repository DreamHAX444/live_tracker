# ADRs — Architecture Decision Records

| # | Title | Status | Date |
|---|---|---|---|
| 0001 | Single Gradle monorepo for both apps | Accepted | 2026-12-20 |
| 0002 | Stack / toolchain (Gradle 9.9.4, AGP 9.5.x, Kotlin 2.5.0, supabase-kt 3.9.0) | Accepted | 2026-12-20 |
| 0003 | Offline / sync strategy (Room Outbox + idempotent RPC) | Accepted | 2026-12-20 |
| 0004 | Tracker ↔ Controller contract (Private Broadcast + viewer leases) | Accepted | 2026-12-20 |
| 0005 | Auth (anonymous tracker + Google controller, owner/user only) | Accepted | 2026-12-20 |
| 0006 | Lease-backed wake (not 100% manual) | Accepted | 2026-12-20 |

When a decision is superseded, mark the old record "Superseded by ADR-NNNN"
on the day — never delete it.
