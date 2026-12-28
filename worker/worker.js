// Cloudflare Worker (ES module) serving both app modes:
//
//   Compat : https://<worker>/https://example.com/path?q=1  ->  proxies to the target URL (WebSocket supported).
//            The Worker sees HTTP in clear (the app decrypts HTTPS locally) and strips WebView fingerprints.
//   Blind  : wss://<worker>/_t?h=<host>&p=<port>[&k=<secret>]  ->  raw TCP relay to host:port.
//            TLS runs end-to-end between the browser and the destination site; the Worker only sees ciphertext.
//            Over HTTP/3 the same relay is a streaming POST /_t (Content-Type: application/grpc): request body = upload,
//            response body = one 0x00 byte once connected, then the download.
//            Cloudflare-hosted targets on port 443 can't be reached with connect(), so they go through a PROXYIP
//            (a third-party TCP forwarder that routes by SNI). TLS stays end-to-end: it sees the site name, not content.
//   Health : GET /_health  ->  JSON, used by the app's "Connection test" to check this version is deployed.
//
// Errors are always JSON { ok:false, code, message } with the HTTP status below and an `X-Proxy-Error: <code>` header:
//   400 missing_url        Compat: path is not /https://host/...
//   400 bad_target         Blind: missing/invalid h or p
//   403 forbidden          wrong or missing secret (Blind: k; Compat: X-Proxy-Secret, only with the SECRET variable)
//   403 target_not_allowed Blind: Workers refused the destination (e.g. Cloudflare-hosted sites)
//   426 upgrade_required   Blind: request was neither a WebSocket upgrade nor a streaming POST
//   502 connect_failed     Blind: TCP connect to the destination failed (message has the reason)
//   502 upstream_failed    Compat: fetch() to the destination threw
//   504 connect_timeout    Blind: destination did not accept the TCP connection in time
//   500 internal           unexpected Worker exception
//
// Deploy: Workers & Pages -> Create Worker -> Edit code -> paste this file -> Deploy. (The app can also do it for you.)
// Optional variables: SECRET (protects both modes), PROXYIP ("host:port,host:port", or "off"),
// FAKE_IP (IP sent in the client-IP headers, default: random 203.0.113.x), NO_SPOOF_IP=1 (turn that off).
// The app's own "fake IP" setting overrides both (request header X-Proxy-Fake-IP).
// The Worker only spoofs in Compat mode. In Blind mode TLS is end-to-end, so the app adds the headers itself (FakeIp.kt).
// The same app setting drives both.

import { connect } from 'cloudflare:sockets'

const VERSION = 7
const CONNECT_TIMEOUT_MS = 10000

// Optional shared secret for Blind mode (the TCP relay is more abusable than an HTTP proxy).
// Leave '' to disable; otherwise set the same value in the app (Settings -> Worker secret).
const SECRET = ''

const DEFAULT_PROXY_IPS = ['ProxyIP.SG.CMLiussss.net:443', 'ProxyIP.HK.CMLiussss.net:443']
const PROXY_CONNECT_TIMEOUT_MS = 4000

// https://www.cloudflare.com/ips/ (plus the 1.1.1.1 resolvers)
const CF_V4 = [
  '1.1.1.1/32', '1.0.0.1/32', '173.245.48.0/20', '103.21.244.0/22', '103.22.200.0/22', '103.31.4.0/22',
  '141.101.64.0/18', '108.162.192.0/18', '190.93.240.0/20', '188.114.96.0/20', '197.234.240.0/22',
  '198.41.128.0/17', '162.158.0.0/15', '104.16.0.0/13', '104.24.0.0/14', '172.64.0.0/13', '131.0.72.0/22',
].map(c => { const [ip, bits] = c.split('/'); return [ipv4(ip), Number(bits)] })
// The IPv6 ranges, as prefixes of the first 32 bits (the /29 one spans 2a06:98c0 - 2a06:98c7)
const CF_V6 = /^(2400:cb00|2606:4700|2803:f800|2405:b500|2405:8100|2a06:98c[0-7]|2c0f:f248):/i

const cfCache = new Map() // host -> { cf, exp }

// Client-IP / Cloudflare trace headers: removed from the app's request before fake ones are set
const IP_HEADERS = [
  'host', 'cf-connecting-ip', 'cf-connecting-ipv6', 'cf-ipcountry',
  'cf-ray', 'cf-visitor', 'cf-worker', 'cf-ew-via', 'cdn-loop',
  'x-forwarded-for', 'x-forwarded-proto', 'x-real-ip',
  'true-client-ip', 'forwarded',
]

