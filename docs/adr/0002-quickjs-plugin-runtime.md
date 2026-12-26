# ADR 0002: Sandboxed QuickJS Plugin Runtime Behind `JsRuntimeHost`

- **Status**: Accepted
- **Date**: 2026-12-27

## Context

Supporting community LNReader-compatible JavaScript plugins on Android requires executing untrusted JavaScript asynchronously alongside DOM parsing (`cheerio` / `htmlparser2`) and HTTP networking (`@libs/fetch`) without exposing Android WebView internals or arbitrary JVM reflection.

## Decision

Run plugins inside `quickjs-kt` (`io.github.dokar3:quickjs-kt`), isolated behind our own thin `JsRuntimeHost` / `QuickJsHost` interface and `JsRuntimeHostFactory`:

- Pin `quickjs-kt = 1.0.0-alpha13` strictly via Gradle `resolutionStrategy` in `app/build.gradle.kts` (substituting `quickjs-kt-jvm` for JVM unit tests).
- Load the JS bootstrap shim from `app/src/main/res/raw/lnreader_bootstrap.js` (`LnReaderJsBootstrap`) instead of embedding a large Kotlin string literal.
- Bridge DOM parsing to native Jsoup (`JsoupDomBridge`) and HTTP requests to OkHttp (`JsRuntimeFetchBridge`) with SSRF private/reserved IP blocking.
- Reuse warm plugin sessions via an LRU cache (`LnReaderJsRuntime.withCachedSession`) invalidated on install/update/uninstall.

## Consequences

- **Positive**: Upgrading `quickjs-kt` to 1.0 stable or swapping JS engines only touches `QuickJsHost.kt`.
- **Positive**: Strict memory and stack limits prevent runaway plugin scripts from crashing the app.
- **Positive**: Pure-JVM unit tests can execute real JS plugins with `quickjs-kt-jvm` or fake hosts without an emulator.
- **Negative**: `quickjs-kt` is currently an alpha release; pinning prevents silent breakage but requires an explicit ADR before upgrading.

## Alternatives Considered

- **Android WebView `evaluateJavascript`**: Requires main-thread interaction, leaks browser environment APIs, and cannot run cleanly in JVM unit tests or headless WorkManager workers.
- **Rhino / Nashorn**: Heavyweight, limited ES2020+ async/await compatibility, and larger APK footprint.

## References

- `app/src/main/java/com/noveldl/app/core/plugin/runtime/JsRuntimeHost.kt`
- `app/src/main/java/com/noveldl/app/core/plugin/runtime/QuickJsHost.kt`
- `app/src/main/java/com/noveldl/app/core/plugin/runtime/LnReaderJsRuntime.kt`
- `app/src/main/java/com/noveldl/app/core/plugin/runtime/JsRuntimeFetchBridge.kt`
