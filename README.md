# Container OCR (Android, offline)

Đọc số container (ISO 6346) bằng camera, hoàn toàn offline (model ML Kit nằm sẵn trong APK).

## Build APK
**Cách 1 – Android Studio:** Open thư mục này → Build > Build Bundle(s)/APK(s) > Build APK(s).
Hoặc terminal: `gradle :app:assembleRelease` (Android Studio tự tạo gradle wrapper).
APK: `app/build/outputs/apk/release/app-release.apk`

**Cách 2 – GitHub (không cần cài gì):** tạo repo, push toàn bộ thư mục này, vào tab Actions → Build APK → tải artifact `ContainerOCR-apk`.

## Cài lên tablet
Copy .apk sang máy → bật "Cài ứng dụng không rõ nguồn gốc" → mở file để cài. Chỉ cần mạng lúc build; chạy app thì không cần WiFi/4G.

## Cách hoạt động
- Quét liên tục ~4 khung/giây, xoay thử 0°/90°/270° (số nằm ngang hoặc dọc).
- Gom chữ xếp dọc theo cột (kiểu TGHU 631668 9 như ảnh).
- Sửa nhầm OCR (O↔0, I↔1, S↔5, B↔8...) rồi kiểm tra check digit; chỉ nhận khi đúng và thấy ≥2 lần liên tiếp.
- Nút: Copy, Đèn (flash), Xuất .txt (chia sẻ + lưu `containers.txt`), Xóa.
