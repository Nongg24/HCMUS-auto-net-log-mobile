<img src="docs/icon.png" width="96" alt="AutoLogNet KHTN Icon" />

**Inspired by [`nvhl/HCMUS-auto-net-log`](https://github.com/nvhl/HCMUS-auto-net-log)**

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

## Phase 2: iOS (Scriptable + Apple Shortcuts)

Tự động đăng nhập Wi-Fi ĐH KHTN trên iPhone / iPad **miễn phí 100%** (cài 1 lần ~2 phút, không cần Apple Developer 99 USD/năm, không hết hạn sau 7 ngày, có sẵn Widget Màn hình chính):

1. Cài app **Scriptable** miễn phí từ App Store.
2. Tải **`AutoLogNet.scriptable`** từ mục **[Releases](../../releases/latest)** bằng Safari → bấm **Chia sẻ (Share) → Scriptable → Add to My Scripts** → mở lên và tick **Điều khoản sử dụng**.
3. Vào app **Phím tắt (`Shortcuts`) → Tự động hóa (`Automation`) → Wi-Fi (`HCMUS-*`)** tạo 2 hành động:
   - **Lấy địa chỉ IP hiện tại** (*Cục bộ / Local*, *IPv4*)
   - **Scriptable → Run Script (`AutoLogNet`)** gắn *Parameter* = IP ở trên và **gạt TẮT `Run In App`**
4. 👉 Xem **hướng dẫn chi tiết từng nút bấm (kèm mẹo cài từ ở nhà, Widget & xử lý lỗi thường gặp)** tại **[ios/README.md](ios/README.md)**.

### Kiểm thử & đóng gói iOS từ mã nguồn

Yêu cầu Node.js `v20+` (không cài thêm package ngoài):

```powershell
node ios/scripts/build-scriptable.mjs
node --test ios/test/*.test.mjs
```

**TIEP TAY CHO NAN CHOI GAME TRONG TIET**
