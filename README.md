# VNPT Serverless Browser (Android)

## Build
1. Cài Go >= 1.26, Android SDK/NDK, `go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init`
2. `cd engine && gomobile bind -target=android -androidapi 24 -o ../app/libs/engine.aar .`
   (trước đó chạy trong `engine/`: `go get -tool golang.org/x/mobile/cmd/gobind && go get golang.org/x/mobile/bind && go mod tidy`)
3. Mở thư mục `app` trong Android Studio (tạo project Kotlin, copy src/ + build.gradle.kts), chạy.
4. Không cần cài CA vào Android: app tự tin CA cục bộ trong WebView (xem MainActivity.onReceivedSslError).

## Đổi tên API gomobile
Go `Start/Stop/CACertPEM/Probe` -> Kotlin `Engine.start / stop / caCertPEM / probe`.
Nếu tên khác, xem file engine.aar (classes.jar) để chỉnh.

## Tính năng trình duyệt
Đa tab có lưới ảnh thu nhỏ, trang Tab mới (ô tìm kiếm + lối tắt), gợi ý địa chỉ (bookmark/lịch sử),
bookmark ★, lịch sử, quản lý tải xuống (đi qua engine), tìm trong trang, trang desktop, chia sẻ,
kéo để làm mới, cuộn ẩn thanh, video toàn màn hình, quyền camera/micro/vị trí, upload file,
Autofill của Android, chế độ sáng/tối, cỡ chữ, chọn công cụ tìm kiếm, cài đặt Worker/IP/trang chủ.
Chưa có: tab ẩn danh (WebView nhiều profile có thể không áp dụng proxy -> rò rỉ), extension, đồng bộ, tải blob:.
