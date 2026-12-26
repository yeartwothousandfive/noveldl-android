# NovelDL Plugin Runtime JS API Reference

NovelDL executes LNReader-compatible JavaScript plugins inside a sandboxed QuickJS runtime (`LnReaderJsRuntime`, bootstrapped by `app/src/main/res/raw/lnreader_bootstrap.js`). This document is the authoritative contract for plugin authors.

## 1. Plugin Export Contract

A plugin script runs as a CommonJS module with `require`, `module`, and `exports` injected by `__loadPlugin`. The runtime loads the exported plugin instance from:

```js
module.exports.default || exports.default || module.exports
```

### Required Properties (`PluginMetadata`)

When `LnReaderJsRuntime.inspectPlugin` evaluates a plugin, `__loadPlugin` reads these properties into `PluginMetadata`:

| Property | Type | Required | Notes |
| --- | --- | --- | --- |
| `id` | `string` | Yes | Unique plugin identifier (matches manifest `id`). |
| `name` | `string` | Yes | Human-readable source name. |
| `site` | `string` | Yes | Base HTTP(S) URL of the source (trailing slash determines relative `novelPath` normalization). |
| `version` | `string` | Recommended | SemVer string (defaults to `"0.0.0"`). |
| `icon` | `string` | Optional | Relative or absolute icon path/URL. |
| `filters` | `object` | Optional | Presence with at least one key sets `hasFilters = true`. |
| `parsePage` | `function` | Optional | Presence as a function sets `hasParsePage = true`. |

### Plugin Methods

| Method | Signature | Return Value |
| --- | --- | --- |
| `popularNovels` | `async popularNovels(pageNo, { showLatestNovels, filters })` | `NovelItem[]` or `{ novels: NovelItem[], hasMorePages?: boolean, totalPages?: number }` |
| `searchNovels` | `async searchNovels(searchTerm, pageNo)` | `NovelItem[]` or `{ novels: NovelItem[], hasMorePages?: boolean, totalPages?: number }` |
| `parseNovel` | `async parseNovel(novelPath)` | `SourceNovel` (`name`, `path`, `cover?`, `author?`, `artist?`, `summary?`, `genres?`, `status?`, `totalPages?`, `chapters: ChapterItem[]`) |
| `parsePage` | `async parsePage(novelPath, page)` | `{ chapters: ChapterItem[] }` (optional; used when `totalPages > 1`) |
| `parseChapter` | `async parseChapter(chapterPath)` | `string` (HTML content for the chapter) |
| `resolveUrl` | `resolveUrl(path, isNovel)` | `string` (optional; falls back to `NovelUrlMatcher.resolveHttpUrl`) |

#### Explicit Pagination Signal

Catalog methods (`popularNovels`, `searchNovels`) may return either a plain `NovelItem[]` array or an envelope object containing `hasMorePages` / `totalPages`. When `hasMorePages` or `totalPages` is returned explicitly, NovelDL uses it directly instead of falling back to empty-page or duplicate-item heuristics.

#### Data Shapes

```ts
interface NovelItem {
  name: string;
  path: string;
  cover?: string;
}

interface ChapterItem {
  name: string;
  path: string;
  releaseTime?: string;
  chapterNumber?: number;
  page?: string;
}
```

## 2. Exposed Globals

The bootstrap script (`lnreader_bootstrap.js`) provides the following globals inside QuickJS:

- `fetch(url, init)` — alias for `@libs/fetch`'s `fetchApi(url, init)`.
- `Headers`, `FormData`, `URLSearchParams`, `URL` — Web Fetch/URL helper shims.
- `atob(str)`, `btoa(str)` — Latin1 Base64 decode/encode helpers.
- `console` (`log`, `info`, `warn`, `error`, `debug`) — safe no-op stubs.
- `setTimeout`, `clearTimeout` — minimal timer shims.

## 3. Built-In Modules (`require(...)`)

Only modules registered in the bootstrap registry are available via `require(name)`. Unknown module names throw `Error('Unsupported plugin module: ...')`.

| Module | Exports | Notes |
| --- | --- | --- |
| `cheerio` | `{ load, default: { load } }` | Jsoup-backed DOM bridge (`JsoupDomBridge`). |
| `htmlparser2` | `{ Parser }` | Streaming HTML tokenizer/parser shim. |
| `@libs/fetch` | `{ fetchApi, fetchText, fetchProto }` | OkHttp-backed HTTP bridge (`fetchProto` throws unsupported). |
| `@libs/novelStatus` | `{ NovelStatus }` | Standardized status constants (see below). |
| `@libs/filterInputs` | `{ FilterTypes }` | Filter control type constants (see below). |
| `@libs/pluginError` | `{ PluginError, createPluginError, httpError, checkResponse, isChallengeHtml, assertNoChallenge, isPluginError }` | Structured error helpers and Cloudflare detection. |
| `@libs/isAbsoluteUrl` | `{ isUrlAbsolute }` | Checks for absolute `http(s)://` URLs. |
| `@libs/defaultCover` | `{ defaultCover }` | Empty string default cover constant. |
| `@libs/storage` | `{ storage, localStorage, sessionStorage }` | Per-plugin isolated KV storage (`PluginKeyValueStore`). |
| `urlencode` | `{ encode, decode }` | Percent-encoding helpers. |
| `dayjs` | `dayjs` | Lightweight date parsing/formatting shim. |

### `NovelStatus` (`@libs/novelStatus`)

