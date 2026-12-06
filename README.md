# VNPT Serverless Browser (Android)

## Build
1. Cài Go >= 1.23, Android SDK/NDK, `go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init`
2. `cd engine && gomobile bind -target=android -androidapi 24 -o ../app/libs/engine.aar .`
   (nếu gomobile báo thiếu module: `go get golang.org/x/mobile/bind`)
3. Mở thư mục `app` trong Android Studio (tạo project Kotlin, copy src/ + build.gradle.kts), chạy.
4. Không cần cài CA vào Android: app tự tin CA cục bộ trong WebView (xem MainActivity.onReceivedSslError).

## Đổi tên API gomobile
Go `Start/Stop/CACertPEM/Probe` -> Kotlin `Engine.start / stop / caCertPEM / probe`.
Nếu tên khác, xem file engine.aar (classes.jar) để chỉnh.
