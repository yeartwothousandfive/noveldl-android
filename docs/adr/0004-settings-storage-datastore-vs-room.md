# ADR 0004: Persistence Split — DataStore for Settings, Room for Relational State, Encrypted Storage for Cookies

- **Status**: Accepted
- **Date**: 2026-12-27

## Context

NovelDL persists three distinct categories of state: lightweight user preferences (theme, parallel lanes, volume split size, request delay, User-Agent), structured relational data (plugin repositories, available/installed plugins, download jobs, thousands of chapter rows), and sensitive session cookies synced from WebView/OkHttp.

## Decision

Use purpose-built storage layers matched to each data shape:

1. **Jetpack Preferences DataStore (`AppPreferences`)** for scalar user settings (`UserSettings`) — reactive `Flow` updates, atomic writes, and no SQL migration burden for simple flags.
2. **Room SQLite (`NovelDlDatabase`)** for relational entities (`plugin_repositories`, `available_plugins`, `installed_plugins`, `download_jobs`, `download_chapters`) with explicit versioned migrations (`MIGRATION_1_2` through `MIGRATION_4_5`), foreign-key cascades, and transactional bulk operations. UI layers consume pure domain read models rather than Room entities/DAOs directly.
3. **Encrypted SharedPreferences (`EncryptedCookiePersistence` + `AndroidKeystoreCookieCrypto`)** for persisted cookies — AES-GCM encryption at rest with registrable-domain partitioning and host-only WebView cookie imports.

## Consequences

- **Positive**: Each store has minimal schema coupling and clear security/transactional guarantees.
- **Positive**: Download queue queries, pagination, and cascade deletes remain fast even with thousands of chapter rows.
- **Negative**: Developers must know which store owns a given piece of state and maintain Room migrations when entity schemas evolve.

## Alternatives Considered

- **Room for everything (including key-value settings)**: Adds unnecessary SQL boilerplate and schema migrations for simple UI toggles.
- **SharedPreferences / JSON files for download queue**: Poor query performance, race-prone partial writes, and no foreign-key integrity.

## References

- `app/src/main/java/com/noveldl/app/core/preferences/AppPreferences.kt`
- `app/src/main/java/com/noveldl/app/core/database/NovelDlDatabase.kt`
- `app/src/main/java/com/noveldl/app/core/network/EncryptedCookiePersistence.kt`
