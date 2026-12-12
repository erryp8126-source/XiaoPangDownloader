YunX (云析), copyright CYQawa and contributors. Source: https://github.com/CYQawa/YunX at cc9afe24c9409b239c361263b976f7aad77d1d9e. Licensed under AGPL-3.0-or-later. Embedded Android library with host launch and network integration. See LICENSE.

## Douyin multi-image SSR extraction and fallback hardening

- 2026-12-07 (1.9.1.29). Updated `DouyinParser` and `HeadlessWebView` to fix partial and cross-post DOM image extraction on Douyin notes: added Pace RSC `self.__pace_f` SSR detail parsing alongside legacy `#RENDER_DATA`, routed `/slides/` and `is_slides=1` Live Photo links to `/note/<id>` (`DouyinImagePicker.webPathType`) so Pace RSC SSR extracts all images and `motionUrl`s reliably, required SSR media or XHR hook readiness before completion while delaying DOM fallback readiness to a 15-second minimum window (`DOM_FALLBACK_MIN_WAIT_MS`), scoped DOM fallback scanning to the active work's player container excluding comments, related recommendations, and adjacent/author cards, moved image source selection and mismatch logging (`douyin_webview_source_mismatch`) to pure Kotlin `DouyinImagePicker.pickImages(...)`, attached a five-locale non-fatal `em_douyin_partial_images` notice whenever DOM fallback is used, and added unit + sanitized HTML fixture tests (`DouyinImagePickerTest`).

## Video parse result page layout and download state refinement

- 2026-12-06 (1.9.1.28). Merged `VideoResultSection` header (`VideoResultHeader` + `VideoBodyTextBlock`) so platform icon, author, and two-line title render once with a header copy-caption icon button, hiding duplicate or truncated-prefix body text and collapsing distinct captions to three expandable lines. Added single-image large card layout without `1/1` or batch bar, multi-image top-bar `Select` button, per-item queued `✓` deduplication state (`VideoResultLogic`), `Added N items · View` jump-to-downloads bar, side-by-side `Video · Download` and `Audio only` actions, Motion Photo (`motionUrl`) badges/labels, five-locale `sh_*` strings, and JVM unit tests.

## Traditional Chinese resource parity

- 2026-12-04 (1.9.1.23). Added the three missing Traditional Chinese embedding strings and a test that checks the Studio string keys and format arguments against the default locale.

## Embedded network terminology

- 2026-12-04 (1.9.1.22). Updated the existing direct-connection notice in all five YunX locales to show the current proxy settings path in Studio. Standardized the two Traditional Chinese account backup descriptions on video platforms.

## Embedded download failure presentation

- 2026-12-06 (1.9.1.26). When a Studio settings or account section is opened inside an already-running multi-tab YunX session via `singleTop`, closing that section returns to the previous YunX tab instead of finishing the Activity; launching a section directly from the Studio host still finishes back to Studio.
- 2026-12-04 (1.9.1.21). Exposed the existing error message in the same-UID task list and added optional host presentation for download cards and failure notifications. Added a Resolve tab intent for expired links. Full-response errors retain the HTTP status for HTML error bodies and the original I/O cause when a transfer fails. Kept the retry and direct network routing behavior.

## VideoLinkParser changes in Studio

- 2026-12-03 (1.9.1.9). Studio reused YunX's platform rules for homepage routing. URL extraction accepted case-insensitive HTTP schemes and stopped at common share-message punctuation. Platform matches were constrained to the URL host so embedded platform names in unrelated paths or query parameters would not misroute traffic.
- 2026-12-03 (1.9.1.11). Host validation now uses the parsed URI host, excluding user information and port during platform matching. The address handed to the parser retains those components. YunX JVM tests cover host boundaries, ports, user information, mixed case and subdomains.
- 2026-12-04 (1.9.1.17). Extracted pure-Kotlin platform video rules, `yunx://resolve` deep-link unwrapping, `magnet:` detection, and supported cloud host checks into shared module `:link-parser`; `VideoLinkParser`, `DeepLinks`, and `MagnetLink` delegate to `:link-parser` with all existing behavior and JVM tests preserved. Added `SideEffect` in `Theme.kt` (`ComposeEmptyActivityTheme`) to sync `isAppearanceLightStatusBars` / `isAppearanceLightNavigationBars` with `!isDark` under explicit dark mode.
- 2026-12-04 (1.9.1.18). `ShareLinkParser` now anchors cloud provider recognition to the parsed URI host (with `/api/srr` restricted to the 123 domain family and `sk=` matched at any query-parameter position); `ThemeController.applyAppearanceRefresh` retains the current appearance when a transient IPC read fails; `DeepLinkRules`/`MagnetLink`/`DownloadScreen` reject empty `magnet:?` inputs so they cannot be submitted as direct URLs.