// Picked on first use (Workers forbid random values in global scope), then kept for this isolate
// so one browsing session does not change IP on every request.
let randomIp = ''

function fakeIp(env) {
  const fixed = String((env && env.FAKE_IP) || '').trim()
  if (fixed) return fixed
  if (!randomIp) randomIp = `203.0.113.${1 + Math.floor(Math.random() * 254)}`
  return randomIp
}

function randomHex(length) {
  const bytes = crypto.getRandomValues(new Uint8Array(Math.ceil(length / 2)))
  return Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('').slice(0, length)
}

// The runtime may refuse some header names: skip those instead of failing the request
function safeSetHeader(headers, name, value) {
  try { headers.set(name, value) } catch (_) {}
}

// choice: the app's X-Proxy-Fake-IP ("off" or an IP); empty (older app) = follow FAKE_IP / NO_SPOOF_IP
function spoofIpHeaders(headers, target, env, choice) {
  const hostToSend = target.host
  // Always removed, so turning spoofing off never passes on the CF-Connecting-IP the app arrived with
  for (const h of IP_HEADERS) headers.delete(h)
  if (choice === 'off' || (!choice && String((env && env.NO_SPOOF_IP) || '') === '1')) {
    headers.set('Host', hostToSend)
    return
  }

  const ip = /^[0-9a-fA-F:.]{3,45}$/.test(choice) ? choice : fakeIp(env)
  const scheme = target.protocol.replace(':', '')
  headers.set('Host', hostToSend)
  safeSetHeader(headers, 'X-Forwarded-For', ip)
  safeSetHeader(headers, 'X-Real-IP', ip)
  safeSetHeader(headers, 'CF-Connecting-IP', ip)
  safeSetHeader(headers, 'True-Client-IP', ip)
  headers.set('X-Forwarded-Proto', scheme)
  headers.set('CF-IPCountry', 'US')
  headers.set('CF-Visitor', JSON.stringify({ scheme }))
  headers.set('CF-Ray', `${randomHex(16)}-SIN`)
}

// Headers that reveal "WebView" / proxy traces: Google uses them to block sign-in
const DROP_HEADERS = [
  'x-original-host', 'x-forwarded-for', 'x-forwarded-proto', 'x-real-ip',
  'sec-ch-ua', 'sec-ch-ua-full-version-list', 'x-proxy-secret', 'x-proxy-fake-ip',
]

function fail(status, code, message, extra) {
  return new Response(JSON.stringify({ ok: false, code, message, ...extra }), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'x-proxy-error': code, 'cache-control': 'no-store' },
  })
}

export default {
  async fetch(request, env) {
    try {
      const url = new URL(request.url)
      if (url.pathname === '/_health') {
        return new Response(JSON.stringify({
          ok: true, version: VERSION, modes: ['compat', 'blind'], secret: !!((env && env.SECRET) || SECRET),
          compat_secret: !!(env && env.SECRET), fake_ip: true, proxyip: proxyIpList(env).length > 0,
          colo: (request.cf && request.cf.colo) || null,
        }), { headers: { 'content-type': 'application/json', 'cache-control': 'no-store' } })
      }
      if (url.pathname === '/_t') return await handleTunnel(request, url, env)
      // Only the SECRET variable guards Compat: the constant above keeps meaning "Blind only".
      if (env && env.SECRET && request.headers.get('x-proxy-secret') !== env.SECRET) {
        return fail(403, 'forbidden', 'Missing or wrong secret')
      }
      return await handleProxy(request, url, env)
    } catch (e) {
      return fail(500, 'internal', String((e && e.message) || e))
    }
  },
}

