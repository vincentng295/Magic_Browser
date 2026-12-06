// Cloudflare Worker: https://<worker>/https://example.com/path?q=1  ->  proxies to the target URL (WebSocket supported)
addEventListener('fetch', event => {
  event.respondWith(handleRequest(event.request))
})

// Headers that reveal "WebView" / proxy traces: Google uses them to block sign-in
const DROP_HEADERS = [
  'x-original-host', 'x-requested-with', 'x-forwarded-for', 'x-forwarded-proto', 'x-real-ip',
  'sec-ch-ua', 'sec-ch-ua-full-version-list',
]

async function handleRequest(request) {
  const url = new URL(request.url)

  // /https://example.com/ -> https://example.com/ ; fixes the case where "//" got collapsed into "/"
  let targetUrl = (url.pathname.substring(1) + url.search).replace(/^(https?:)\/(?!\/)/, '$1//')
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
