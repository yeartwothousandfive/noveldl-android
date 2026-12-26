<div align="center">

# NovelDL

**Turn your favorite web novels into clean, offline-ready EPUB ebooks — right on your Android phone.**

Fast multi-part downloads · One-tap new chapter updates · Clean EPUB formatting · 100% free & ad-free

[![Download Latest Release](https://img.shields.io/github/v/release/yeartwothousandfive/noveldl-android?color=2DD4BF&label=Download%20APK&style=for-the-badge)](https://github.com/yeartwothousandfive/noveldl-android/releases/latest)
&nbsp;
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/yeartwothousandfive/noveldl-android/releases/latest)
&nbsp;
[![License: MIT](https://img.shields.io/badge/Free%20%26%20Open%20Source-MIT-25424B?style=for-the-badge)](LICENSE)

<sub>Inspired by <a href="https://github.com/lncrawl/lightnovel-crawler">lncrawler</a></sub>

</div>

<br />

<p align="center">
  <img src="docs/screenshots/hero-showcase.jpg" alt="NovelDL — Browse, Multi-Part Download Queue, and Novel Preview" width="100%" />
</p>

<br />

## See It in Action

<p align="center">
  <img src="docs/screenshots/screen-browse.jpg" alt="Browse & Paste Any Novel Link" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-detail.jpg" alt="Novel Details & Chapter Picker" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-queue.jpg" alt="Fast Multi-Part Download Queue & EPUB Export" width="23.5%" />
  &nbsp;
  <img src="docs/screenshots/screen-logs.jpg" alt="Built-In Troubleshooting Logs" width="23.5%" />
</p>

<p align="center">
  <sub><em>Search or Paste a Link &nbsp;·&nbsp; Pick Exact Chapters &nbsp;·&nbsp; Fast Multi-Part Queue &nbsp;·&nbsp; Easy Troubleshooting</em></sub>
</p>

---

## Why Readers Choose NovelDL

- **Download Whole Novels in Minutes:** Split downloads across up to **6 parallel lanes** so even 1,000+ chapter series finish fast — with smart automatic pacing so websites don't block you.
- **Never Start Over:** Every chapter is saved as soon as it downloads. If your Wi-Fi drops, you pause the job, or you close the app, NovelDL picks up right where you left off.
- **Keep Up With Ongoing Stories:** Tap **Check updates** on any finished book to see newly released chapters. Rebuild the full ebook in seconds (reusing chapters you already downloaded) or export **just the new chapters** as a separate EPUB.
- **Clean, Reader-Ready EPUB Ebooks:** Generates polished `.epub` books with cover art, a working table of contents, clean typography, and optional illustrations. Reading a massive saga? Automatically split long novels into neat volumes so your e-reader stays snappy.
- **Paste Any Link or Search Everything:** Found a story in your browser? Just paste its link into the **Browse** tab and NovelDL jumps straight to the novel — or search across all your installed sources at once.
- **Pick Exactly the Chapters You Want:** Grab the entire novel, pick a custom range (like `1-100`), or download only the latest arc.
- **Built-In Human Verification Helper:** If a site asks you to complete a quick human-verification check or sign in, you can solve it right inside NovelDL and your download continues seamlessly.
- **Made for Android, With Zero Clutter:** Clean Material You design with light & dark themes, background downloads with live notification progress, no ads, no accounts, and no tracking.

---

## Get Started in 2 Minutes

1. **Download the app** from [**GitHub Releases**](https://github.com/yeartwothousandfive/noveldl-android/releases/latest) and install the APK on your Android phone (Android 8.0 or newer).
   - *Not sure which file to download?* Pick the **`arm64-v8a`** APK — it works on almost all modern Android phones. Use **`armeabi-v7a`** only for older 32-bit devices.
2. **Add a plugin repository** so NovelDL knows where to find novels — follow the quick steps in [**Adding Plugins**](#adding-plugins) right below.
3. **Find a novel:** Open the **Browse** tab, search across your installed sources, or simply **paste a novel's web link**.
4. **Download & Read:** Choose your chapters, tap download, and open your finished `.epub` right from the **Queue** tab (or anytime from your phone's `Downloads/NovelDL/` folder) in your favorite e-reader app.

---

## Adding Plugins

NovelDL comes empty out of the box — you choose which sources and languages to add. It supports **LNReader-compatible plugin repositories**, giving you instant access to hundreds of community-maintained sources.

### Recommended Starter Link

Copy and paste this link to get started right away with hundreds of sources across 17+ languages:

```text
https://raw.githubusercontent.com/lnreader/lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json
```

### How to Add Plugins in NovelDL

1. **Copy** the link above (or any repository link from the table below).
2. Open NovelDL and tap the **Plugins** tab at the bottom.
3. Tap **+ Add Repo** (bottom-right) or **Add Repository**.
4. Paste the link into **Repository JSON URL** *(you can leave **Display Name** blank — NovelDL names it for you)* and tap **Add**.
5. Tap the **Catalog** tab at the top, search by name or filter by language, and tap **Install** on the sources you want.
6. **Updating later:** Tap the **Refresh** button in the top-right corner, then tap **Update All** in the **Installed** tab whenever source updates appear.

> **Have a `.js` plugin file on your phone?** Tap the **file icon** in the top-right of the **Plugins** screen to import a standalone LNReader-compatible `.js` plugin directly from your device.

### Community Plugin Repositories

You can add more than one repository if you want extra sources or specific languages:

| Repository | Languages / Focus | Link to Paste in NovelDL |
| :--- | :--- | :--- |
| [**`lnreader/lnreader-plugins`**](https://github.com/lnreader/lnreader-plugins) *(Recommended)* | Multi-language (17+ languages: English, Indonesian, Spanish, French, Portuguese, Russian, Chinese, Japanese, Korean, Vietnamese, and more) | `https://raw.githubusercontent.com/lnreader/lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json` |
| [**`notnotRei/lnreader-plugins`**](https://github.com/notnotRei/lnreader-plugins) | English, Chinese, Japanese, Multi | `https://raw.githubusercontent.com/notnotRei/lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json` |
| [**`rickyond/plugnovindo`**](https://github.com/rickyond/plugnovindo) | Bahasa Indonesia | `https://raw.githubusercontent.com/rickyond/plugnovindo/plugins/v3.0.0/.dist/plugins.min.json` |
| [**`BananaCounty/lnr-plugins`**](https://github.com/BananaCounty/lnr-plugins) | English | `https://raw.githubusercontent.com/BananaCounty/lnr-plugins/main/plugins.min.json` |
| [**`thetricyrtis/personal-lnreader-plugins`**](https://github.com/thetricyrtis/personal-lnreader-plugins) | Türkçe | `https://raw.githubusercontent.com/thetricyrtis/personal-lnreader-plugins/plugins/v3.0.0/.dist/plugins.min.json` |

> **Note:** Plugin repositories are maintained independently by community authors and are not affiliated with NovelDL. Only add repositories you trust. Want to explore more? You can search GitHub for [`lnreader-plugins`](https://github.com/search?q=lnreader-plugins&type=repositories) or `"plugins.min.json"`.

### How to Get the Link to Paste from Any GitHub Plugin Repo

Found another LNReader plugin repository on GitHub and not sure which link to paste? Here is how to grab the right one:

1. **Check the repo's main page first:** Most plugin repos list their ready-to-copy `plugins.min.json` link right in their description/README.
2. **Or grab the Raw link yourself:**
   - Open the repository on GitHub in your browser.
   - Tap the **branch dropdown** (near the top-left of the file list) and switch to the published plugins branch — usually **`plugins/v3.0.0`** (some repos use `main`, `repo`, or `dist`).
   - Open **`.dist/plugins.min.json`** (or **`plugins.min.json`** in the main folder).
   - Tap the **Raw** button at the top-right of the file, then copy the link from your browser's address bar. It usually looks like this:
     ```text
     https://raw.githubusercontent.com/<owner>/<repo>/plugins/v3.0.0/.dist/plugins.min.json
     ```
3. **Good to know:** Even if you copy the normal GitHub page link (`https://github.com/<owner>/<repo>/blob/.../plugins.min.json`) instead of tapping **Raw**, NovelDL automatically converts it for you when you tap **Add**. *(Just make sure the link ends in `.json`, not the repo's homepage.)*

### Writing Plugins

Building or adapting an LNReader-compatible source plugin for NovelDL? See the full runtime contract — exposed globals, `require(...)` modules, `PluginMetadata`, `NovelStatus`, `FilterTypes`, `@libs/fetch`, and error handling — in [**`docs/plugin-api.md`**](docs/plugin-api.md).

---

## Frequently Asked Questions

<details>
<summary><strong>Where are my downloaded EPUB ebooks saved?</strong></summary>

Finished ebooks are automatically saved to your phone's **`Downloads/NovelDL/`** folder. You can also tap **Open**, **Share**, or **Save copy** directly on any completed download in the **Queue** tab.

</details>

<details>
<summary><strong>Which APK file should I download from Releases?</strong></summary>

Download **`arm64-v8a`** — it works on virtually every Android phone made in the last 8+ years. Only use **`armeabi-v7a`** if you have an older 32-bit Android device.

</details>

<details>
<summary><strong>A download paused for a human-verification check — what should I do?</strong></summary>

Tap the verification prompt in NovelDL to open the site in the built-in browser window, complete the quick check (or log in if required), and close it. Your download will pick right back up without losing any chapters.

</details>

<details>
<summary><strong>My novel has thousands of chapters — can I split it into smaller books?</strong></summary>

Yes! Open **Settings** and enable automatic volume splitting to divide long novels into smaller, easy-to-load EPUB volumes with proper series numbering.

</details>

<details>
<summary><strong>Something isn't working — how do I troubleshoot or report an issue?</strong></summary>

Open **Settings → App Logs** (or tap the logs icon in the Queue top bar) to view, copy, or export diagnostic logs — sensitive data like cookies is automatically redacted before sharing.

</details>

---

<details>
<summary><strong>For Developers: Building from Source, CI/CD & Architecture</strong></summary>

<br />

NovelDL is built with **Kotlin 2.1**, **Jetpack Compose (Material 3)**, **Hilt**, **Room**, **WorkManager**, **OkHttp**, **Jsoup**, and **QuickJS (`quickjs-kt`)**.

### Build & Test Locally

```bash
./gradlew lintDebug testDebugUnitTest assembleDebug
```

### Automated Builds & Signed Releases

- **CI (`.github/workflows/ci.yml`):** On every push/PR to `main`, validates Gradle Wrapper, runs Android Lint + Debug Unit Tests, and uploads a Debug APK artifact.
- **Releases (`.github/workflows/release.yml`):** On every semantic tag `v*.*.*`, runs Release Unit Tests, builds R8-minified signed `arm64-v8a` & `armeabi-v7a` APKs, verifies signatures with `apksigner`, generates `SHA256SUMS.txt`, and publishes to GitHub Releases.
  - Required repository secrets: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

### Module Layout

- `core/browse` — URL auto-matcher (`NovelUrlMatcher`), chapter range parser (`ChapterRangeSelector`), and multi-source search (`PluginBrowseService`).
- `core/database` — Room SQLite schema (`plugin_repositories`, `available_plugins`, `installed_plugins`, `download_jobs`, `download_chapters`).
- `core/download` — Multi-part partition planner (`DownloadPartPlanner`), live speed/part bus (`DownloadProgressTracker`), per-chapter disk cache (`ChapterCacheStorage`), incremental updater (`IncrementalUpdateService`), queue manager (`DownloadQueueManager`), and foreground `NovelDownloadWorker`.
- `core/epub` — Pure-Kotlin EPUB 3.0 builder (`EpubBuilder`), XHTML 5 sanitizer (`EpubHtmlSanitizer`), multi-volume planner (`EpubVolumePlanner`), image validator (`EpubImageFetcher`, `ImageFormatDetector`), and `MediaStore` + `FileProvider` exporter (`EpubExportManager`).
- `core/logging` — Persistent ring-buffer diagnostic logger with redaction and crash capture (`AppLogger`).
- `core/network` — OkHttp client, `PersistentCookieJar`, `UserAgentProvider`, and `CloudflareDetector`.
- `core/plugin` — Import-only manifest parser, script storage, and sandboxed `quickjs-kt` LNReader runtime (`LnReaderJsRuntime`, `JsoupDomBridge`, `JsRuntimeFetchBridge`).
- `ui/*` — Jetpack Compose Material 3 screens (`browse`, `source`, `novel`, `queue`, `plugins`, `settings`, `logs`, `webview`, `navigation`).

### Architecture Decisions

Design rationale for key architectural choices (import-only plugins, sandboxed QuickJS runtime, parallel lane cap, storage split, and plugin metadata contract) is documented in [**`docs/adr/`**](docs/adr/).

</details>

---

## Acknowledgements

- Inspired by [**lncrawler (`lightnovel-crawler`)**](https://github.com/lncrawl/lightnovel-crawler) — bringing the convenience of web-novel-to-EPUB downloading to a native Android app.
- Built to work with community [**LNReader-compatible plugins**](https://github.com/lnreader/lnreader-plugins).

---

## License

MIT — see [LICENSE](LICENSE).
