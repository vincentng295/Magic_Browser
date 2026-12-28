# Magic Browser (Android)

🌐 [English](README.md) | **Tiếng Việt**

## Build
1. Cài Go >= 1.26, Android SDK/NDK, `go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init`
2. `cd engine && gomobile bind -target=android -androidapi 24 -o ../app/libs/engine.aar .`
   (trước đó chạy trong `engine/`: `go get -tool golang.org/x/mobile/cmd/gobind && go get golang.org/x/mobile/bind && go mod tidy`)
3. Mở thư mục `app` trong Android Studio (tạo project Kotlin, copy src/ + build.gradle.kts), chạy.
4. Không cần cài CA vào Android: app tự tin CA cục bộ trong WebView (xem MainActivity.onReceivedSslError).

## Đổi tên API gomobile
Go `Start/Stop/CACertPEM/Probe` -> Kotlin `Engine.start / stop / caCertPEM / probe`.
`Start(dir, workerHost, forcedIP, port, mode, secret)` nhận chế độ (`0` = Compat, `1` = Blind) và secret tùy chọn cho chế độ Blind.
Nếu tên khác, xem file engine.aar (classes.jar) để chỉnh.

## Hai chế độ (Cài đặt → Kết nối)

| | **Compat** | **Blind** |
|---|---|---|
| Cách hoạt động | App giải mã HTTPS cục bộ (CA cục bộ) rồi gửi từng request cho Worker để Worker tải trang | TLS đi thẳng từ trình duyệt tới trang đích; Worker chỉ là TCP relay thô (WebSocket ↔ TCP) |
| Chủ Worker thấy gì | **Tất cả**: URL, nội dung, cookie, mật khẩu | Chỉ `host:port` đích, thời điểm và dung lượng. Trang `http://` thuần thì thấy bản rõ |
| Đăng nhập Google, site khó tính | Chạy tốt hơn (đã lọc header WebView/proxy) | Có thể bị chặn (không lọc được header bên trong TLS) |
| Giả IP qua header | Worker gắn, theo cài đặt của app (cần worker.js v7; cài đặt app thay cho `FAKE_IP`, `NO_SPOOF_IP`) | WebView tự gắn `X-Forwarded-For`, `X-Real-IP`, `True-Client-IP` (Cài đặt → Kết nối → Nâng cao). Không áp dụng cho WebSocket; IP nguồn TCP vẫn là Worker / PROXYIP |
| Site nằm sau Cloudflare | Vào được | Vào được: Worker không mở được socket tới đó nên chuyển sang Compat, khi đó **Worker xem được nội dung** (ổ khóa hiện dấu `!`) |
| CA cục bộ | Có dùng (chỉ tin trong app) | Chỉ dùng khi chuyển sang Compat |

Cả hai chế độ đều kết nối tới Worker bằng TLS 1.3 + ECH với Outbound domain và chặn kết nối (fail-closed) nếu không có ECH.
Dùng **Blind** khi không hoàn toàn tin Worker (kể cả Worker của người khác); chỉ dùng **Compat** với Worker của chính bạn.

## ⚠️ Cảnh báo bảo mật (chế độ Compat): đừng dùng Worker của người lạ
Engine chạy một proxy MITM cục bộ (tự ký CA, giải mã HTTPS trong app) rồi gửi **toàn bộ request dưới dạng rõ** tới Worker
(`https://<worker>/<url đích>`). Vì vậy **chủ của Worker thấy và sửa được mọi thứ bạn làm trên trình duyệt**:
- mọi URL, nội dung trang, form, **cookie, token phiên, mật khẩu** (kể cả khi bạn đăng nhập Google, ngân hàng, mạng xã hội);
- có thể chèn script vào trang, đổi nội dung, hoặc lấy phiên đăng nhập của bạn;
- có thể đổi code Worker bất cứ lúc nào mà bạn không biết.

ECH chỉ giấu tên Worker khỏi **nhà mạng**, không giấu gì khỏi **chủ Worker**.

**Khuyến nghị:** chỉ dùng Worker trên tài khoản Cloudflare của chính bạn. Dựng ngay trong app bằng API token (xem bên dưới).

## Dựng Worker ngay trong app

Lần mở đầu tiên app hỏi **Dựng server riêng** hay **Direct** (không server, là mặc định cho tới khi bạn dựng). Về sau: Cài đặt → Kết nối → **Đăng nhập để dựng Worker** / **Dựng lại Worker**.

