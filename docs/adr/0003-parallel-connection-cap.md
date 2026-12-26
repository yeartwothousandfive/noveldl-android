# ADR 0003: Six-Lane Parallel Download Cap with Work-Stealing and Cooldown

- **Status**: Accepted
- **Date**: 2026-12-27

## Context

Downloading 1,000+ chapter web novels sequentially is slow on mobile networks, but unrestricted concurrency triggers HTTP 429 rate limits, Cloudflare challenges, excessive QuickJS VM memory consumption, and SQLite write contention.

## Decision

Cap parallel chapter download lanes per job at `UserSettings.MAX_PARALLEL_CONNECTIONS = 6` (default `3`, clamped via `UserSettings.clampParallelConnections`), paired with:

- `DownloadPartPlanner` partitioning pending chapters into contiguous segments.
- `PartWorkQueue` allowing idle lanes to steal chapters from the tail of the largest remaining sibling partition.
- Staggered lane startup (`LANE_STAGGER_MS = 150ms`) and shared adaptive 429 cooldown (`RATE_LIMIT_COOLDOWN_MS = 4000ms`).
- Batched Room status commits (`ChapterStatusBatchWriter`) and cached job-status polling (`JobStatusPoller`) to keep SQLite contention low across concurrent lanes.
- Per-host OkHttp dispatcher cap (`maxRequestsPerHost = 8`) aligned with the 6-lane ceiling.

## Consequences

- **Positive**: Dramatic speedups on long novels while keeping memory usage bounded (at most 6 concurrent QuickJS sessions) and respecting origin rate limits.
- **Positive**: Work-stealing prevents tail latency when one lane encounters slow chapters.
- **Negative**: Power users cannot exceed 6 simultaneous lanes per job without modifying the cap.

## Alternatives Considered

- **Single-lane sequential downloads**: Too slow for long-running serials.
- **Unbounded or 16+ parallel lanes**: Exhausts QuickJS memory on mid-range Android devices and triggers aggressive Cloudflare/429 blocks on most sources.

## References

- `app/src/main/java/com/noveldl/app/core/preferences/AppPreferences.kt`
- `app/src/main/java/com/noveldl/app/core/download/DownloadPartPlanner.kt`
- `app/src/main/java/com/noveldl/app/core/download/ChapterDownloadLane.kt`
