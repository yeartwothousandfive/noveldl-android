# AGENTS.md

Agent-executed planning context for NovelDL (Android). Read this before making
changes. Kept in sync with `README.md` build commands, `gradle/libs.versions.toml`
dependencies, and `plans/README.md`.

## Project

NovelDL — turn web novels into clean, offline-ready EPUB ebooks on Android.
Kotlin 2.1, Jetpack Compose (Material 3), Hilt, Room, WorkManager, OkHttp, Jsoup,
QuickJS (`quickjs-kt`). Built from `main`.

## Build / test commands

```bash
# Full local verification (debug): lint + unit tests + debug APK
./gradlew lintDebug testDebugUnitTest assembleDebug

# Lint only
./gradlew lintDebug

# Unit tests only
./gradlew testDebugUnitTest

# CI runs on push/PR (.github/workflows/ci.yml):
./gradlew lintDebug testDebugUnitTest compileDebugAndroidTestKotlin assembleDebug -PtargetAbis=arm64-v8a --stacktrace
```

> **No-heavy-build note (this Termux/Android host):** do not run Gradle or the
> Gradle daemon locally — it may exhaust memory and kill the process. Rely on CI
> (`.github/workflows/ci.yml`) for `lintDebug`/`testDebugUnitTest` verification,
> and pull the CI log to diagnose failures. Local agent work is limited to file
> edits, `git`, and lightweight checks (`bash -n`, `grep`, `ls`).

## Release signing (CI only, `.github/workflows/release.yml`)

Required repository secrets (never hardcode, never commit):