// ======================== Blind mode: WebSocket <-> TCP relay ========================
async function handleTunnel(request, url, env) {
  const stream = request.method === 'POST' && !!request.body
  if (!stream && (request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') {
    return fail(426, 'upgrade_required', 'Expected a WebSocket upgrade or a streaming POST')
  }
  const secret = (env && env.SECRET) || SECRET
  if (secret && url.searchParams.get('k') !== secret) {
    return fail(403, 'forbidden', 'Missing or wrong secret')
  }
  const host = url.searchParams.get('h') || ''
  const port = parseInt(url.searchParams.get('p') || '', 10)
  if (!host || !(port > 0 && port < 65536)) return fail(400, 'bad_target', 'Need ?h=<host>&p=<port>')

  // Connect first so a failure becomes a clean HTTP error instead of a dead WebSocket.
  // Workers cannot open sockets to Cloudflare-hosted sites: TLS ones (443) go through a PROXYIP instead.
  const proxies = port === 443 ? proxyIpList(env) : []
  let viaProxy = proxies.length > 0 && await isCloudflare(host)
  let sock, error
  if (!viaProxy) {
    try {
      sock = await openSocket({ hostname: host, port }, CONNECT_TIMEOUT_MS)
    } catch (e) {
      error = String((e && e.message) || e)
      // Not recognised by address, but refused like a Cloudflare site
      viaProxy = proxies.length > 0 && isRefusal(error)
    }
  }
  if (viaProxy) {
    for (const proxy of proxies) {
      try {
        sock = await openSocket(proxy, PROXY_CONNECT_TIMEOUT_MS)
        break
      } catch (e) {
        error = `PROXYIP ${proxy.hostname}: ${String((e && e.message) || e)}`
      }
    }
  }
  if (!sock) {
    // With no usable PROXYIP the app still has its Compat fallback, which keys on target_not_allowed
    if (viaProxy || isRefusal(error)) {
      return fail(403, 'target_not_allowed', error, { hint: 'Workers cannot connect to Cloudflare-hosted sites' })
    }
    if (error === '__timeout__') return fail(504, 'connect_timeout', `${host}:${port} did not accept the connection within ${CONNECT_TIMEOUT_MS / 1000}s`)
    return fail(502, 'connect_failed', error)
  }

  if (stream) return streamTunnel(request, sock)

  const pair = new WebSocketPair()
  const [client, server] = [pair[0], pair[1]]
  server.accept()

  const writer = sock.writable.getWriter()
  const closeAll = () => {
    try { server.close(1000) } catch (_) {}
    try { sock.close() } catch (_) {}
  }

  // browser -> destination
  // IMPORTANT: newer Workers compatibility dates follow the WebSocket standard and deliver binary frames as Blob
  // by default. `new Uint8Array(blob)` silently gives an EMPTY array, so the destination received zero bytes
  // (tunnel opens, TLS handshake never gets an answer). Force ArrayBuffer and still handle Blob defensively.
  try { server.binaryType = 'arraybuffer' } catch (_) {}
  let chain = Promise.resolve() // keeps frames strictly in order even if a Blob has to be awaited
  server.addEventListener('message', ev => {
    const d = ev.data
    chain = chain
      .then(async () => {
        let bytes
        if (typeof d === 'string') bytes = new TextEncoder().encode(d)
        else if (d instanceof ArrayBuffer) bytes = new Uint8Array(d)
        else if (ArrayBuffer.isView(d)) bytes = new Uint8Array(d.buffer, d.byteOffset, d.byteLength)
        else if (d && typeof d.arrayBuffer === 'function') bytes = new Uint8Array(await d.arrayBuffer())
        else return
        if (bytes.byteLength) await writer.write(bytes)
      })
      .catch(closeAll)
  })
  server.addEventListener('close', closeAll)
  server.addEventListener('error', closeAll)

  // destination -> browser
  sock.readable.pipeTo(new WritableStream({
    write(chunk) { server.send(chunk) },
    close() { closeAll() },
    abort() { closeAll() },
  })).catch(closeAll)

  return new Response(null, { status: 101, webSocket: client })
}

// ======================== Connecting, PROXYIP ========================
async function openSocket(address, timeoutMs) {
  let sock, timer
  try {
    sock = connect(address)
    await Promise.race([
      sock.opened,
      new Promise((_, rej) => { timer = setTimeout(() => rej(new Error('__timeout__')), timeoutMs) }),
    ])
    return sock
  } catch (e) {
    try { sock && sock.close() } catch (_) {}
    throw e
  } finally {
    clearTimeout(timer)
  }
}

function isRefusal(message) {
  return /cloudflare|not allowed|blocked|prohibited/i.test(message || '')
}

function proxyIpList(env) {
  const set = String((env && env.PROXYIP) || '').trim()
  if (set.toLowerCase() === 'off') return []
  return (set ? set.split(',') : DEFAULT_PROXY_IPS).map(item => {
    const m = item.trim().match(/^(\[[^\]]+\]|[^:]+)(?::(\d+))?$/)
    return m && { hostname: m[1], port: Number(m[2]) || 443 }
  }).filter(Boolean)
}

