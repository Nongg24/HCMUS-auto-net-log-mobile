<img src="docs/icon.png" width="96" alt="AutoLogNet KHTN Icon" />

# AutoLogNet Mobile (HCMUS Wi-Fi)

Giúp sinh viên và giảng viên ĐH KHTN (Nguyễn Văn Cừ & Linh Trung) tự động đăng nhập Wi-Fi trường (`HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong`, và tùy chọn `HCMUS-TEACHER`) trực tiếp qua API cổng OPNsense.

## Tính năng chính (Phase 1: Android)

- **Chạy kể cả khi đang bật 4G/5G:** Mọi yêu cầu dò cổng và đăng nhập được gắn trực tiếp vào socket của kết nối Wi-Fi (`Network.openConnection`) rồi báo Android xác thực lại mạng Wi-Fi, không bị mạng di động chặn.
- **Không xin quyền Vị trí (GPS):** Ứng dụng tự nhận diện cổng OPNsense nội bộ thay vì đọc tên SSID nên không bao giờ yêu cầu quyền Location 24/7.
- **Tiết kiệm pin:** Tự động ngủ (0 timer) khi tắt màn hình hoặc khi dùng Wi-Fi nhà/quán cà phê. Khi bật màn hình tại trường sẽ kiểm tra duy trì phiên mỗi 30 giây.
- **Quick Settings Tile:** Kéo thanh thông báo nhanh xuống và thêm nút **AutoLogNet** để bấm đăng nhập 1 chạm bất cứ lúc nào.
- **Bảo vệ tài khoản:** Mật khẩu tùy chọn được mã hóa bằng `AndroidKeyStore` (`AES/GCM`), chỉ tự động gửi tới dải mạng trường (`10.x.x.x`) hoặc cổng bạn đã xác nhận thủ công, và tự dừng nếu sai mật khẩu.

## Cách cài đặt & sử dụng

1. Tải file `.apk` từ mục **Releases** (hoặc build từ thư mục `android/`).
2. Mở file `.apk` trên điện thoại Android (Android 8.0+) và cho phép cài đặt ứng dụng.
3. Mở **AutoLogNet**, tick **Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN**:
   - Sinh viên dùng `HCMUS-STUDENT` / `HCMUS-PUBLIC`: **để trống** 2 ô tài khoản/mật khẩu, bấm **Đăng nhập ngay**.
   - Nếu dùng mạng yêu cầu tài khoản (`HCMUS-TEACHER`...): nhập ID & mật khẩu rồi bấm **Lưu & Thử ngay**.

### Lưu ý tối ưu pin trên Xiaomi / Samsung / Oppo / Vivo
Một số hãng tùy biến Android tự đóng dịch vụ chạy nền. Nếu thấy app không tự đăng nhập lại khi đổi phòng học, hãy bấm **"Cho phép chạy nền ổn định (Tối ưu pin)"** trong ứng dụng và chọn **Không hạn chế (Unrestricted)**.

## Tự build từ mã nguồn (Android)

Yêu cầu JDK 21 và Android SDK (`compileSdk 36`):

```powershell
cd android
.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleRelease
```

> **Lưu ý ký APK khi phát hành:** Khi phân phối các bản cập nhật qua GitHub Releases, hãy giữ nguyên **cùng một keystore** (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` trong GitHub Secrets) để sinh viên có thể cập nhật đè mà không mất cấu hình và mật khẩu đã mã hóa bằng `AndroidKeyStore`.

## Lộ trình Phase 2 (iOS)

Sau khi kiểm thử thực tế bản Android tại trường, Phase 2 sẽ bổ sung gói **iOS Shortcut + Personal Automation** miễn phí (tự chạy khi bắt Wi-Fi `HCMUS-*`) mà không cần tài khoản Apple Developer trả phí hay cài lại mỗi 7 ngày.

**inspired by [`nvhl/HCMUS-auto-net-log`](https://github.com/nvhl/HCMUS-auto-net-log)**
