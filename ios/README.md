# AutoLogNet iOS — Hướng dẫn cài cho iPhone / iPad

Tự động đăng nhập Wi-Fi ĐH KHTN (`HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong`, và tùy chọn `HCMUS-TEACHER`) mỗi khi bạn tới trường — **miễn phí 100%**, không cần Apple Developer 99 USD/năm và không bao giờ hết hạn sau 7 ngày.

> **Tóm tắt 30 giây:** Bạn chỉ cần làm theo hướng dẫn này **1 lần duy nhất (~2 phút)**. Sau đó cứ điện thoại vừa bắt Wi-Fi trường là iPhone tự đăng nhập ngầm cho bạn, không cần bấm mở trang web trường nữa.

---

## Bước 1: Cài app Scriptable (miễn phí)

1. Mở **App Store** trên iPhone, tìm chữ **`Scriptable`** (biểu tượng màu xanh dương chữ `>_`) và tải về.
2. Cài xong để đó, chuyển sang Bước 2.

---

## Bước 2: Thêm `AutoLogNet` vào Scriptable

1. Mở **Safari** trên iPhone, vào mục **[Releases](../../releases/latest)** và bấm tải file **`AutoLogNet.scriptable`**.
   - Nếu Safari hỏi *"Bạn có muốn tải về AutoLogNet.scriptable không?"* → bấm **Tải về (Download)**.
2. Nhìn góc thanh địa chỉ Safari thấy biểu tượng mũi tên **`↓`** → bấm vào → chọn **Tải về (`Downloads`)** → chạm vào file **`AutoLogNet.scriptable`**.
   - *(Mẹo: nếu bấm vào mà thấy hiện toàn chữ code, hãy bấm nút **Chia sẻ / Share** `[↑]` ở dưới màn hình).*
3. Ở menu Chia sẻ, lướt sang phải tìm ứng dụng **Scriptable** *(nếu chưa thấy thì bấm nút **Thêm / More** `•••` ở cuối hàng rồi chọn Scriptable)* → bấm **Add to My Scripts**.
4. Mở app **Scriptable** lên, chạm vào thẻ **AutoLogNet**:
   - Chạm vào dòng **`☐ Tôi đồng ý Điều khoản sử dụng Wi-Fi ĐH KHTN`** để nó chuyển thành **`☑`**.
   - **Sinh viên** (`HCMUS-STUDENT` / `HCMUS-PUBLIC`): **xong bước này rồi**, không cần nhập gì thêm!
   - **Giảng viên** (`HCMUS-TEACHER`...): chạm thêm dòng **`👤 Tài khoản giảng viên`** để nhập ID & mật khẩu (mật khẩu lưu an toàn trong iOS Keychain trên máy).

---

## Bước 3: Cài tự động đăng nhập khi bắt Wi-Fi trường (~1 phút)

Mở ứng dụng **Phím tắt (`Shortcuts`)** có sẵn trên iPhone và làm đúng thứ tự:

### 3A. Tạo tự động hóa khi kết nối Wi-Fi
1. Ở thanh menu dưới cùng, chọn tab giữa **Tự động hóa (`Automation`)** → bấm dấu **`+`** ở góc trên bên phải.
2. Kéo xuống chọn mục **Wi-Fi**.
3. Ở dòng **Mạng (`Network`)** → bấm **Chọn (`Choose`)**:
   - Chọn các Wi-Fi trường như `HCMUS-STUDENT`, `HCMUS-PUBLIC`, `HCMUS-Phonghoc`, `HCMUS-HoiTruong` (hoặc `HCMUS-TEACHER`).
   - *Mẹo nếu bạn đang cài ở nhà chưa ở trường:* gõ tên mạng (ví dụ `HCMUS-STUDENT`) vào ô tìm kiếm là chọn được luôn, không cần đứng ở trường!
   - Đánh dấu mục **Kết nối mạng (`Is Connected`)**.
4. Chọn **Chạy ngay lập tức (`Run Immediately`)** *(và gạt tắt **Thông báo khi chạy / Notify When Run** nếu muốn im lặng hoàn toàn)* → bấm **Tiếp (`Next`)**.
5. Chọn **Tạo luồng trống mới (`New Blank Automation`)**.

### 3B. Thêm đúng 2 hành động như hình dưới

