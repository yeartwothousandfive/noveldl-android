# NovelDL

A 100% native Android web-novel-to-EPUB downloader built with **Kotlin**, **Jetpack Compose**, and **Material 3 (Material You)**.

- **Downloader-only focus:** Fetch web novels and package clean **EPUB 3** files to `Downloads/NovelDL/` or share straight to your favorite EPUB reader.
- **Import-only plugins:** Zero scrapers are bundled in this repository or APK. Users import third-party LNReader-compatible JS plugin repositories (`plugins.min.json`) or local `.js` scripts at runtime.
- **No backend server required:** Runs entirely on-device using your phone's connection, a sandboxed QuickJS engine, and an in-app Android `WebView` Cloudflare cookie helper.

## Phased Roadmap

- [x] **Phase 1:** Native Android scaffold, Material You dynamic color theme, 4-tab navigation shell, DataStore settings, and GitHub Actions CI
- [ ] **Phase 2:** Import-only plugin repository manager (`plugins.min.json` & local `.js`) and sandboxed LNReader JS runtime (`quickjs-kt` + Jsoup-backed `cheerio`/`htmlparser2`)
- [ ] **Phase 3:** Browse / search / paste-URL auto-match, novel preview & chapter range picker, and Cloudflare `WebView` challenge recovery
- [ ] **Phase 4:** Resilient `WorkManager` foreground download queue with per-chapter caching and pure-Kotlin **EPUB 3** builder (`MediaStore` + `FileProvider` Share Sheet)
- [ ] **Phase 5:** Incremental chapter updates, release workflow, and polish

## Building

```bash
./gradlew lintDebug testDebugUnitTest assembleDebug
```
