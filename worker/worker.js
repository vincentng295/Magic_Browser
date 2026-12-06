// Cloudflare Worker: https://<worker>/https://example.com/path?q=1  ->  proxy tới URL đích (có WebSocket)
addEventListener('fetch', event => {
  event.respondWith(handleRequest(event.request))
})

// Header lộ "WebView" / dấu vết proxy: Google dùng chúng để chặn đăng nhập
const DROP_HEADERS = [
  'x-original-host', 'x-requested-with', 'x-forwarded-for', 'x-forwarded-proto', 'x-real-ip',
  'sec-ch-ua', 'sec-ch-ua-full-version-list',
]

async function handleRequest(request) {
  const url = new URL(request.url)

  // /https://example.com/ -> https://example.com/ ; sửa trường hợp bị gộp "//" thành "/"
  let targetUrl = (url.pathname.substring(1) + url.search).replace(/^(https?:)\/(?!\/)/, '$1//')
  if (!/^https?:\/\//.test(targetUrl)) {
    return new Response('Missing url', { status: 400 })
  }

  const headers = new Headers(request.headers)
  for (const h of DROP_HEADERS) headers.delete(h)

  // ---- WebSocket: fetch() tới URL đích với Upgrade, trả thẳng response 101 (có .webSocket) ----
  if ((request.headers.get('Upgrade') || '').toLowerCase() === 'websocket') {
    return fetch(targetUrl, { method: 'GET', headers })
  }

  // ---- HTTP thường ----
  // redirect: 'manual' RẤT QUAN TRỌNG: trả nguyên 3xx + Location + Set-Cookie cho trình duyệt tự đi tiếp.
  // Nếu để 'follow', cookie của các bước chuyển hướng bị mất -> đăng nhập Google (nhiều redirect) hỏng.
  const upstream = await fetch(targetUrl, {
    method: request.method,
    headers,
    body: ['GET', 'HEAD'].includes(request.method) ? undefined : request.body,
    redirect: 'manual',
  })

  // Tạo response mới (header sửa được); giữ nguyên nhiều Set-Cookie
  return new Response(upstream.body, upstream)
}