```text
┌──────────────────────────────────────────────────────────┐
│ 1. Lấy địa chỉ IP hiện tại (Get Current IP Address)      │
│    • Kiểu: Cục bộ (Local)   • Phiên bản: IPv4            │
├──────────────────────────────────────────────────────────┤
│ 2. Scriptable → Run Script                               │
│    • Script: AutoLogNet                                  │
│    • Parameter: [Địa chỉ IP hiện tại]                    │
│    • Run In App: TẮT (màu xám)                           │
└──────────────────────────────────────────────────────────┘
```

Cách bấm chi tiết từng hành động:
1. **Hành động 1:** Gõ tìm chữ **`IP`** → chọn **Lấy địa chỉ IP hiện tại (`Get Current IP Address`)**.
   - Bấm vào chữ màu xanh **`Bên ngoài` (`External`)** trên thẻ vừa thêm → đổi thành **`Cục bộ` (`Local`)** (giữ nguyên **IPv4**).
2. **Hành động 2:** Gõ tìm **`Scriptable`** → chọn **Run Script**.
   - Chạm chữ **`Script`** → chọn **`AutoLogNet`**.
   - Bấm mũi tên nhỏ **`>`** (hoặc **Hiển thị thêm / Show More**) bên cạnh tên `AutoLogNet` để mở thêm tùy chọn:
     - Chạm vào ô **`Parameter`** → ở thanh gợi ý ngay phía trên bàn phím, chạm vào biến **`Địa chỉ IP hiện tại` (`Current IP Address`)**.
     - Dòng **`Run In App`**: **gạt TẮT (sang màu xám)** để iPhone đăng nhập ngầm mà không tự bật app Scriptable lên giữa màn hình.
3. Bấm **Xong (`Done`)** ở góc trên bên phải. Vậy là hoàn tất!

---

## Mẹo giúp giữ Wi-Fi ổn định khi di chuyển giữa các phòng học

Vào **Cài đặt (`Settings`) → Wi-Fi → bấm biểu tượng `(i)`** bên cạnh `HCMUS-STUDENT` / `HCMUS-PUBLIC`:
- Chạm mục **Địa chỉ Wi-Fi riêng tư (`Private Wi-Fi Address`)** → đổi sang **Cố định (`Fixed`)** (hoặc Tắt).
  *(Tránh việc iPhone đổi MAC liên tục làm cổng trường đăng xuất bạn khi đổi điểm phát sóng).*

---

## Thêm Widget ra Màn hình chính (Tùy chọn, xem nhanh & bấm 1 chạm)

1. Nhấn giữ khoảng trống trên **Màn hình chính iPhone** cho đến khi các icon rung nhẹ → bấm dấu **`+`** (hoặc **Sửa → Thêm tiện ích**) ở góc trên trái.
2. Tìm **Scriptable** → chọn cỡ **Nhỏ** hoặc **Trung bình** → bấm **Thêm tiện ích (`Add Widget`)**.
3. Nhấn giữ vào ô Widget mới hiện ra → chọn **Sửa tiện ích (`Edit Widget`)**:
   - **Script:** `AutoLogNet`
   - **When Interacting:** `Run Script`

Widget sẽ hiện trạng thái gần nhất (`🟢 Đã kết nối mạng trường` / `🟠 Cần kiểm tra` / `⚪ Chờ mạng trường`). Chạm vào Widget bất cứ lúc nào để mở app và đăng nhập lại ngay.

---

## Hỏi đáp nhanh khi gặp lỗi

- **Tải file `.scriptable` xong bấm vào chỉ thấy toàn chữ code?**
  → Do iPhone đang xem trước file text. Hãy bấm biểu tượng **Chia sẻ `[↑]`** ở góc màn hình → chọn **Scriptable** → **Add to My Scripts**.
- **Vừa bắt Wi-Fi trường xong tự dưng màn hình nhảy vào app Scriptable?**
  → Mở lại Automation ở Bước 3B, bấm mũi tên **`>`** cạnh `AutoLogNet` và kiểm tra nút **Run In App** đã **gạt TẮT** chưa.
- **Lần đầu chạy Automation, iPhone hiện bảng hỏi *"Allow AutoLogNet to connect to 10.232.0.1..."*?**
  → Đây là cảnh báo quyền mạng nội bộ của iOS ở lần chạy đầu tiên. Bấm **Luôn cho phép (`Always Allow`)** 1 lần là từ sau tự chạy im lặng.

---

## Tự đóng gói & kiểm thử từ mã nguồn (macOS / Windows / Linux)

Yêu cầu Node.js `v20+` (không cần `npm install` thêm thư viện ngoài):

```bash
node ios/scripts/build-scriptable.mjs
node --test ios/test/*.test.mjs
```
