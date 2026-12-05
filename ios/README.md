# AutoLogNet iOS (HCMUS Wi-Fi)

Tự động đăng nhập Wi-Fi ĐH KHTN (`HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong`, và tùy chọn `HCMUS-TEACHER`) trên iPhone / iPad **miễn phí 100%**, không cần Apple Developer \$99/năm và không bao giờ hết hạn sau 7 ngày.

## Cách cài đặt trên iPhone (3 bước, làm 1 lần duy nhất)

### Bước 1: Cài ứng dụng Scriptable (miễn phí)
Tải **Scriptable** từ App Store (ứng dụng mã nguồn phổ biến trên iOS).

### Bước 2: Nhập gói `AutoLogNet.scriptable` & xác nhận điều khoản
1. Tải file **`AutoLogNet.scriptable`** từ mục **Releases** trên GitHub (bằng Safari trên iPhone).
2. Bấm biểu tượng Chia sẻ (**Share**) → chọn **Scriptable** → **Add to My Scripts**.
3. Mở script **AutoLogNet** trong Scriptable lần đầu tiên và bật **☑ Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN**.
   - Sinh viên dùng `HCMUS-STUDENT` / `HCMUS-PUBLIC`: không cần nhập tài khoản.
   - Giảng viên dùng `HCMUS-TEACHER`...: bấm dòng **👤 Tài khoản giảng viên** để lưu ID & mật khẩu an toàn trong **iOS Keychain**.

### Bước 3: Bật tự động đăng nhập ngầm khi bắt Wi-Fi trường (2 hành động)
Mở ứng dụng **Phím tắt (Shortcuts)** trên iPhone → sang tab **Tự động hóa (Automation)** → bấm dấu **`+`** → chọn **Wi-Fi**:

1. Mục **Mạng (Network)**: chọn `HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong` (hoặc `HCMUS-TEACHER`).
2. Chọn **Chạy ngay lập tức (Run Immediately)** (và tắt *Thông báo khi chạy / Notify When Run* nếu muốn im lặng hoàn toàn) → bấm **Tiếp (Next)**.
3. Chọn **Tạo luồng trống mới (New Blank Automation)** và thêm đúng **2 hành động**:
   - **Hành động 1 — `Lấy địa chỉ IP hiện tại` (`Get Current IP Address`):**
     Mở rộng hành động này, đổi *Bên ngoài (External)* thành **Cục bộ (Local)** và giữ định dạng **IPv4**.
   - **Hành động 2 — `Scriptable → Run Script`:**
     Chọn Script là **`AutoLogNet`**, bấm vào ô **Parameter** rồi chọn biến **Địa chỉ IP hiện tại (Current IP Address)** từ hành động 1, sau đó bấm mũi tên mở rộng và gạt tắt **Run In App**.

> **Mẹo ổn định khi đi chuyển giữa các phòng học:** Vào **Cài đặt → Wi-Fi → biểu tượng `(i)`** bên cạnh `HCMUS-STUDENT` / `HCMUS-PUBLIC`, chuyển mục **Địa chỉ Wi-Fi riêng tư (Private Wi-Fi Address)** sang **Cố định (Fixed)** hoặc Tắt để cổng OPNsense giữ phiên ổn định hơn.

## Thêm Widget Màn hình chính (tùy chọn)
Nhấn giữ Màn hình chính iPhone → **`+`** → tìm **Scriptable** → chọn cỡ Nhỏ hoặc Trung bình → giữ Widget và chọn **Sửa tiện ích (Edit Widget)**:
- **Script:** `AutoLogNet`
- **When Interacting:** `Run Script`

Widget hiển thị trạng thái Wi-Fi trường gần nhất (`🟢` / `🟠` / `⚪`) và cho phép chạm 1 lần để mở app đăng nhập ngay.

## Tự kiểm tra & đóng gói từ mã nguồn (macOS / Windows / Linux)

Yêu cầu Node.js `v20+` (không cần `npm install` thêm bất kỳ thư viện ngoài nào):

```bash
node ios/scripts/build-scriptable.mjs
node --test ios/test/*.test.mjs
```
