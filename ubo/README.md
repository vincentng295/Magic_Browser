# uBlock Origin core (static network filtering)

Magic Browser runs uBlock Origin's own filter engine (`src/js/static-net-filtering.js` and its parser, GPLv3) inside
QuickJS. Android WebView cannot run browser extensions, so the engine is called from `shouldInterceptRequest`
instead (see `AdBlock.kt`). Network filters are checked per request; cosmetic filters and scriptlets reach pages through a document-start script (`src/content.template.txt`) that asks the app (a JavascriptInterface) what applies to the site. Procedural cosmetic filters run with uBO's own task classes (`extract-procedural.mjs` lifts them from `contentscript-extra.js`). HTML/response-header filters and `$redirect` are not supported.

- `src/entry.js`: synchronous facade exposed as `globalThis.UBO` (compile lists, load them, match a request).
- `src/polyfill.js`: `TextEncoder`/`TextDecoder`/`URL`/`console` for QuickJS.
- `src/publicsuffix.js`: replaces uBO's file of the same name (top-level await does not bundle for QuickJS).
- `src/content.template.txt`: the page-side script; `src/logger.js`, `src/background.js`: stand-ins for uBO background-page modules.
- `extract-procedural.mjs`: lifts the `PSelector*` classes out of uBO's `contentscript-extra.js`.
- `gen-resources.mjs`: exports uBO's builtin scriptlets as data (`scriptlets.json`).
- `build.sh`: fetches uBlock at a pinned commit and writes `app/src/main/assets/ubo/ubo.js` and `psl.dat`.

uBlock Origin is by Raymond Hill and contributors, licensed GPLv3 (`LICENSE-uBlock-Origin.txt`).
