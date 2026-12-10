# uBlock Origin core (static network filtering)

Magic Browser runs uBlock Origin's own filter engine (`src/js/static-net-filtering.js` and its parser, GPLv3) inside
QuickJS. Android WebView cannot run browser extensions, so the engine is called from `shouldInterceptRequest`
instead (see `AdBlock.kt`). This is uBO's *network* filtering; cosmetic filters and scriptlets are not part of it yet.

- `src/entry.js`: synchronous facade exposed as `globalThis.UBO` (compile lists, load them, match a request).
- `src/polyfill.js`: `TextEncoder`/`TextDecoder`/`URL`/`console` for QuickJS.
- `src/publicsuffix.js`: replaces uBO's file of the same name (top-level await does not bundle for QuickJS).
- `build.sh`: fetches uBlock at a pinned commit and writes `app/src/main/assets/ubo/ubo.js` and `psl.dat`.

uBlock Origin is by Raymond Hill and contributors, licensed GPLv3 (`LICENSE-uBlock-Origin.txt`).