| Key | Value |
| --- | --- |
| `Unknown` | `'Unknown'` |
| `Ongoing` | `'Ongoing'` |
| `Completed` | `'Completed'` |
| `Licensed` | `'Licensed'` |
| `PublishingFinished` | `'Publishing Finished'` |
| `Cancelled` | `'Cancelled'` |
| `OnHiatus` | `'On Hiatus'` |
| `Inactive` | `'Inactive'` |

### `FilterTypes` (`@libs/filterInputs`)

| Key | Value |
| --- | --- |
| `TextInput` | `'Text'` |
| `Picker` | `'Picker'` |
| `CheckboxGroup` | `'Checkbox'` |
| `Switch` | `'Switch'` |
| `ExcludableCheckboxGroup` | `'XCheckbox'` |
| `MultiText` | `'MultiText'` |

### `@libs/fetch` Request & Response Format

`fetchApi(url, init)` delegates to `JsRuntimeFetchBridge` backed by OkHttp:

- **Schemes**: Only `http://` and `https://` URLs are allowed.
- **SSRF Protection**: Requests to `localhost`, `*.localhost`, `*.local`, `*.internal`, loopback (`127.0.0.0/8`, `::1`), RFC 1918 private ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), link-local (`169.254.0.0/16`, `fe80::/10`), CGNAT (`100.64.0.0/10`), multicast, and IPv4-mapped private IPv6 addresses are blocked before network I/O (including redirects).
- **Headers**: Default `User-Agent`, `Accept`, and `Accept-Language` headers are supplied automatically; plugin-provided headers override defaults case-insensitively.
- **Caching**: OkHttp honors origin `Cache-Control` headers via a 50 MB disk cache. Pass `Cache-Control: no-cache` on requests that must bypass cache.
- **Cookies**: Cookies are managed by `PersistentCookieJar` (encrypted at rest, partitioned by registrable domain) and shared with first-party WebView verification sessions.
- **Response object**: `{ ok, status, statusText, url, headers, text(), json() }`. `fetchText(url, init)` returns the decoded response text directly.

## 4. Error Handling & Cloudflare Challenges

Throw errors via `@libs/pluginError` (`createPluginError`, `httpError`, `checkResponse`, `assertNoChallenge`):

- HTTP `403` / `503` or `PluginError.Cloudflare` / `PluginError.Captcha` surface as a Cloudflare challenge signal, prompting the user to complete verification in the in-app WebView.
- HTTP `429` (`PluginError.RateLimited`) triggers adaptive multi-lane cooldown in the download worker.
- All thrown errors are captured as `PluginRuntimeException` internally (carrying `code`, `httpStatus`, `url`, and `jsStack`) and converted to `AppError` at service boundaries. Plugin JS stacks are automatically redacted from exported diagnostic logs.

## 5. Sandbox Limits & Signatures

- QuickJS sessions enforce a per-VM memory cap (`MEMORY_LIMIT_BYTES`) and stack limit (`MAX_STACK_SIZE_BYTES`), with per-operation timeouts.
- Repository-installed plugins must carry a valid ECDSA-P256 publisher `signature` in `plugins.min.json` verified by `PluginSignatureVerifier` prior to script evaluation. Local `.js` imports explicitly skip signature verification with a warning log.

## 6. Minimal Example Plugin (Fictional Source)

```js
const { load: parseHTML } = require('cheerio');
const { fetchText } = require('@libs/fetch');
const { NovelStatus } = require('@libs/novelStatus');

class ChronicleExamplePlugin {
  constructor() {
    this.id = 'chronicle-example';
    this.name = 'Chronicle Example';
    this.site = 'https://chronicle.example.com/';
    this.version = '1.0.0';
  }

  async popularNovels(pageNo) {
    const html = await fetchText(`${this.site}library?page=${pageNo}`);
    const $ = parseHTML(html);
    const novels = [];
    $('.novel-card').each((_, el) => {
      novels.push({
        name: $(el).find('.title').text().trim(),
        path: $(el).find('a').attr('href') || '',
        cover: $(el).find('img').attr('src') || '',
      });
    });
    return {
      novels,
      hasMorePages: $('.pagination .next').length > 0,
    };
  }

  async searchNovels(searchTerm, pageNo) {
    const html = await fetchText(
      `${this.site}search?q=${encodeURIComponent(searchTerm)}&page=${pageNo}`,
    );
    const $ = parseHTML(html);
    const novels = [];
    $('.novel-card').each((_, el) => {
      novels.push({
        name: $(el).find('.title').text().trim(),
        path: $(el).find('a').attr('href') || '',
        cover: $(el).find('img').attr('src') || '',
      });
    });
    return novels;
  }

  async parseNovel(novelPath) {
    const html = await fetchText(this.site + novelPath.replace(/^\//, ''));
    const $ = parseHTML(html);
    const chapters = [];
    $('.chapter-list a').each((idx, el) => {
      chapters.push({
        name: $(el).text().trim(),
        path: $(el).attr('href') || '',
        chapterNumber: idx + 1,
      });
    });
    return {
      name: $('h1.book-title').text().trim(),
      path: novelPath,
      author: $('.book-author').text().trim(),
      summary: $('.book-summary').text().trim(),
      status: NovelStatus.Ongoing,
      chapters,
    };
  }

  async parseChapter(chapterPath) {
    const html = await fetchText(this.site + chapterPath.replace(/^\//, ''));
    const $ = parseHTML(html);
    return $('.chapter-content').html() || '';
  }
}

exports.default = new ChronicleExamplePlugin();
```
