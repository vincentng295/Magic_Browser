// Cloudflare Worker (ES module) serving both app modes:
//
//   Compat : https://<worker>/https://example.com/path?q=1  ->  proxies to the target URL (WebSocket supported).
//            The Worker sees HTTP in clear (the app decrypts HTTPS locally) and strips WebView fingerprints.
//   Blind  : wss://<worker>/_t?h=<host>&p=<port>[&k=<secret>]  ->  raw TCP relay to host:port.
//            TLS runs end-to-end between the browser and the destination site; the Worker only sees ciphertext.
//
// Deploy: Workers & Pages -> Create Worker -> Edit code -> paste this file -> Deploy.

import { connect } from 'cloudflare:sockets'

// Optional shared secret for Blind mode (the TCP relay is more abusable than an HTTP proxy).
// Leave '' to disable; otherwise set the same value in the app (Settings -> Worker secret).
const SECRET = ''

// Headers that reveal "WebView" / proxy traces: Google uses them to block sign-in
const DROP_HEADERS = [
  'x-original-host', 'x-requested-with', 'x-forwarded-for', 'x-forwarded-proto', 'x-real-ip',
  'sec-ch-ua', 'sec-ch-ua-full-version-list',
]

export default {
  async fetch(request) {
    const url = new URL(request.url)
    if (url.pathname === '/_t') return handleTunnel(request, url)
    return handleProxy(request, url)
  },
}

// ======================== Blind mode: WebSocket <-> TCP relay ========================
async function handleTunnel(request, url) {
  if ((request.headers.get('Upgrade') || '').toLowerCase() !== 'websocket') {
    return new Response('Expected WebSocket', { status: 426 })
  }
  if (SECRET && url.searchParams.get('k') !== SECRET) {
    return new Response('Forbidden', { status: 403 })
  }
  const host = url.searchParams.get('h') || ''
  const port = parseInt(url.searchParams.get('p') || '', 10)
  if (!host || !(port > 0 && port < 65536)) return new Response('Bad target', { status: 400 })

  // Connect first so a failure becomes a clean HTTP error instead of a dead WebSocket.
  // Note: Workers cannot open sockets to Cloudflare-hosted sites, so those fail here with 502.
  let sock
  try {
    sock = connect({ hostname: host, port })
    await sock.opened
  } catch (e) {
    return new Response('Connect failed: ' + (e && e.message ? e.message : e), { status: 502 })
  }

  const pair = new WebSocketPair()
  const [client, server] = [pair[0], pair[1]]
  server.accept()

  const writer = sock.writable.getWriter()
  const closeAll = () => {
    try { server.close(1000) } catch (_) {}
    try { sock.close() } catch (_) {}
  }

  // browser -> destination
  server.addEventListener('message', ev => {
    const d = ev.data
    const bytes = typeof d === 'string' ? new TextEncoder().encode(d) : new Uint8Array(d)
    writer.write(bytes).catch(closeAll) // WritableStream queues writes, so order is preserved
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

// ======================== Compat mode: HTTP/WebSocket proxy ========================
async function handleProxy(request, url) {
  // /https://example.com/ -> https://example.com/ ; fixes the case where "//" got collapsed into "/"
  const targetUrl = (url.pathname.substring(1) + url.search).replace(/^(https?:)\/(?!\/)/, '$1//')
  if (!/^https?:\/\//.test(targetUrl)) {
    return new Response('Missing url', { status: 400 })
  }

  const headers = new Headers(request.headers)
  for (const h of DROP_HEADERS) headers.delete(h)

  // ---- WebSocket: fetch() the target URL with Upgrade, return the 101 response directly (it has .webSocket) ----
  if ((request.headers.get('Upgrade') || '').toLowerCase() === 'websocket') {
    return fetch(targetUrl, { method: 'GET', headers })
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
}