- `ANDROID_KEYSTORE_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

Local version overrides (read by `app/build.gradle.kts`): `APP_VERSION_NAME`,
`APP_VERSION_CODE`.

## Module layout

- `core/browse` — URL auto-matcher (`NovelUrlMatcher`), chapter range parser
  (`ChapterRangeSelector`), multi-source search (`PluginBrowseService`, returning
  `PaginatedNovels` with explicit `hasMorePages` signal when provided by plugins
  and dedup fallback otherwise).
- `core/common` — Unified service→UI error model (`AppError`: `Cloudflare`,
  `Network`, `Plugin`, `Unknown`). Keep `PluginRuntimeException` internal to
  the plugin/worker layers; convert at service boundaries via
  `AppError.fromThrowable(...)`.
- `core/database` — Room SQLite schema v5 (`MIGRATION_1_2`..`MIGRATION_4_5`:
  `plugin_repositories`, `available_plugins`, `installed_plugins`,
  `download_jobs`, `download_chapters`). Entities/DAOs are confined to
  `core/database`, `core/download`, and `core/plugin/repository` — UI reads
  domain models (`InstalledPlugin`, `AvailablePlugin`, `PluginRepository`,
  `DownloadJob`, `ExportedEpub`, `DownloadStatus`).
- `core/download` — Multi-part partition planner (`DownloadPartPlanner`),
  live speed/part bus (`DownloadProgressTracker`), per-chapter disk cache
  (`ChapterCacheStorage` with deletion tombstones), incremental updater
  (`IncrementalUpdateService`), queue manager (`DownloadQueueManager` with
  atomic `enqueueDownloads`, safe work cancellation, and `pruneOrphanedExports`),
  foreground `NovelDownloadWorker` orchestrating `ChapterDownloadLane`,
  `EpubPackager`, `DownloadProgressReporter`, and `DownloadWorkerParams`.
- `core/epub` — Pure-Kotlin EPUB 3.0 builder (`EpubBuilder`), XHTML 5 sanitizer
  (`EpubHtmlSanitizer`), multi-volume planner (`EpubVolumePlanner`), image
  validator (`EpubImageFetcher`, `ImageFormatDetector`), `MediaStore` +
  `FileProvider` exporter (`EpubExportManager` with orphan pruning).
- `core/logging` — Persistent ring-buffer diagnostic logger with URL/PII
  redaction, plugin JS stack stripping on export, coroutine/thread-local
  correlation IDs (`LogCorrelation` / `withLogCorrelation`), and crash capture
  (`AppLogger`).
- `core/network` — Size-capped OkHttp disk cache (50 MB under `cacheDir/http_cache`),
  encrypted `PersistentCookieJar` (registrable-domain partitioned; host-only
  strict WebView cookie import; third-party cookies disabled in
  `CloudflareWebViewDialog`), `UserAgentProvider`, `CloudflareDetector`.
- `core/plugin` — Import-only manifest parser, metadata-only backup/restore
  (`exportPlugins` / `importPlugins`), in-memory script cache in
  `PluginRepositoryManager` (evicted on install/update/uninstall), sandboxed
  LNReader runtime (`LnReaderJsRuntime` with LRU warm session cache via
  `withCachedSession` / `invalidateSession`, `JsRuntimeHost` / `QuickJsHost`,
  `JsoupDomBridge`, `JsRuntimeFetchBridge` with `SsrfGuard` private/reserved IP
  blocklist, `LnReaderJsBootstrap` loading `res/raw/lnreader_bootstrap.js`).
  See `docs/plugin-api.md` and `docs/adr/`.
- `ui/*` — Jetpack Compose Material 3 screens (`browse`, `source`, `novel`,
  `queue`, `plugins`, `settings`, `logs`, `webview`, `navigation`) and focused
  reusable components (`ui/components/`).

## Key dependencies & caveats

- `quickjs-kt = 1.0.0-alpha13` (`gradle/libs.versions.toml`) — alpha, on the
  critical plugin-runtime path. Strictly pinned via `resolutionStrategy` in
  `app/build.gradle.kts` and isolated behind `JsRuntimeHost` / `QuickJsHost`
  so upgrading to 1.0 stable only touches `QuickJsHost.kt`. Do not upgrade
  without an ADR.
- `androidx.work:work-runtime = 2.10.0` (`gradle/libs.versions.toml`) —
  WorkManager 2.9+ merged `CoroutineWorker` and Kotlin APIs directly into
  `work-runtime`; `work-runtime-ktx` is an empty stub and was dropped in Plan 019.
- Compose BOM, WorkManager, Room, Hilt, OkHttp, Jsoup, Coil.
- `.editorconfig` at repo root: spaces, indent 4, LF, UTF-8.

## Repo conventions

- Commits: conventional commits, e.g. `feat(webview): ...`, `fix(plugin): ...`,
  `docs: ...`, `chore(dx): ...`. See `git log`.
- Anti-brand rule (global project memory): never mention unrelated third-party
  apps, services, websites, or brand names in code, comments, README/docs, or
  commit messages. Use purely fictional placeholder names for examples/mockups.
  Only name third-party software that is an actual component/library/dependency.

## Plans & how to run one

- Plans live in `plans/` (numbered `001-*.md` … `036-*.md`), indexed by
  `plans/README.md` with an execution-order/status table, dependencies, and
  drift-check baselines.
- Each plan is self-contained: current-state excerpts, exact commands, expected
  results, scope, done criteria, STOP conditions. Run every verification command
  and confirm the expected result before moving on. On a STOP condition, stop
  and report — do not improvise.
- When done, update the plan's status row in `plans/README.md` (unless a
  reviewer maintains the index).
- Git workflow per plan: dedicated branch (e.g. `advisor/001-pre-commit-hooks`),
  conventional-commit message, **do not push or open a PR unless instructed**.

## Pre-commit hook

- `.git/hooks/pre-commit` runs `./gradlew lintDebug testDebugUnitTest` and
  blocks the commit on failure.
- `.git/hooks/` is **not tracked by Git**, so each clone must install the hook
  separately: copy `pre-commit` into `.git/hooks/` and `chmod +x`. Documented
  here because it is not part of the committed tree.
