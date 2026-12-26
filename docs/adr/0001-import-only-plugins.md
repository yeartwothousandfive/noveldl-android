# ADR 0001: Import-Only Plugin Architecture

- **Status**: Accepted
- **Date**: 2026-12-27

## Context

NovelDL downloads web novels and packages them into EPUB 3 files. Bundling site-specific scrapers directly inside the APK creates ongoing maintenance breakage whenever target websites change markup, couples app releases to scraper fixes, and mixes core downloader logic with third-party site definitions.

## Decision

NovelDL ships **zero bundled scrapers**. All sources are added explicitly by the user via:

1. LNReader-compatible `plugins.min.json` repository manifests (`PluginRepositoryManager.addRepository`), where scripts are verified against the embedded ECDSA-P256 publisher key (`PluginSignatureVerifier`) before evaluation.
2. Explicit local `.js` plugin file imports (`PluginRepositoryManager.importLocalPlugin`), which act as a developer escape hatch and log a warning when skipping signature verification.

Backup/restore (`exportPlugins` / `importPlugins`) exports repository URLs and installed plugin metadata only — never raw script bodies — so restored plugins are cleanly re-fetched and verified from their repositories.

## Consequences

- **Positive**: App binary stays small, decoupled from website churn, and free of hardcoded third-party site references.
- **Positive**: Users can update broken sources independently of app releases.
- **Negative**: First-run setup requires adding at least one plugin repository before browsing or downloading.
- **Negative**: Evaluating external JS requires strict runtime sandboxing (see ADR 0002), signature verification, and SSRF protection.

## Alternatives Considered

- **Bundled Kotlin scrapers**: High maintenance overhead, requires full APK releases for every site selector fix.
- **Unsigned remote script execution**: Rejected due to remote code execution risk from compromised or spoofed manifests.

## References

- `app/src/main/java/com/noveldl/app/core/plugin/repository/PluginRepositoryManager.kt`
- `app/src/main/java/com/noveldl/app/core/plugin/security/PluginSignatureVerifier.kt`
