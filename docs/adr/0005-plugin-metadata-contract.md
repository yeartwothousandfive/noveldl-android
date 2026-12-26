# ADR 0005: Plugin Metadata Contract, `NovelStatus`, and Removal of Unused Manifest Fields

- **Status**: Accepted
- **Date**: 2026-12-27

## Context

Community LNReader plugin manifests and JS scripts expose several fields and conventions that vary in usefulness or safety inside NovelDL:

- The upstream `NovelStatus` enum historically included a `STUB` value that had no distinct meaning in EPUB metadata or UI rendering.
- Catalog paging originally relied solely on empty-list or duplicate-item heuristics, causing extra redundant requests or premature termination on some sources.
- `plugins.min.json` manifests sometimes include `customJS` and `customCSS` URLs intended for reader WebViews, which NovelDL never executed or exposed in UI — carrying dead Room columns and posing an XSS/cookie-access security risk if ever injected blindly.

## Decision

1. **Runtime capability discovery**: `__loadPlugin` inspects live plugin instances into `PluginMetadata` (`id`, `name`, `site`, `version`, `icon`, `hasParsePage`, `hasFilters`).
2. **Clean `NovelStatus`**: Remove `STUB` from `@libs/novelStatus`, retaining the standard publication statuses (`Unknown`, `Ongoing`, `Completed`, `Licensed`, `PublishingFinished`, `Cancelled`, `OnHiatus`, `Inactive`).
3. **Explicit pagination signal**: Support `hasMorePages` / `totalPages` envelopes in `PaginatedNovels` (`hasExplicitPaginationSignal = true`), falling back to duplicate-item heuristics only when a plugin returns a bare array.
4. **Drop `customJs`/`customCss` fields**: Remove unused `customJs`/`customCss` from `PluginManifestItem`, `AvailablePluginEntity` (via Room `MIGRATION_4_5`), `AvailablePlugin`, and `PluginRepositoryManager`. `Json { ignoreUnknownKeys = true }` ensures upstream manifests containing those keys still parse cleanly.

## Consequences

- **Positive**: Eliminates dead database columns and misleading dead code while preserving full compatibility with existing `plugins.min.json` manifests.
- **Positive**: Explicit pagination eliminates redundant trailing network requests for modern plugins.
- **Negative**: If per-source reader styling/scripting is ever reconsidered, it will require a dedicated security review and a new Room migration.

## Alternatives Considered

- **Implementing WebView `customJS`/`customCSS` injection**: Rejected because NovelDL exports EPUBs rather than hosting an in-app HTML reader, and injecting remote JS into the Cloudflare verification WebView would widen the XSS/cookie attack surface.
- **Keeping `customJs`/`customCss` as unused columns**: Rejected to keep the schema honest and minimal.

## References

- `docs/plugin-api.md`
- `app/src/main/res/raw/lnreader_bootstrap.js`
- `app/src/main/java/com/noveldl/app/core/plugin/model/PluginModels.kt`
- `app/src/main/java/com/noveldl/app/core/database/NovelDlDatabase.kt`
