<div align="center">

# NovelDL

**A 100% native Android web-novel-to-EPUB 3 downloader with VidMate-style multi-part parallel crawling, import-only LNReader JS plugins, and Material You — built with Kotlin & Jetpack Compose.**

[![Android CI](https://github.com/yeartwothousandfive/noveldl-android/actions/workflows/ci.yml/badge.svg)](https://github.com/yeartwothousandfive/noveldl-android/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/yeartwothousandfive/noveldl-android?color=2DD4BF&label=Release)](https://github.com/yeartwothousandfive/noveldl-android/releases)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![License: MIT](https://img.shields.io/badge/License-MIT-25424B.svg)](LICENSE)

</div>

<br />

<p align="center">
  <img src="docs/screenshots/hero-showcase.jpg" alt="NovelDL — Browse, Multi-Part Download Queue, and Novel Preview" width="100%" />
</p>

<br />

## Screenshots

<p align="center">
  <img src="docs/screenshots/screen-browse.jpg" alt="Browse & Paste-URL Auto-Match" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-detail.jpg" alt="Novel Preview & Chapter Range Picker (Light Theme)" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-queue.jpg" alt="Multi-Part Parallel Download Queue & EPUB 3 Export" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-logs.jpg" alt="In-App Diagnostic Logs & Export" width="23.5%" />
</p>

<p align="center">
  <sub><em>Browse & URL Auto-Match &nbsp;·&nbsp; Chapter Range Picker &nbsp;·&nbsp; Multi-Part Parallel Queue &nbsp;·&nbsp; Diagnostic App Logs</em></sub>
</p>

---

## Highlights

- **Multi-Part Parallel Downloader (VidMate-Style Split Connections):**
  - Splits pending chapters across **1x–6x concurrent download parts** (each running its own isolated QuickJS session) with work-stealing tail finish, live segmented per-part progress bars, and rolling `ch/s` throughput readout.
  - Built-in anti-ban safeguards: staggered lane startup, configurable polite request delay, automatic **HTTP 429 rate-limit cooldown**, global consecutive-failure circuit breaker, and instant cross-lane pause on Cloudflare challenges.
- **Resilient `WorkManager` Queue & Per-Chapter Caching:**
  - Every fetched chapter is atomically cached on disk (`filesDir/chapter_cache/`), so paused, interrupted, or Cloudflare-blocked jobs resume right where they left off without re-fetching completed chapters.
  - Runs as a `FOREGROUND_SERVICE_DATA_SYNC` foreground worker with live progress notifications and deep-link navigation back to the Queue tab.
- **Incremental Chapter Updates:**
  - Tap **Check updates** on any completed novel in the Queue to detect newly released chapters, then either **Update Full EPUB** (reusing cached chapters) or export **New Chapters Only** as a standalone EPUB 3.
- **Pure-Kotlin EPUB 3.0 Builder & Volume Splitting:**
  - Generates clean, standards-compliant **EPUB 3.0** archives (uncompressed `mimetype`, `content.opf`, `nav.xhtml`, EPUB 2 `toc.ncx` fallback, cover & title pages, strict Jsoup-sanitized XHTML 5 chapters, optional embedded cover & inline illustrations, and automatic multi-volume splitting with `belongs-to-collection` series metadata).
  - Automatically exports to `Downloads/NovelDL/` via `MediaStore` (Android 10+) and supports instant **Share Sheet**, **Open in Reader**, and **Save copy** via scoped `FileProvider` & SAF.
- **Import-Only LNReader JS Plugins (Zero Bundled Scrapers):**
  - No scrapers or novel sites are bundled in this repository or APK. Import any third-party LNReader-compatible `plugins.min.json` repository URL or local `.js` script at runtime inside a sandboxed **QuickJS** (`quickjs-kt`) + Jsoup-backed `cheerio`/`htmlparser2` runtime.
- **In-App Cloudflare `WebView` Recovery & Diagnostic Logs:**
  - Solve Cloudflare/anti-bot checks or site logins in the built-in `WebView` helper with automatic cookie sync into the shared `PersistentCookieJar`.
  - Inspect, filter, copy, save (`.log`), or share redacted diagnostic logs and uncaught crash traces directly from **Settings → App Logs** or the Queue top bar.

---

## Getting Started

1. Download the latest signed APK from [**GitHub Releases**](https://github.com/yeartwothousandfive/noveldl-android/releases) (or grab a debug build from the latest [**Android CI**](https://github.com/yeartwothousandfive/noveldl-android/actions/workflows/ci.yml) artifact).
2. Install on **Android 8.0+ (API 26+)** (`arm64-v8a` for modern 64-bit devices, `armeabi-v7a` for older 32-bit ARM devices).
3. Open the **Plugins** tab, add an LNReader-compatible `plugins.min.json` repository URL (or import a local `.js` plugin), and install the sources you use.
4. Browse, search across all installed sources, or **paste any novel URL** in the **Browse** tab to jump straight to chapter selection and EPUB 3 export.

---

## Phased Roadmap

- [x] **Phase 1:** Native Android scaffold, Material You dynamic color theme, 4-tab navigation shell, DataStore settings, and GitHub Actions CI
- [x] **Phase 2:** Import-only plugin repository manager (`plugins.min.json` & local `.js`) and sandboxed LNReader JS runtime (`quickjs-kt` + Jsoup-backed `cheerio`/`htmlparser2`)
- [x] **Phase 3:** Browse / search / paste-URL auto-match, novel preview & chapter range picker, and Cloudflare `WebView` challenge recovery
- [x] **Phase 4:** Resilient `WorkManager` foreground download queue with per-chapter caching and pure-Kotlin **EPUB 3** builder (`MediaStore` + `FileProvider` Share Sheet)
- [x] **Phase 5:** Multi-part parallel chapter downloads, incremental chapter updates, persistent App Logs viewer, and signed GitHub Release workflow

---

## Automated Builds & Signed Releases

- **Every push / PR to `main`** (`.github/workflows/ci.yml`): validates Gradle Wrapper, runs Android Lint + Debug Unit Tests, and uploads a Debug APK artifact.
- **Every semantic tag `v*.*.*`** (`.github/workflows/release.yml`): runs Release Unit Tests, builds R8-minified signed `arm64-v8a` & `armeabi-v7a` APKs, verifies signatures with `apksigner`, generates `SHA256SUMS.txt` + categorized release notes, and publishes to **GitHub Releases**.

### Configuring Release Signing Secrets

Set these four GitHub Repository Secrets (`Settings → Secrets and variables → Actions` or via `gh secret set`):

- `ANDROID_KEYSTORE_BASE64` — Base64-encoded PKCS12 keystore (`base64 -w 0 release.p12`)
- `ANDROID_KEYSTORE_PASSWORD` — Keystore password
- `ANDROID_KEY_ALIAS` — Key alias
- `ANDROID_KEY_PASSWORD` — Key password

---

## Building from Source

```bash
./gradlew lintDebug testDebugUnitTest assembleDebug
```

---

## Architecture

- `core/browse` — URL auto-matcher (`NovelUrlMatcher`), range expression parser (`ChapterRangeSelector`), and multi-source search (`PluginBrowseService`).
- `core/database` — Room SQLite database (`plugin_repositories`, `available_plugins`, `installed_plugins`, `download_jobs`, `download_chapters`) with non-destructive schema migrations.
- `core/download` — Multi-part partition planner (`DownloadPartPlanner`), live speed/part bus (`DownloadProgressTracker`), per-chapter disk cache (`ChapterCacheStorage`), incremental update checker (`IncrementalUpdateService`), queue manager (`DownloadQueueManager`), and foreground `NovelDownloadWorker`.
- `core/epub` — Pure-Kotlin EPUB 3.0 builder (`EpubBuilder`), strict XHTML 5 sanitizer (`EpubHtmlSanitizer`), multi-volume planner (`EpubVolumePlanner`), image fetcher/validator (`EpubImageFetcher`, `ImageFormatDetector`), and `MediaStore` + `FileProvider` exporter (`EpubExportManager`).
- `core/logging` — Persistent ring-buffer diagnostic logger with secret/cookie redaction, crash capture, and `.log` export (`AppLogger`).
- `core/network` — OkHttp client (`maxRequestsPerHost = 8`), `PersistentCookieJar`, `UserAgentProvider`, and `CloudflareDetector`.
- `core/plugin` — Import-only manifest parser, script storage, and sandboxed `quickjs-kt` LNReader runtime (`LnReaderJsRuntime`, `JsoupDomBridge`, `JsRuntimeFetchBridge`).
- `ui/*` — Jetpack Compose Material 3 screens (`browse`, `source`, `novel`, `queue`, `plugins`, `settings`, `logs`, `webview`, `navigation`).

---

## License

MIT — see [LICENSE](LICENSE).