1. Đăng nhập bằng Cloudflare API token (mẫu "Edit Cloudflare Workers"; app có ảnh hướng dẫn). Token được mã hóa bằng Android Keystore, chỉ gửi tới `api.cloudflare.com`, mỗi hồ sơ người dùng đăng nhập/đăng xuất riêng.
2. Chọn tên Worker và Compat hoặc Blind rồi **Dựng Worker**. App tải [`worker/worker.js`](../worker/worker.js) lên kèm `SECRET` ngẫu nhiên bảo vệ cả hai chế độ. Dựng lại Worker đang dùng thì giữ nguyên secret; đặt tên mới sẽ tạo Worker khác. Mỗi máy nên dùng một tên riêng: dựng cùng tên từ máy thứ hai sẽ thay secret và làm máy đầu mất kết nối.

Ở chế độ Blind, site TLS nằm sau Cloudflare đi qua **PROXYIP** (mặc định công cộng, của riêng bạn, hoặc `off`). PROXYIP do bên thứ ba vận hành: họ thấy tên site và dung lượng, không thấy nội dung HTTPS.

## Lấy Cloudflare API Token
Cần tài khoản Cloudflare (gói miễn phí đủ dùng; giới hạn ~100.000 request/ngày). App dùng token này để dựng Worker giúp bạn.