function ipv4(s) {
  const p = s.split('.')
  if (p.length !== 4 || !p.every(x => /^\d{1,3}$/.test(x) && Number(x) < 256)) return null
  return p.reduce((n, x) => n * 256 + Number(x), 0)
}

function isCloudflareIp(host) {
  if (host.includes(':')) return CF_V6.test(host.replace(/^\[/, ''))
  const ip = ipv4(host)
  return ip !== null && CF_V4.some(([net, bits]) => Math.floor(ip / 2 ** (32 - bits)) === Math.floor(net / 2 ** (32 - bits)))
}

// Is host (a name or an IP) served from Cloudflare addresses? Names are looked up over DoH and cached.
async function isCloudflare(host) {
  if (host.includes(':') || ipv4(host) !== null) return isCloudflareIp(host)
  const hit = cfCache.get(host)
  if (hit && hit.exp > Date.now()) return hit.cf
  try {
    const res = await fetch(`https://cloudflare-dns.com/dns-query?name=${encodeURIComponent(host)}&type=A`, {
      headers: { accept: 'application/dns-json' },
      signal: AbortSignal.timeout(3000),
    })
    if (!res.ok) return false
    const cf = ((await res.json()).Answer || []).some(a => a.type === 1 && isCloudflareIp(a.data))
    if (cfCache.size >= 2000) cfCache.clear()
    cfCache.set(host, { cf, exp: Date.now() + 300000 })
    return cf
  } catch (_) {
    return false // try the direct connection
  }
}

// ======================== Blind mode: streaming POST <-> TCP relay ========================
function streamTunnel(request, sock) {
  const close = () => { try { sock.close() } catch (_) {} }

  // browser -> destination
  request.body.pipeTo(sock.writable).catch(close)

  // destination -> browser. The first byte goes out at once so the client knows the stream is live.
  const reader = sock.readable.getReader()
  let greeted = false
  const body = new ReadableStream({
    async pull(controller) {
      if (!greeted) {
        greeted = true
        controller.enqueue(new Uint8Array(1))
        return
      }
      try {
        const { value, done } = await reader.read()
        if (!done) return controller.enqueue(value)
        controller.close()
      } catch (e) {
        controller.error(e)
      }
      close()
    },
    cancel: close,
  })

  return new Response(body, {
    headers: { 'content-type': 'application/grpc', 'cache-control': 'no-store', 'x-tunnel': 'stream' },
  })
}

// ======================== Compat mode: HTTP/WebSocket proxy ========================
async function handleProxy(request, url, env) {
  // /https://example.com/ -> https://example.com/ ; fixes the case where "//" got collapsed into "/"
  const targetUrl = (url.pathname.substring(1) + url.search).replace(/^(https?:)\/(?!\/)/, '$1//')
  if (!/^https?:\/\//.test(targetUrl)) {
    return fail(400, 'missing_url', 'Expected /https://host/path')
  }

  const headers = new Headers(request.headers)
  const fakeChoice = (request.headers.get('x-proxy-fake-ip') || '').trim()
  for (const h of DROP_HEADERS) headers.delete(h)
  // Drop the WebView package fingerprint but keep a page's own "XMLHttpRequest" (GitHub fragments return 406 without it)
  if ((headers.get('x-requested-with') || '').trim().toLowerCase() !== 'xmlhttprequest') headers.delete('x-requested-with')

  try {
    spoofIpHeaders(headers, new URL(targetUrl), env, fakeChoice)

    // ---- WebSocket: fetch() the target URL with Upgrade, return the 101 response directly (it has .webSocket) ----
    if ((request.headers.get('Upgrade') || '').toLowerCase() === 'websocket') {
      return await fetch(targetUrl, { method: 'GET', headers })
    }

    // ---- Plain HTTP ----
    // redirect: 'manual' is VERY IMPORTANT: return the 3xx + Location + Set-Cookie untouched so the browser follows on its own.
    // With 'follow', cookies set during redirect hops are lost -> Google sign-in (many redirects) breaks.
    const upstream = await fetch(targetUrl, {
      method: request.method,
      headers,
      body: ['GET', 'HEAD'].includes(request.method) ? undefined : request.body,
      redirect: 'manual',
    })

    // Create a new response (headers are mutable); keep multiple Set-Cookie headers intact
    return new Response(upstream.body, upstream)
  } catch (e) {
    return fail(502, 'upstream_failed', String((e && e.message) || e))
  }
}
