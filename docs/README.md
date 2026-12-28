# Magic Browser (Android)

🌐 **English** | [Tiếng Việt](README_vi.md)

## Build
1. Install Go >= 1.26, the Android SDK/NDK, then run `go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init`.
2. `cd engine && gomobile bind -target=android -androidapi 24 -o ../app/libs/engine.aar .`
   (first, inside `engine/`, run: `go get -tool golang.org/x/mobile/cmd/gobind && go get golang.org/x/mobile/bind && go mod tidy`)
3. Open the `app` folder in Android Studio (create a Kotlin project, copy `src/` + `build.gradle.kts`) and run it.
4. There is no need to install a CA on Android: the app trusts the local CA inside the WebView by itself (see `MainActivity.onReceivedSslError`).

## gomobile API naming
Go `Start/Stop/CACertPEM/Probe` -> Kotlin `Engine.start / stop / caCertPEM / probe`.
`Start(dir, workerHost, forcedIP, port, mode, secret)` takes the mode (`0` = Compat, `1` = Blind) and the optional Blind-mode secret.
If the names differ, inspect `engine.aar` (`classes.jar`) and adjust accordingly.

## Two modes (Settings → Connection)

| | **Compat** | **Blind** |
|---|---|---|
| How it works | The app decrypts HTTPS locally (local CA) and sends each request to the Worker, which fetches the page | The browser's TLS session runs end-to-end with the destination site; the Worker is a raw TCP relay (WebSocket ↔ TCP) |
| What the Worker owner sees | **Everything**: URLs, content, cookies, passwords | Only the destination `host:port`, timing and traffic volume. Plain `http://` sites are visible in clear |
| Google sign-in & picky sites | Works better (WebView/proxy headers are scrubbed) | May be blocked (headers can't be modified inside TLS) |
| Sites behind Cloudflare | Work | Work: the Worker cannot open a socket to them, so they fall back to Compat and the **Worker sees their content** (padlock shows `!`) |
| Local CA | Used (trusted inside the app only) | Only for the Compat fallback |

Both modes reach the Worker over TLS 1.3 + ECH with a pinned IP, and both fail closed if ECH is unavailable.
Use **Blind** when you don't fully trust the Worker (including one run by someone else); use **Compat** only with your own Worker.

## ⚠️ Security warning (Compat mode): don't use someone else's Worker
The engine runs a local MITM proxy (self-signed CA, HTTPS is decrypted inside the app) and then sends **every request in plaintext** to the Worker
(`https://<worker>/<target url>`). As a result, **the Worker's owner can see and modify everything you do in the browser**:
- every URL, page content, form, **cookie, session token and password** (including when you sign in to Google, your bank or social networks);
- they can inject scripts into pages, alter content, or steal your login sessions;
- they can change the Worker code at any time without you knowing.

ECH only hides the Worker's name from your **network provider**; it hides nothing from the **Worker's owner**.

**Recommendation:** deploy your own Worker (see below) and change "Worker hostname" in Settings. The default value in
`Store.kt` (`workerHost`) points to someone else's Worker and is only meant for a quick try-out: switch to your own Worker before signing in to any
account. If you absolutely must use someone else's Worker, don't log in or enter sensitive information. Conversely, if you share
your own Worker with others, they are putting all of their browsing data in your hands.

## Set up from inside the app

The first launch offers **Set up my own server** or **Direct** (no server, the default until you set one up). Later: Settings → Connection → **Set up / manage Cloudflare Worker**.

1. Sign in with a Cloudflare API token ("Edit Cloudflare Workers" template; the app shows screenshots). It is encrypted with the Android Keystore, only sent to `api.cloudflare.com`, and each user profile signs in and out on its own.
2. Choose a Worker name and Compat or Blind, then **Deploy**. The app uploads [`worker/worker.js`](../worker/worker.js) with a random `SECRET` that protects both modes. Deploying again over the Worker in use keeps its secret; to use it on another device, copy the hostname and secret there.

In Blind mode, TLS sites behind Cloudflare go through a **PROXYIP** (public defaults, your own, or `off`). It is run by a third party: it sees the site name and traffic volume, not the HTTPS content.

## Deploy your own Worker
You need a Cloudflare account (the free plan is enough; limit of ~100,000 requests/day).

**Quick deploy (one click):**

[![Deploy to Cloudflare Workers](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/vincentng295/Magic_Browser/tree/main/worker)

Sign in to Cloudflare, confirm, and the Worker is created from [`worker/`](../worker) (`wrangler.jsonc` + `worker.js`). Then skip to step 3 below to get your hostname.

**Or deploy manually:**

1. Cloudflare Dashboard → **Workers & Pages** → **Create** → **Create Worker**, pick a name (e.g. `my-proxy`) → **Deploy**.
2. Click **Edit code**, delete the sample code, paste the entire contents of [`worker/worker.js`](../worker/worker.js) → **Deploy**.
   One Worker serves both modes. Compat: supports WebSocket, preserves redirects/cookies (required for sign-in to work) and strips headers that reveal the WebView/proxy.
   Blind: a TCP relay on `/_t`. Optionally set `SECRET` at the top of `worker.js` and enter the same value in the app (**Worker secret**), so only you can use the relay.
3. Your hostname looks like `my-proxy.<account-name>.workers.dev` (see the Worker page → Settings → Domains & Routes).
   A custom domain also works: add a Custom Domain to the Worker and enable **Encrypted Client Hello** under SSL/TLS → Edge Certificates.
4. Check that ECH is available: `dig HTTPS my-proxy.<name>.workers.dev` must contain an `ech=...` parameter
   (or run a type-65 DoH query against `dns.cloudflare.com`). Without ECH the app shows ⚠ and blocks the connection (fail-closed).
5. Get a Cloudflare IP: `dig +short my-proxy.<name>.workers.dev` (e.g. `172.67.x.x` or `104.21.x.x`).
   This IP is used for **both** the connection to the Worker and the ECH DoH query (`dns.cloudflare.com`), so it must be a Cloudflare IP.
6. In the app: **Settings** → fill in **Worker hostname** and **Outbound domain** → **Save**. A padlock icon in the address bar means ECH is active.
7. Test it: open `https://httpbin.org/headers` and check that neither `X-Requested-With` nor `X-Forwarded-For` appears anymore.

Notes when self-hosting:
- Your Worker URL is an **open proxy**: anyone who knows the hostname can use it and burn your quota. Keep the hostname private,
  and consider adding a secret key check (header/token) to `worker.js` if you worry about abuse.
- Google sign-in may still be blocked: Cloudflare's egress IPs are datacenter IPs and the WebView may be fingerprinted.

**Outbound domain** (default `alpha-rigel-core.huskydg.dpdns.org`) is the Cloudflare host the app connects to; leave it empty to use the Worker hostname itself; it may also be a raw IP, or a host that your carrier whitelists (such as `api24-normal.tiktokv.com`). The engine resolves it itself: the app reads the DNS servers of the real (non-VPN) network from `ConnectivityManager`, hands them to the engine (`SetSystemDNS`), and the engine sends UDP/53 queries straight to them (pure-Go resolver, no system resolver/netd). The result is cached for 60 s. There is no fallback to a public DNS, so the lookup never leaves the carrier's DNS. The domain must resolve to a Cloudflare address, otherwise the Worker is unreachable.

## Material You (Monet) UI
Material 3 + Dynamic Color: on Android 12+ the entire UI (address bar, bottom bar, dialogs, settings, tab grid,
New Tab page) takes its colors from the wallpaper; Android < 12 uses a fallback blue palette (`res/values*/colors.xml`).
The launcher icon has a monochrome layer, so it supports Android 13+ themed icons. Default homepage: https://duckduckgo.com/
(change it in Settings or `Store.HOME_DEFAULT`).

## VPN Mode (Magic V2Ray)

Available in any mode while signed in to your Worker's Cloudflare account, otherwise in Blind mode only.

Menu → **VPN Mode** sends the whole device through the engine, using [Magic V2Ray](https://github.com/vincentng295/Magic_V2Ray) as the VPN:

1. The engine opens a **SOCKS5 inbound** on a random `127.x.y.z:port` (`engine/socks.go`). No authentication: the random address and port are the only secret.
2. The app sends one `CONNECT` to Magic V2Ray with `uri=socks://…` and `overrides = {"traffic":{"hijackDns":true,"fakeDnsLocal":true,"sniffing":true,"routeOnly":false}}`, and `exclude=<this app>` so the engine's own traffic does not loop back into the VPN. You confirm the session in Magic V2Ray.
3. FakeDNS + sniffing (route-only off) make Magic V2Ray hand the SOCKS5 inbound the real **domain name**, which decides the route:
   - site behind Cloudflare (A/AAAA in Cloudflare ranges, on a Cloudflare web port) → raw TCP **directly to the Outbound domain** (in Settings);
   - everything else → the **Worker** (raw TCP relay).
4. A foreground service keeps the engine alive while the browser is in the background. VPN Mode ends from the menu, the notification, or when Magic V2Ray disconnects.

Limits: TCP only (UDP/QUIC is refused, apps fall back to TCP). Other apps do their own TLS, so the engine cannot add ECH for them: on the direct Cloudflare path the site name (SNI) is visible to your network unless the app itself uses ECH. Private, loopback and link-local addresses are refused.

## Diagnostics & error codes
- Menu → **Connection test** walks the path step by step (ECH config → TLS+ECH to the Worker → `/_health` → tunnel → TLS through the tunnel). The first ✗ is where it breaks. A `/_health` failure means the old `worker.js` is still deployed.
- Menu → **Traffic log** shows one line per connection (host, result, bytes, time-to-first-byte; `<- destination sent nothing` marks a tunnel that opened but never answered). It lives in memory only, never stores query strings, and is cleared on restart or with **Clear all**.
- The Worker answers errors as JSON `{ok:false, code, message}` plus an `X-Proxy-Error` header:

| Status | `code` | Meaning |
|---|---|---|
| 400 | `missing_url` | Compat: path is not `/https://host/...` |
| 400 | `bad_target` | Blind: missing or invalid `h`/`p` |
| 403 | `forbidden` | Blind: wrong or missing secret |
| 403 | `target_not_allowed` | Blind: Workers refused the destination (e.g. Cloudflare-hosted site) |
| 426 | `upgrade_required` | Blind: not a WebSocket upgrade |
| 502 | `connect_failed` | Blind: TCP connect failed (reason in `message`) |
| 502 | `upstream_failed` | Compat: `fetch()` to the destination threw |
| 504 | `connect_timeout` | Blind: destination didn't accept the connection in 10 s |
| 500 | `internal` | Unexpected Worker exception |

The app shows the code in the error page and in the log. HTTP answers without `X-Proxy-Error` from `/_t` mean an outdated Worker.

## Languages
The UI is localized in English (default) and Vietnamese and follows the system language. Strings live in `app/src/main/res/values/strings.xml` and `values-vi/strings.xml`; to add a language, copy `strings.xml` into a new `values-<code>/` folder and translate it.

## Browser features
Multiple tabs with a thumbnail grid, a New Tab page (search box + shortcuts), address suggestions (bookmarks/history),
★ bookmarks, history, download manager (routed through the engine), find in page, desktop site, share,
pull to refresh, scroll to hide bars, fullscreen video, camera/microphone/location permissions, file upload,
Android Autofill, light/dark mode, font size, search engine selection, Worker/IP/homepage settings.
Not available yet: incognito tabs (multi-profile WebView may not apply the proxy -> leak), extensions, sync, blob: downloads.

## Fingerprint spoofing (CthulhuJs)

[CthulhuJs](cthulhu/) (MIT) is bundled: menu → **Fingerprint spoofing** randomizes canvas, audio, WebGL, fonts, client-rects, navigator, screen… in every page and iframe, using a stable per-install seed. Off by default (it can break picky sites). WebRTC is left to Magic Browser's own WebRTC protection.

The engine is built from `cthulhu/` into `app/src/main/assets/cthulhu.js` (CI does this automatically). For a local build: `cd cthulhu && npm install && npm run build:android`.

## Ad blocker (uBlock Origin)

Magic Browser runs uBlock Origin's own network filter engine (GPLv3, folder `ubo/`) inside QuickJS and checks every sub-request before it is sent, using uBO's default lists (uBlock filters, EasyList, EasyPrivacy, Peter Lowe's list). Lists download through the browser's own connection and refresh every 3 days or from the menu. Each profile has its own on/off switch. Besides blocking requests it applies uBO's cosmetic filters (hiding elements) and scriptlets (`+js(...)`, e.g. against YouTube ads and anti-adblock scripts) through a document-start script that needs no `eval`, so page CSP does not get in the way. Procedural cosmetic filters (`:has-text()`, `:upward()`, `:xpath()`, `:remove()`…), `$elemhide`/`$generichide` exceptions and ancestor/regex-scoped scriptlets are supported. Not included: HTML and response-header filters (WebView can't rewrite responses), `$redirect` (matching requests are blocked instead) and uBO's UI. Rebuild the engine bundle with `ubo/build.sh`.

## Profiles

Menu → *Profile* lets you create several user profiles. Each has its own cookies, storage, cache, bookmarks, history, downloads and fingerprint seed. Settings are inherited from the main profile: until you change a setting inside a profile it keeps following the main one, and changing it there only affects that profile. The connection (mode, Worker, proxy) is one group: a profile either uses the main profile's connection (default) or its own, chosen with a switch in Settings. *Settings → Follow main profile settings* drops a profile's overrides. Switching profiles restarts the browser UI (open tabs are closed, VPN Mode is stopped) so the proxy/engine starts with the new profile's connection settings.

## Isolated tabs (anti-fingerprint)

Unlike Chrome's Incognito, which sites can often recognize, Magic Browser has **Isolated tabs** (menu → *Isolated tab*): every one runs in a brand-new temporary WebView profile with its own cookies, storage and cache, so to a site it looks like a different, ordinary browser rather than a private window. Each isolated tab also gets its own fresh fingerprint seed for the spoofing engine (canvas, audio, WebGL, fonts, navigator…), even if fingerprint spoofing is off for normal tabs.

When you close the tab, the profile is deleted (anything left behind after a crash is wiped at the next launch). Isolated tabs keep no history or favicons, and have a black look with a mask icon so you always know which tab you are in. In practice this makes it much harder for fingerprinting services such as fingerprint.com to link a new session to your previous visitor ID.

No browser can guarantee anonymity: signals that JavaScript can't change (TLS fingerprint, some hardware traits) may still be observed. Requires a WebView with multi-profile support (update *Android System WebView* if the menu reports it as unsupported).