1. Mở [trang API token](https://dash.cloudflare.com/profile/api-tokens) rồi bấm **Create token**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_1.jpg" width="300">

2. Đặt tên, sau đó chọn mẫu **Edit Cloudflare Workers**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_2.jpg" width="300">

3. Bấm biểu tượng bút ở **Zone policy** và **Account policy** để chỉnh.

   <img src="../app/src/main/res/drawable-nodpi/token_step_3.jpg" width="300">

4. Zone policy: chọn **All zones**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_4.jpg" width="300">

5. Account policy: chọn **All accounts**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_5.jpg" width="300">

6. Để trống phần lọc IP rồi bấm **Continue to summary**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_6.jpg" width="300">

7. Kiểm tra lại rồi bấm **Create Token**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_7.jpg" width="300">

8. Sao chép token ngay (chỉ hiện một lần) và dán vào app: **Cài đặt → Kết nối → Đăng nhập để dựng Worker → Đăng nhập**, rồi bấm **Dựng Worker**.

   <img src="../app/src/main/res/drawable-nodpi/token_step_8.jpg" width="300">

Đừng chia sẻ token cho ai. Nếu lỡ lộ, hãy xóa token ở cùng trang đó và tạo cái mới.

**Outbound domain** → **Lưu**. Biểu tượng ổ khóa ở thanh địa chỉ hiện lên là ECH đang hoạt động.
7. Thử: mở `https://httpbin.org/headers`, kiểm tra không còn `X-Requested-With` hay `X-Forwarded-For`.

Lưu ý khi tự vận hành:
- URL Worker của bạn là một **open proxy**: ai biết hostname đều dùng được và tốn quota của bạn. Giữ hostname riêng tư,
  và cân nhắc thêm kiểm tra khoá bí mật (header/token) vào `worker.js` nếu lo bị lạm dụng.
- Đăng nhập Google có thể vẫn bị chặn: IP thoát của Cloudflare là IP datacenter và WebView có thể bị nhận diện.

**Outbound domain** (mặc định `alpha-rigel-core.huskydg.dpdns.org`) là host Cloudflare mà app kết nối tới; để trống thì dùng luôn hostname của Worker; cũng có thể điền IP, hoặc host được nhà mạng whitelist như `api24-normal.tiktokv.com`. Engine tự resolve: app đọc DNS của mạng thật (không phải VPN) từ `ConnectivityManager`, đưa cho engine (`SetSystemDNS`), engine gửi UDP/53 thẳng tới các DNS đó (resolver thuần Go, không qua resolver hệ thống/netd). Kết quả được cache 60 giây. Không có fallback sang DNS công cộng nên truy vấn không rời khỏi DNS của nhà mạng. Domain phải resolve ra địa chỉ Cloudflare, nếu không Worker sẽ không truy cập được.

## Giao diện Material You (Monet)
Material 3 + Dynamic Color: trên Android 12+ toàn bộ UI (thanh địa chỉ, thanh dưới, dialog, cài đặt, lưới tab,
trang Tab mới) lấy màu từ hình nền; Android < 12 dùng bảng màu xanh dự phòng (`res/values*/colors.xml`).
Icon launcher có lớp monochrome nên hỗ trợ themed icon của Android 13+. Trang chủ mặc định: https://duckduckgo.com/
(đổi trong Cài đặt hoặc `Store.HOME_DEFAULT`).

## Chẩn đoán & mã lỗi
- Menu → **Kiểm tra kết nối** chạy từng bước (cấu hình ECH → TLS+ECH tới Worker → `/_health` → tunnel → TLS qua tunnel). Dấu ✗ đầu tiên là chỗ hỏng. Nếu `/_health` lỗi nghĩa là Worker vẫn đang chạy `worker.js` cũ.
- Menu → **Nhật ký lưu lượng** hiện mỗi kết nối một dòng (host, kết quả, dung lượng, thời gian tới byte đầu; `<- destination sent nothing` nghĩa là tunnel mở được nhưng trang đích không trả lời). Chỉ lưu trong bộ nhớ, không ghi query string, mất khi khởi động lại hoặc bấm **Xóa hết**.
- Worker trả lỗi dạng JSON `{ok:false, code, message}` kèm header `X-Proxy-Error`:

| Status | `code` | Ý nghĩa |
|---|---|---|
| 400 | `missing_url` | Compat: đường dẫn không phải `/https://host/...` |
| 400 | `bad_target` | Blind: thiếu hoặc sai `h`/`p` |
| 403 | `forbidden` | Blind: sai hoặc thiếu secret |
| 403 | `target_not_allowed` | Blind: Worker từ chối đích (vd. site nằm sau Cloudflare) |
| 426 | `upgrade_required` | Blind: không phải WebSocket upgrade |
| 502 | `connect_failed` | Blind: kết nối TCP thất bại (lý do trong `message`) |
| 502 | `upstream_failed` | Compat: `fetch()` tới trang đích bị lỗi |
| 504 | `connect_timeout` | Blind: trang đích không nhận kết nối trong 10 giây |
| 500 | `internal` | Lỗi bất ngờ trong Worker |

App hiện mã lỗi trong trang lỗi và trong nhật ký. Nếu `/_t` trả HTTP mà không có `X-Proxy-Error` thì Worker đang chạy bản cũ.

## Ngôn ngữ
Giao diện có tiếng Anh (mặc định) và tiếng Việt, tự theo ngôn ngữ hệ thống. Chuỗi nằm ở `app/src/main/res/values/strings.xml` và `values-vi/strings.xml`; muốn thêm ngôn ngữ, chép `strings.xml` vào thư mục `values-<mã>/` mới rồi dịch.

## Tính năng trình duyệt
Đa tab có lưới ảnh thu nhỏ, trang Tab mới (ô tìm kiếm + lối tắt), gợi ý địa chỉ (bookmark/lịch sử),
bookmark ★, lịch sử, quản lý tải xuống (đi qua engine), tìm trong trang, trang desktop, chia sẻ,
kéo để làm mới, cuộn ẩn thanh, video toàn màn hình, quyền camera/micro/vị trí, upload file,
Autofill của Android, chế độ sáng/tối, cỡ chữ, chọn công cụ tìm kiếm, cài đặt Worker/IP/trang chủ.
Chưa có: tab ẩn danh (WebView nhiều profile có thể không áp dụng proxy -> rò rỉ), extension, đồng bộ, tải blob:.

## Chế độ VPN (Magic V2Ray)

Dùng được ở mọi chế độ khi đã đăng nhập tài khoản Cloudflare của Worker, nếu chưa thì chỉ ở chế độ Blind.

Menu → **Chế độ VPN** đưa cả thiết bị qua engine, dùng [Magic V2Ray](https://github.com/vincentng295/Magic_V2Ray) làm VPN:

1. Engine mở **SOCKS5 inbound** ở `127.x.y.z:port` ngẫu nhiên (`engine/socks.go`). Không có xác thực: địa chỉ và port ngẫu nhiên là bí mật duy nhất.
2. App gửi một `CONNECT` tới Magic V2Ray với `uri=socks://…` và `overrides = {"traffic":{"hijackDns":true,"fakeDnsLocal":true,"sniffing":true,"routeOnly":false}}`, kèm `exclude=<app này>` để lưu lượng của engine không bị vòng lại vào VPN. Bạn xác nhận phiên trong Magic V2Ray.
3. FakeDNS + sniffing (route-only tắt) giúp Magic V2Ray đưa cho SOCKS5 inbound **tên miền thật**, từ đó chọn đường:
   - web nằm sau Cloudflare (A/AAAA thuộc dải Cloudflare, cổng web của Cloudflare) → TCP thô **đi thẳng tới Outbound domain** (trong Cài đặt);
   - còn lại → **Worker** (relay TCP thô).
4. Foreground service giữ engine sống khi trình duyệt ở nền. Tắt chế độ VPN từ menu, từ thông báo, hoặc khi Magic V2Ray ngắt kết nối.

Giới hạn: chỉ TCP (UDP/QUIC bị từ chối, app tự chuyển sang TCP). App khác tự làm TLS nên engine không thêm ECH được: ở đường Cloudflare trực tiếp, tên site (SNI) lộ với nhà mạng trừ khi chính app dùng ECH. Địa chỉ riêng tư, loopback, link-local bị từ chối.

## Chống dấu vân tay (CthulhuJs)

[CthulhuJs](cthulhu/) (MIT) được đóng gói sẵn: menu → **Chống dấu vân tay** sẽ làm nhiễu canvas, audio, WebGL, font, client-rects, navigator, screen… trong mọi trang và iframe, với seed cố định theo từng lần cài. Mặc định tắt (có thể làm một số trang lỗi). WebRTC do tính năng chống lộ IP WebRTC sẵn có của Magic Browser xử lý.

Engine được build từ `cthulhu/` ra `app/src/main/assets/cthulhu.js` (CI tự làm). Build local: `cd cthulhu && npm install && npm run build:android`.

## Chặn quảng cáo (uBlock Origin)

Magic Browser chạy chính bộ lọc mạng của uBlock Origin (GPLv3, thư mục `ubo/`) trong QuickJS và kiểm tra mọi yêu cầu phụ trước khi gửi, dùng danh sách mặc định của uBO (uBlock filters, EasyList, EasyPrivacy, danh sách Peter Lowe). Danh sách tải qua chính kết nối của trình duyệt, tự làm mới mỗi 3 ngày hoặc từ menu. Mỗi hồ sơ có công tắc bật/tắt riêng. Ngoài chặn yêu cầu, nó còn áp dụng cosmetic filter (ẩn phần tử) và scriptlet (`+js(...)`, ví dụ chống quảng cáo YouTube và script chống chặn quảng cáo) bằng một script chạy ngay khi tài liệu bắt đầu, không cần `eval` nên không bị CSP của trang chặn. Đã hỗ trợ cosmetic filter dạng procedural (`:has-text()`, `:upward()`, `:xpath()`, `:remove()`…), ngoại lệ `$elemhide`/`$generichide` và scriptlet theo tổ tiên/regex. Chưa có: HTML filter và response-header filter (WebView không sửa được phản hồi), `$redirect` (yêu cầu khớp sẽ bị chặn thay vì chuyển hướng) và giao diện của uBO. Dựng lại bộ engine bằng `ubo/build.sh`.

## Hồ sơ người dùng

Menu → *Hồ sơ* cho phép tạo nhiều hồ sơ. Mỗi hồ sơ có cookie, bộ nhớ, cache, dấu trang, lịch sử, tải xuống và seed vân tay riêng. Cài đặt được kế thừa từ hồ sơ chính: khi bạn chưa đổi một mục trong hồ sơ thì nó vẫn theo hồ sơ chính, và đổi ở đó chỉ ảnh hưởng hồ sơ đó. Phần kết nối (chế độ, Worker, proxy) là một nhóm: hồ sơ hoặc dùng kết nối của hồ sơ chính (mặc định) hoặc dùng kết nối riêng, chọn bằng công tắc trong Cài đặt. *Cài đặt → Theo cài đặt của hồ sơ chính* xóa các mục đã đổi riêng. Chuyển hồ sơ sẽ khởi động lại giao diện (đóng các tab đang mở, tắt Chế độ VPN) để engine/proxy chạy với cài đặt kết nối của hồ sơ mới.

## Tab độc lập (chống dấu vân tay)

Khác với chế độ Ẩn danh của Chrome vốn dễ bị trang web nhận ra, Magic Browser có **Tab độc lập** (menu → *Tab độc lập*): mỗi tab chạy trong một profile WebView tạm hoàn toàn mới, có cookie, bộ nhớ và cache riêng, nên với trang web nó trông như một trình duyệt bình thường khác chứ không phải cửa sổ riêng tư. Mỗi tab độc lập còn có seed vân tay riêng cho bộ giả mạo (canvas, audio, WebGL, font, navigator…), kể cả khi chống dấu vân tay đang tắt ở các tab thường.

Khi đóng tab, profile bị xoá (phần còn sót sau khi app bị tắt đột ngột sẽ được dọn ở lần mở tiếp theo). Tab độc lập không lưu lịch sử hay favicon, và có giao diện nền đen cùng biểu tượng mặt nạ để bạn luôn biết mình đang ở tab nào. Nhờ vậy các dịch vụ nhận diện vân tay như fingerprint.com khó liên kết phiên mới với ID khách truy cập trước đó hơn nhiều.

Không trình duyệt nào đảm bảo ẩn danh tuyệt đối: những tín hiệu JavaScript không đổi được (dấu vân tay TLS, một số đặc điểm phần cứng) vẫn có thể bị quan sát. Cần WebView hỗ trợ nhiều profile (hãy cập nhật *Android System WebView* nếu menu báo không hỗ trợ).
