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
Đa tab, bookmark (★), lịch sử, tìm trong trang, trang desktop, chia sẻ, tải file (đi qua engine),
upload file, mở link target=_blank thành tab mới, xóa dữ liệu, cài đặt Worker/IP/trang chủ.
Chưa có: tab riêng tư, quyền camera/mic/định vị, toàn màn hình video, tải blob:.
