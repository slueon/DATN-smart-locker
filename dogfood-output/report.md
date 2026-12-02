# Dogfood QA Report — DATN-smart-locker

**Target:** http://localhost:5173 (React 19 + Vite) · http://localhost:8080 (Spring Boot 4)
**Date:** 2026-11-26
**Scope:** Toàn bộ ứng dụng web 3 vai trò (Khách / Shipper / Admin) + API backend + kiểm tra responsive
**Tester:** Hermes Agent (exploratory QA tự động, theo skill `dogfood`)
**Dữ liệu test:** CSDL `smart_locker_db` thật, 10 tủ / 20 ngăn / 5 tài khoản. MQTT qua `ssl://broker.emqx.io:8883`.

---

## Executive Summary

| Mức độ | Số lượng |
|--------|----------|
| 🔴 Critical | 2 |
| 🟠 High | 7 |
| 🟡 Medium | 6 |
| 🔵 Low | 4 |
| **Tổng** | **19** |

> **Cập nhật 2026-11-27:** Phần 1 ghi 14 bug. Phần 2 (test các mục còn thiếu) tìm thêm **5 bug**
> — trong đó Issue #15 là lỗi chặn hoàn toàn luồng thu hồi hàng quá hạn. Xem "PHẦN 2" ở cuối báo cáo.

**Đánh giá tổng thể:** Luồng nghiệp vụ cốt lõi (đăng nhập, phân quyền, đặt trước ngăn, nạp hàng qua MQTT, nhận hàng OTP/QR) hoạt động đúng và phần bảo mật phân vai trò rất tốt. Tuy nhiên có **2 lỗi nghiêm trọng**: màn hình Admin **báo cấp tài khoản thành công giả** khi backend từ chối, và **layout mobile bị vỡ hoàn toàn** do sidebar chiếm 66% màn hình mà không có menu hamburger.

---

## Issues

### Issue #1: Admin báo "cấp tài khoản thành công" giả khi backend từ chối — tạo user ma trong UI

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Category** | Functional |
| **URL** | http://localhost:5173 → Admin → tab "Người dùng" |

**Description:**
Khối `catch` trong `AdminTab.jsx:281-295` **giả lập thành công** thay vì báo lỗi. Backend đúng đắn từ chối username trùng (`400: Tên đăng nhập 'admin' đã tồn tại!`), nhưng frontend lại:
1. Chèn một user ma vào state cục bộ (`id: users.length + 1`)
2. Hiển thị thông báo "Đã cấp tài khoản SHIPPER cho '...' thành công!"
3. Tăng bộ đếm từ 5 → 7 (không chỉ 6, mà +2 do bấm 2 lần)

CSDL **không hề thay đổi** — quản trị viên tưởng đã tạo được tài khoản nhưng nhân viên mới không thể đăng nhập.

**Steps to Reproduce:**
1. Đăng nhập `admin` / `admin123`
2. Vào tab **Người dùng**
3. Nhập: Họ tên `Trùng Tên QA`, SĐT `0912345678`, Tên đăng nhập `admin` (đã tồn tại), Mật khẩu `matkhau123`
4. Bấm **Xác nhận cấp tài khoản**

**Expected Behavior:**
Hiện lỗi màu đỏ "Tên đăng nhập 'admin' đã tồn tại!", giữ nguyên dữ liệu form, **không** thêm dòng nào vào danh sách.

**Actual Behavior:**
- Thông báo xanh: "Đã cấp tài khoản SHIPPER cho 'Trùng Tên QA' thành công!"
- Danh sách tăng lên 7 người, có 2 dòng cùng `username = admin`
- CSDL vẫn chỉ 5 user (`select count(*) from users` → 5)
- Console: `Encountered two children with the same key, 6` (lỗi React do trùng key)

**Screenshot:**
MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\issue-critical-fake-user-create.png

**Console Errors:**
```
Encountered two children with the same key, `%s`. Keys should be unique so that
components maintain their identity across updates. Non-unique keys may cause
children to be duplicated and/or omitted — the behavior is unsupported and could
change in a future version. 6
```

**Gợi ý sửa:** Xoá toàn bộ nhánh `catch` giả lập; thay bằng `setUserMsg({ text: err?.response?.data?.message || 'Cấp tài khoản thất bại!', type: 'error' })`.

---

### Issue #2: Layout mobile vỡ hoàn toàn — sidebar chiếm 66% màn hình, không có menu hamburger

| Field | Value |
|-------|-------|
| **Severity** | 🔴 Critical |
| **Category** | Visual / UX |
| **URL** | http://localhost:5173 (mọi vai trò, viewport 390px) |

**Description:**
`Sidebar.jsx:114` đặt cứng `w-64` (256px) không có breakpoint responsive. Trên màn 390px, sidebar chiếm **256px = 66%**, chỉ còn **134px** cho nội dung chính. Không có nút hamburger, không có overlay drawer.

**Steps to Reproduce:**
1. Mở DevTools → chế độ responsive → 390 × 844 (iPhone 12/13/14)
2. Đăng nhập bất kỳ vai trò nào

**Expected Behavior:**
Sidebar ẩn vào drawer, có nút hamburger ở header; nội dung chiếm toàn bộ chiều rộng.

**Actual Behavior:**
- Sidebar luôn hiện, chiếm 66% viewport
- Tiêu đề header bị cắt ("Cổng ..."), nhãn KPI xuống dòng từng chữ
- Nút "Xem mã QR định danh" bị cắt và đè lên card xác thực
- Không có `overflow-x`, nên nội dung bị nén thay vì cuộn ngang

**Screenshot:**
MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\mobile-shipper.png

MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\mobile-customer-map.png

**Số đo thực tế:**
```
viewport       = 390px
aside.width    = 256px  (66%)
main.width     = 134px
hamburger      = 0 nút
```
Sau khi bấm nút "Thu gọn sidebar" thủ công: `aside = 80px (21%)` — chứng tỏ có cơ chế thu gọn nhưng **không tự kích hoạt theo breakpoint**.

---

### Issue #3: Tạo đơn với `totalAmount` âm — đơn −999.999 đ được ghi nhận và đánh dấu PAID

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Functional / Security |
| **URL** | `POST http://localhost:8080/api/orders/checkout` |

**Description:**
`OrderService.createOrder()` (dòng 74) chỉ fallback về `BigDecimal.ZERO` khi `totalAmount == null`, **không kiểm tra số âm**. Ngoài ra `paymentStatus` lấy thẳng từ client, mặc định `PAID`.

**Steps to Reproduce:**
```bash
curl -X POST http://localhost:8080/api/orders/checkout \
  -H "Authorization: Bearer <ADMIN_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{"customerName":"X","customerPhone":"0332318141","deliveryType":"LOCKER",
       "lockerId":"LOCKER_HN_02","productName":"Test","totalAmount":-999999}'
```

**Expected Behavior:**
`400` — "Tổng tiền đơn hàng không hợp lệ" (phải ≥ 0).

**Actual Behavior:**
`200 {"success":true,"message":"Đặt hàng thành công!"}`. Ghi vào CSDL:
```
order_id      total_amount   payment_status
ORD-00C9FD2C   -999999.00     PAID
```

**Gợi ý sửa:** Thêm `if (totalAmount.signum() < 0) throw new IllegalArgumentException("Tổng tiền không hợp lệ!");` và **không** cho client quyết định `paymentStatus`.

---

### Issue #4: Bảng "Ngăn trống" không cập nhật sau khi đặt trước — nói 2 trong khi chỉ còn 1

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Functional |
| **URL** | http://localhost:5173 → Shipper → "Cổng Shipper & Nạp tủ" |

**Description:**
Sau khi chốt tủ (ngăn #1 → `RESERVED`), nhãn `${reserveCompartments.length} ngăn trống` (`ShipperTab.jsx:1587`) vẫn hiện **"2 ngăn trống"** trong khi sơ đồ ngay bên cạnh hiện **#1 = "Đã Đặt Trước"**. Nguyên nhân: `loadReserveCompartments` lọc theo `activeOrder?.compartmentIndex` — nhưng `activeOrder` trong closure còn là giá trị **cũ** (chưa có `compartmentIndex`), nên ngăn `RESERVED` bị loại khỏi danh sách một cách không nhất quán, hoặc danh sách không được nạp lại với giá trị mới.

**Steps to Reproduce:**
1. Đăng nhập `shipper` / `shipper123`
2. Bấm **+ Thêm đơn** để tạo đơn PENDING
3. Bấm **Đổi tủ** → chọn "Tủ Giao Nhận Đại Học Hà Nội (HANU)" → **Xác nhận chốt tủ**
4. Đọc nhãn "N ngăn trống" ở panel "ĐẶT TRƯỚC NGĂN TỦ" và so với sơ đồ cảm biến

**Expected Behavior:**
Nhãn phải là **"1 ngăn trống"** (chỉ còn #2).

**Actual Behavior:**
Nhãn hiện **"2 ngăn trống"**, trong khi sơ đồ hiện `#1 Đã Đặt Trước`, `#2 Ngăn Trống`, và CSDL là `1 RESERVED + 1 EMPTY`.

**Screenshot:**
MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\issue-reserve-count-stale.png

---

### Issue #5: Thẻ đơn PENDING hiển thị "Ngăn #" trống (không có số)

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Visual / Content |
| **URL** | http://localhost:5173 → Shipper → danh sách "HÀNG CHỜ NẠP" |

**Description:**
`ShipperTab.jsx:1365` render `Ngăn #{ord.compartmentIndex}` không có guard. Với đơn `PENDING` chưa gán ngăn, `compartmentIndex` là `null` → hiện ra chuỗi **"Ngăn #"** trơ trọi, trông như lỗi dữ liệu.

Cùng file, dòng 716 đã có guard đúng (`data?.compartmentIndex ? ' · Ngăn #...' : ''`) — chứng tỏ tác giả biết vấn đề nhưng bỏ sót chỗ này.

**Steps to Reproduce:**
1. Đăng nhập shipper
2. Bấm **+ Thêm đơn** (tạo đơn PENDING chưa có ngăn)
3. Xem thẻ đơn ở cột trái

**Expected Behavior:**
Ẩn hẳn nhãn, hoặc hiện "Chưa gán ngăn".

**Actual Behavior:**
Hiện "Ngăn #" với số trống.

**Gợi ý sửa:**
```jsx
{ord.compartmentIndex ? `Ngăn #${ord.compartmentIndex}` : 'Chưa gán ngăn'}
```

---

### Issue #6: Sơ đồ ngăn ở màn "Thu hồi hàng quá hạn" hiển thị sai — đơn quá hạn nhưng ngăn báo "Trống / 0.00 kg"

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Functional / Visual |
| **URL** | http://localhost:5173 → Shipper → "Thu hồi hàng quá hạn" |

**Description:**
`ShipperRecallTab.jsx:1016-1023` truyền `<LockerCabinetVisualizer>` **không có prop `compartments`**. Component này (`LockerCabinetVisualizer.jsx:56`) rơi về `defaultSlots` — hai ngăn gõ cứng `status: 'AVAILABLE', weight: 0.0`.

Hệ quả: màn hình thu hồi hiện đơn "Quá hạn 24h" (CSDL: `OCCUPIED`, `current_weight = 2500g`) nhưng sơ đồ bên cạnh ghi **"Ngăn Trống" + "0.00 kg"**. Đây là màn hình mà shipper dùng để quyết định mở cửa lấy hàng — thông tin sai gây nhầm lẫn trực tiếp.

**Steps to Reproduce:**
1. Đăng nhập shipper → tab **Thu hồi hàng quá hạn**
2. Bấm **Thêm đơn quá hạn** → **Tạo đơn**
3. Chọn đơn vừa tạo → so sánh thông tin đơn với sơ đồ ngăn

**Expected Behavior:**
Sơ đồ hiện `Ngăn #2 — Đang Có Hàng — 2.50 kg` (giống màn hình khách đang hiển thị đúng).

**Actual Behavior:**
Sơ đồ hiện `Ngăn #2 — Ngăn Trống — 0.00 kg`.

**Screenshot:**
MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\shipper-recall.png

---

### Issue #7: Header "IP:" hiển thị rỗng — API không trả trường `ipAddress`

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Content |
| **URL** | http://localhost:5173 → Admin → "Sơ đồ ngăn" |

**Description:**
`AdminTab.jsx:658` render `IP: {locker.ipAddress}`. Trường `ipAddress` **chỉ tồn tại trong dữ liệu localStorage giả** (`store.js:39-175`), **không có** trong entity `Locker`/`DTO` phía backend.

Xác nhận bằng API thật:
```
GET /api/lockers → data[0] = {address, connectionStatus, createdAt, isVirtual,
  lastHeartbeat, latitude, lockerId, longitude, name, totalCompartments, updatedAt}
```
→ Không có `ipAddress`. Kết quả DOM: 10 span có `innerText === "IP:"` (trống sau dấu hai chấm).

**Steps to Reproduce:**
1. Đăng nhập admin → tab **Sơ đồ ngăn**
2. Đọc dòng thông tin dưới tên tủ

**Expected Behavior:**
Hiện IP thật, hoặc ẩn hẳn nhãn nếu không có dữ liệu.

**Actual Behavior:**
Hiện `IP: •` — dấu hai chấm trơ trọi.

**Gợi ý sửa:** Bỏ `IP: {locker.ipAddress}` hoặc `{locker.ipAddress && <span>IP: {locker.ipAddress}</span>}`.

---

### Issue #8: Nhãn KPI "Hạ tầng Tủ & Ngăn" bị wrap 2 dòng ở desktop 1440px

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Visual |
| **URL** | http://localhost:5173 → Admin → "Tổng quan" |

**Description:**
Giá trị KPI là `text-3xl` (30px) trong grid 4 cột, card rộng 217px. Chuỗi `10 Trạm / 20 Ngăn` cần 2 dòng (`line-height: 36px`, chiều cao thực 72px), khiến card này **cao hơn 3 card còn lại** (172px vs 21px cho label) và phá vỡ nhịp grid.

**Steps to Reproduce:**
1. Đăng nhập admin → tab Tổng quan
2. Nhìn card KPI thứ 2

**Expected Behavior:**
Bốn card cao đều nhau, giá trị gọn 1 dòng.

**Actual Behavior:**
`10 Trạm / 20` xuống dòng `Ngăn`; card cao hơn các card khác.

**Số đo:**
```
font-size: 30px, line-height: 36px
parent height: 72px  → 2 dòng
```

---

### Issue #9: Bộ lọc "Tất cả" ẩn 4 đơn CANCELLED nhưng KPI "Tổng bưu kiện" vẫn đếm chúng

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | UX / Content |
| **URL** | http://localhost:5173 → Khách hàng → "Bưu kiện của tôi" |

**Description:**
Hai nguồn số liệu không khớp:
- KPI `Tổng bưu kiện = orders.length` = **7** (`CustomerPickupTab.jsx:982`)
- Tab "Tất cả" = `filteredOrders` = **3**, vì `filteredOrders` ẩn `CANCELLED` (dòng 494)

Việc ẩn đơn huỷ khỏi tab "Tất cả" là **chủ ý** (có comment), nhưng KPI lại dùng mảng chưa lọc → khách thấy "Tổng 7" mà chỉ đếm được 3 đơn.

**Steps to Reproduce:**
1. Đăng nhập `nguyenvana` / `123456` (có 4 đơn CANCELLED)
2. So số "TỔNG BƯU KIỆN" với số trong "DANH SÁCH ĐƠN (n)"

**Expected Behavior:**
Hai số khớp nhau (đều 3), hoặc KPI ghi rõ "7 tổng / 3 hiển thị".

**Actual Behavior:**
`TỔNG BƯU KIỆN = 7` nhưng `DANH SÁCH ĐƠN (3)`.

**Số đo:**
```
API /api/orders/by-phone → total = 7
  {OVERDUE:1, DEPOSITED:1, CANCELLED:4, COMPLETED:1}
Tab "Tất cả"           → 3
Tab "Đơn đã huỷ"       → 4
```

---

### Issue #10: API trả `400` thay vì `404` khi không tìm thấy đơn hàng

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Functional / API |
| **URL** | `GET /api/orders/{orderId}` |

**Description:**
`OrderService.java:200` ném `RuntimeException` trần thay vì `ResourceNotFoundException`. `GlobalExceptionHandler` ánh xạ `RuntimeException → 400`, nên "không tìm thấy" bị trả về `400 Bad Request` — client không phân biệt được với "request sai cú pháp".

Ngoài ra `OrderController.getOrderById` còn bọc `try/catch (Exception e) → badRequest` (dòng 63-67), **ghi đè** cả `BusinessException → 409` mà advice đã thiết lập đúng.

**Steps to Reproduce:**
```bash
curl -H "Authorization: Bearer <TOKEN>" http://localhost:8080/api/orders/ORD-NOTEXIST
```

**Expected Behavior:**
`404 {"success":false,"message":"Không tìm thấy đơn hàng: ORD-NOTEXIST"}`

**Actual Behavior:**
`400` cùng nội dung message.

**Gợi ý sửa:** Đổi sang `ResourceNotFoundException`, và bỏ `try/catch` ở controller (đúng tinh thần comment GĐ10 ngay trên `checkout`).

---

### Issue #11: Login với `username` null rò rỉ thông báo lỗi nội bộ kiểu Java

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Security / UX |
| **URL** | `POST /api/auth/login` |

**Description:**
Khi body thiếu `username`, backend trả nguyên văn exception của JVM lộ chi tiết implementation:

```json
{"success":false,"message":"Cannot invoke \"String.trim()\" because the return value of
 \"com.ptit.smartlocker.dto.AuthDTO$LoginRequest.getUsername()\" is null","data":null}
```

**Steps to Reproduce:**
```bash
curl -X POST http://localhost:8080/api/auth/login \
  -H "Content-Type: application/json" -d '{}'
```

**Expected Behavior:**
`400` — "Vui lòng nhập tên đăng nhập và mật khẩu!"

**Actual Behavior:**
Thông báo NullPointerException thô, lộ tên package/class nội bộ.

---

### Issue #12: Tile bản đồ dùng endpoint Google Maps không chính thức (`mt{s}.google.com/vt`)

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Category** | Functional / Risk |
| **URL** | http://localhost:5173 → mọi màn có bản đồ |

**Description:**
`LockerMap.jsx:138-146` dùng `https://mt{s}.google.com/vt/lyrs=m&x={x}&y={y}&z={z}` — endpoint tile **không có tài liệu, không có API key**, vi phạm Điều khoản dịch vụ Google Maps và có thể bị chặn bất kỳ lúc nào. Có fallback sang OpenStreetMap DE khi `tileerror`, nhưng attribution vẫn ghi "© Google Maps".

**Steps to Reproduce:**
1. Mở bất kỳ màn hình có bản đồ
2. Xem attribution góc dưới phải

**Expected Behavior:**
Dùng tile OSM chính thức (`tile.openstreetmap.org`) như `ShipperRouteMap.jsx:344` đang làm đúng.

**Actual Behavior:**
Attribution "© Google Maps — Mạng Lưới Smart Locker PTIT" trên tile không chính thức.

---

### Issue #13: Bundle JS 709 KB không code-split — cảnh báo build

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Category** | Performance |
| **URL** | Build output |

**Description:**
`npm run build` cảnh báo chunk > 500 kB. Toàn bộ app (Leaflet + qrcode + toàn bộ 3 vai trò) nằm trong một bundle 709 KB (gzip 203 KB), dù mỗi phiên chỉ dùng 1 vai trò.

**Build output:**
```
dist/assets/index-BtYYO9Xm.js   708.64 kB │ gzip: 202.97 kB
(!) Some chunks are larger than 500 kB after minification.
```

**Gợi ý sửa:** `React.lazy()` cho `AdminTab` / `ShipperTab` / `CustomerPickupTab` / các component bản đồ.

---

### Issue #14: 108 cảnh báo lint, gồm 12 `no-unused-vars` và nhiều hook deps thiếu

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Category** | Code Quality |
| **URL** | `npm run lint` |

**Description:**
`npm run lint` (oxlint) ra **108 warning, 0 error**. Đáng chú ý:
- `ShipperTab.jsx:562, 815` — 2 hàm `handleProceedDepositStep`, `handleOpenDoorAndDeposit` **khai báo nhưng không dùng**. Comment tại dòng 1167 xác nhận `handleStartDepositProcess` "không được gọi ở đâu cả sau GĐ17" — dấu hiệu code chết từ refactor cũ.
- `CustomerPickupTab.jsx:482` — `catch (e)` không dùng `e`, nuốt lỗi im lặng.
- Nhiều `exhaustive-deps` thiếu dependency (rủi ro stale closure, có thể chính là nguyên nhân Issue #4).

---

## Issues Summary Table

| # | Tiêu đề | Mức | Phân loại | Vị trí |
|---|---------|-----|-----------|--------|
| 1 | Admin báo cấp tài khoản thành công giả, tạo user ma | 🔴 Critical | Functional | AdminTab.jsx:281 |
| 2 | Layout mobile vỡ — sidebar 66%, không hamburger | 🔴 Critical | Visual/UX | Sidebar.jsx:114 |
| 3 | `totalAmount` âm được chấp nhận, đánh dấu PAID | 🟠 High | Functional/Security | OrderService.java:74 |
| 4 | "N ngăn trống" không cập nhật sau khi đặt trước | 🟠 High | Functional | ShipperTab.jsx:1587 |
| 5 | Thẻ đơn PENDING hiện "Ngăn #" trống | 🟠 High | Visual | ShipperTab.jsx:1365 |
| 6 | Sơ đồ thu hồi sai: đơn quá hạn nhưng ngăn "Trống 0kg" | 🟠 High | Functional | ShipperRecallTab.jsx:1016 |
| 7 | Header "IP:" rỗng — API không trả `ipAddress` | 🟠 High | Content | AdminTab.jsx:658 |
| 8 | KPI "Hạ tầng Tủ & Ngăn" wrap 2 dòng ở desktop | 🟡 Medium | Visual | AdminTab.jsx:494 |
| 9 | KPI "Tổng bưu kiện" 7 vs danh sách 3 | 🟡 Medium | UX | CustomerPickupTab.jsx:982 |
| 10 | Trả 400 thay vì 404 cho đơn không tồn tại | 🟡 Medium | API | OrderService.java:200 |
| 11 | Login lộ message NullPointerException nội bộ | 🟡 Medium | Security/UX | AuthService |
| 12 | Tile bản đồ dùng endpoint Google không chính thức | 🔵 Low | Risk | LockerMap.jsx:138 |
| 13 | Bundle 709 KB không code-split | 🔵 Low | Performance | vite build |
| 14 | 108 warning lint, code chết + `catch` nuốt lỗi | 🔵 Low | Code Quality | toàn frontend |

---

## Testing Coverage

### Trang đã test
- ✅ Đăng nhập (login form, empty submit, sai mật khẩu, tài khoản mẫu)
- ✅ Đăng ký khách (validation mật khẩu < 6, SĐT sai định dạng, XSS trong họ tên)
- ✅ **Admin:** Tổng quan (KPI + danh sách trạm), Sơ đồ ngăn, Quá hạn, Người dùng, Lịch sử mở tủ, Bản đồ GIS
- ✅ **Shipper:** Cổng nạp tủ (4 KPI, stepper 5 bước, hàng chờ nạp, chọn tủ, đặt trước ngăn, sơ đồ cảm biến), Thu hồi quá hạn, Lộ trình giao hàng
- ✅ **Khách hàng:** Bưu kiện của tôi (4 KPI, QR nhận hàng, OTP modal, sơ đồ ngăn, lịch sử đơn + 5 bộ lọc), Bản đồ mạng lưới tủ
- ✅ Modal QR shipper, modal QR nhận hàng, modal OTP
- ✅ Responsive 390px (login, shipper, customer map) + 1440px desktop

### Chức năng đã test
- ✅ **Phân quyền 3 vai trò:** customer gọi `/api/auth/users`, `/unlock`, `/shipper/overdue-orders` → đều `403`; không token → `401`
- ✅ **Chống IDOR:** `GET /api/orders/by-phone?phone=<SĐT người khác>` → `403`
- ✅ **Không lộ secret:** `qrToken`/`otpCode` trả `null` trong danh sách shipper và by-phone
- ✅ **Toàn bộ luồng nạp hàng qua MQTT thật:** publish `qr/shipper` → `verified/shipper=1`; publish `qr/order` → `verified/order=1` + `locker/open=0,deposit`; publish `compartment/1/status` (`has_item:1, weight:2500`) → ngăn `OCCUPIED`; publish `compartment/1/event` (`deposit_success`) → đơn `DEPOSITED`, `expiry_deadline` = 00:00 ngày kế
- ✅ Đếm ngăn trống khớp CSDL trên bản đồ GIS (18/20 chính xác)
- ✅ Search bản đồ: chuỗi rác → empty state đúng; `<script>alert(1)</script>` → escape an toàn, không XSS
- ✅ Reserve ngăn đã OCCUPIED → `403` đúng
- ✅ Huỷ đặt trước, đổi tủ (rollback khi tủ mới hết ngăn)

### Chưa test / Ngoài phạm vi
- ❌ **OTP 5 lần sai → khoá mã:** không test được qua UI vì endpoint yêu cầu token CUSTOMER, trong khi tài khoản test không sở hữu đơn DEPOSITED đang có (mọi lần gọi đều `403`). Cần test bằng phiên của `nguyenvana`.
- ❌ **Thu hồi hàng hoàn tất 4 bước:** cần quét QR tại tủ + xác nhận phần cứng qua MQTT; chỉ test được đến bước "chờ xác thực tại tủ".
- ❌ **Bảo trì tủ/ngăn:** chưa test nút bật/tắt bảo trì.
- ❌ **Mở khoá khẩn cấp (Admin force unlock):** chưa bấm để tránh mở tủ thật.
- ❌ **Quên mật khẩu:** link có trong UI nhưng chưa test luồng.
- ❌ **Trình duyệt khác / Safari, Firefox:** chỉ test Chromium.

### Blockers
- Tab trình duyệt bị reset về `about:blank` vài lần (gateway restart) → phải khôi phục phiên bằng cách đăng nhập lại; không ảnh hưởng kết quả cuối.
- Vite + backend bị dừng khi gateway restart giữa phiên → khởi động lại bằng `node scripts/devctl.mjs up`.

---

## Notes

### Điểm mạnh ghi nhận
1. **Phân quyền backend rất chắc.** Toàn bộ 6 phép thử cross-role đều trả đúng `403`/`401`; chống IDOR ở `by-phone` và `getOrderById` hoạt động đúng; danh sách không bao giờ trả `qrToken`/`otpCode`.
2. **Luồng MQTT khớp hợp đồng.** Topic, payload, chuyển đổi `compartment` 0-based (lệnh mở) vs 1-based (status/event) đều đúng như `MQTT_GUIDE.md`. Đơn chuyển `DEPOSITED` và tính `expiry_deadline` = 24h00 ngày hôm sau chính xác.
3. **Validation form phía client tốt.** Mật khẩu < 6 ký tự, SĐT sai định dạng, form rỗng — đều có message tiếng Việt rõ ràng.
4. **Empty state được xử lý.** "Đã nạp hết hàng!", "Chưa có bưu kiện nào về tủ", "Không tìm thấy trạm tủ phù hợp" — đều hiển thị đúng thay vì màn trắng.
5. **XSS được chặn.** Input `<script>alert(1)</script>` hiển thị nguyên văn, không thực thi.

### Ưu tiên khắc phục đề xuất
1. **Issue #1** (user ma) — sửa 15 dòng, ảnh hưởng trực tiếp nghiệp vụ cấp tài khoản.
2. **Issue #2** (mobile) — thêm `lg:w-64 w-0` + drawer, hoặc tối thiểu `overflow-x-auto`.
3. **Issue #3** (tiền âm) — chặn ở service trước khi bảo vệ đồ án.
4. **Issue #4, #5, #6, #7** — đều là lỗi hiển thị nhỏ nhưng xuất hiện trên màn hình demo, dễ bị hỏi khi bảo vệ.

### Ghi chú về môi trường
- Dữ liệu test đã tạo trong CSDL: `ORD-6E3EF068` (DEPOSITED), `ORD-651C1EF2` (OVERDUE), `ORD-D9859A51` (PENDING, RESERVED ngăn #1 HN_02). Đơn `-999999` đã được xoá sau khi xác minh Issue #3.
- Ngăn #1 + #2 của `LOCKER_HN_01` hiện `OCCUPIED`; ngăn #1 `LOCKER_HN_02` hiện `RESERVED`.

---

# PHẦN 2 — Test tiếp các mục còn thiếu (2026-11-27)

Phần này bổ sung 5 lỗi mới tìm được khi test các mục đã ghi "chưa test" ở Phần 1.
Tổng toàn bộ: **19 bug** (🔴 2 · 🟠 7 · 🟡 6 · 🔵 4).

---

### Issue #15: Mở modal xem mã QR của chính mình làm MẤT hiệu lực xác thực tại tủ

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Functional |
| **URL** | `POST /api/shipper/token/generate` + tab "Thu hồi hàng quá hạn" |

**Description:**
`ShipperService.java:193` — mỗi lần gọi `generateDynamicToken`, hệ thống **reset `isVerified = false` và `lockerId = null`** trên token của shipper. Nhưng frontend gọi endpoint này mỗi khi shipper mở modal "Mã QR định danh" **hoặc mỗi lần trang tải lại**.

Hệ quả: shipper đã quét QR thành công tại tủ, sau đó chỉ cần bấm "Xem mã QR định danh" (hoặc F5) là **mất quyền thao tác tại tủ** — nút "Mở Cửa Ngăn" báo `400 Mã QR Shipper chưa được quét xác thực tại trạm tủ!` dù UI vẫn hiện "Đã xác thực shipper".

Đây là lỗi **chặn hoàn toàn luồng thu hồi hàng quá hạn** trong thực tế: shipper cần xem QR thì mất xác thực, mà không xem thì không được hướng dẫn.

**Steps to Reproduce (đã kiểm chứng từng bước bằng SQL):**
```bash
# 1. Quét QR tại tủ (MQTT)
node scripts/mqtt-probe.mjs shipper "SHIP-e708be47-..." --locker=Tu_1
# → DB: token_id=142, is_verified=1, locker_id=LOCKER_HN_01

# 2. Mở modal "Xem mã QR định danh" trên web (hoặc F5)
curl -X POST .../api/shipper/token/generate -d '{"lockerId":"LOCKER_HN_01"}'
# → DB: token_id=142, is_verified=0, locker_id=NULL   ← MẤT XÁC THỰC

# 3. Bấm "Mở Cửa Ngăn #2"
curl -X POST ".../api/shipper/recall-overdue/open?orderId=ORD-651C1EF2&dynamicToken=SHIP-e708be47-..."
# → 400 {"message":"Mã QR Shipper chưa được quét xác thực tại trạm tủ!"}
```

**Expected Behavior:**
Xem lại mã QR của mình **không** được làm mất phiên xác thực đang mở. Chỉ `verifyDynamicToken` (quét tại tủ) mới được đổi `isVerified`.

**Actual Behavior:**
`generateDynamicToken` xoá `isVerified` + `lockerId` mỗi lần gọi → mất phiên.

**Gợi ý sửa:** Chỉ reset phiên khi thực sự cần mở phiên mới (ví dụ có tham số `?newSession=true`), hoặc tách endpoint `GET /api/shipper/token/current` (chỉ đọc, không đổi state) cho modal hiển thị QR. Hiện tại dòng 193-194 đang phá phiên đang dùng.

---

### Issue #16: UI hiện "Đã xác thực shipper" nhưng thao tác bị từ chối — trạng thái flapping

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | UX / Functional |
| **URL** | http://localhost:5173 → Shipper → "Thu hồi hàng quá hạn" |

**Description:**
Hai nguồn trạng thái không đồng bộ:
- UI: `shipperVerified` bật khi nhận sự kiện Kiosk `SHIPPER_VERIFIED` (một lần), **không bao giờ tự tắt** trừ khi đổi đơn.
- Backend: kiểm `is_verified` của token **hiện tại** — có thể đã bị reset (xem Issue #15).

Kết quả quan sát được: panel hiện "Đã xác thực shipper" + nút "Mở Cửa Ngăn #2" sáng, nhưng bấm vào thì hiện "Vui lòng quét mã QR xác thực danh tính Shipper trước khi gửi hàng!".

Sau đó, khi polling `kiosk-events?after=6` trả `events:[]`, cờ `shipperVerified` bị tắt và **nút biến mất** — nhưng câu "Đã xác thực" có lúc vẫn còn, tuỳ thời điểm chụp.

**Steps to Reproduce:**
1. Shipper đã quét QR tại tủ (is_verified=1)
2. Mở modal xem mã QR (làm reset, xem Issue #15)
3. Đóng modal → panel vẫn ghi "Đã xác thực shipper"
4. Bấm "Mở Cửa Ngăn #2" → lỗi 400

**Expected Behavior:**
Khi backend từ chối quyền, UI phải hiện rõ "Chưa xác thực" và ẩn nút; hoặc tốt hơn, `openForRecall` phải dùng endpoint đọc trạng thái thật thay vì tin sự kiện một lần.

**Actual Behavior:**
UI nói đã xác thực → API từ chối → shipper không biết tin bên nào.

**Gợi ý sửa:** Gọi `GET /api/shipper/token/current` (cần thêm) khi mount và sau mỗi thao tác để đồng bộ `shipperVerified` theo `is_verified` thật.

---

### Issue #17: Link "Quên mật khẩu?" không có chức năng — không handler, không endpoint

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Functional / UX |
| **URL** | http://localhost:5173 (trang đăng nhập) |

**Description:**
`LoginPage.jsx:209-211` render:
```jsx
<span className="text-[11px] text-blue-600 hover:underline cursor-pointer font-semibold">
  Quên mật khẩu?
</span>
```
Không có `onClick`, không có route, và backend **không có endpoint nào** liên quan (`grep -rn "forgot\|reset-password\|resetPassword"` trên toàn bộ `src/main/java` → 0 kết quả).

Nhưng CSS `cursor-pointer` + `hover:underline` khiến người dùng chắc chắn đây là link bấm được.

**Steps to Reproduce:**
1. Mở http://localhost:5173
2. Bấm "Quên mật khẩu?"

**Expected Behavior:**
Mở luồng đặt lại mật khẩu (OTP qua SMS/email), hoặc nếu chưa hỗ trợ thì **ẩn hẳn** link.

**Actual Behavior:**
Không có phản ứng gì. Người dùng mất quyền truy cập sẽ không có đường khôi phục.

**Gợi ý sửa:** Ẩn span này, hoặc đổi thành text tĩnh "Liên hệ quản trị viên để đặt lại mật khẩu".

---

### Issue #18: Nhật ký bảo trì hiển thị "Ngăn #3" khi khoá ngăn #1 (dùng sai khoá ngoại làm số ngăn)

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Content |
| **URL** | http://localhost:5173 → Admin → Bản đồ GIS → chi tiết trạm → "NHẬT KÝ BẢO TRÌ" |

**Description:**
`LockerNetworkMapTab.jsx:1321` render:
```jsx
{m.compartmentId != null ? `Ngăn #${m.compartmentId}` : 'Toàn tủ'}
```
`m.compartmentId` là **khoá ngoại `compartment_id`** (PK của bảng `compartments`), không phải số ngăn `comp_index`.

Bằng chứng: khoá ngăn **#1** của `LOCKER_HN_02` (có `compartment_id = 3`, `comp_index = 1`), nhật ký ghi **"Ngăn #3"**.

**Steps to Reproduce:**
1. Admin → Bản đồ GIS → chi tiết `LOCKER_HN_02`
2. Bấm "Bảo trì" ở ngăn #1 → Xác nhận
3. Xem bảng "NHẬT KÝ BẢO TRÌ"

**Expected Behavior:**
"Ngăn #1"

**Actual Behavior:**
"Ngăn #3"

**Bằng chứng SQL:**
```
compartments:  compartment_id=3, locker_id=LOCKER_HN_02, comp_index=1, status=OUT_OF_SERVICE
locker_maintenance_logs: compartment_id=3, action=LOCK, reason_code=GIA_CO
UI: "11:21:12 27/11/2026 | Ngăn #3 | Khoá GIA_CO | admin"
```

**Gợi ý sửa:** Backend trả kèm `compIndex` trong log, hoặc frontend join với danh sách ngăn để map `compartment_id → comp_index`.

---

### Issue #19: Khoá chống dò OTP theo TRẠM — một khách nhập sai 5 lần khoá cả trạm của mọi người

| Field | Value |
|-------|-------|
| **Severity** | 🟡 Medium |
| **Category** | Security / Availability |
| **URL** | `POST /api/pickup/verify` |

**Description:**
`PickupService.java:77` giữ `Map<String, LockerFailureTracker> lockerFailureMap` **khoá theo `lockerId`**, không phân biệt người dùng. Bất kỳ khách nào (đã đăng nhập) nhập sai 5 lần tại một trạm sẽ **chặn tất cả khách khác** đến lấy hàng tại trạm đó trong 2 phút.

Thêm nữa, sau khi hết 2 phút, `tracker.failures` **không được reset về 0** (`recordLockerFailure` chỉ kiểm `failures >= 5`), nên **một lần nhập sai tiếp theo khoá lại ngay lập tức**, mãi mãi.

**Steps to Reproduce:**
```bash
# nguyenvana nhập sai 5 lần tại LOCKER_HN_01
for i in 1 2 3 4 5; do
  curl -X POST .../api/pickup/verify -d '{"lockerId":"LOCKER_HN_01","code":"00000'$i'"}'
done
# → 409 "Mã OTP/QR không chính xác"

# qviet (khách KHÁC) nhận đồ hợp lệ tại CÙNG trạm
curl -X POST .../api/pickup/verify -H "Bearer <qviet>" -d '{"lockerId":"LOCKER_HN_01","code":"111111"}'
# → 409 "Trạm tủ đang tạm khóa thao tác nhận đồ... Vui lòng thử lại sau 110 giây!"
```

**Expected Behavior:**
Bộ đếm phải theo **cặp (khách, trạm)** hoặc theo SĐT, để kẻ phá chỉ tự khoá mình. Bộ đếm phải reset khi `lockoutUntil` trôi qua.

**Actual Behavior:**
- Khoá chéo: người khác bị chặn
- Không reset: sau khi hết hạn, một lần sai = khoá tiếp 2 phút (đã kiểm chứng: 1 sai sau khi hết khoá → "thử lại sau 105 giây")

**Ghi chú:** Đây là đánh đổi có chủ ý (comment ghi "cấp trạm tủ"), nhưng rủi ro DoS từ người dùng đã đăng nhập chưa được ghi trong `docs/GIOI-HAN-BAOMAT.md`.

**Gợi ý sửa:**
```java
// reset khi hết hạn
if (tracker != null && tracker.lockoutUntil != null && !LocalDateTime.now().isBefore(tracker.lockoutUntil)) {
    tracker.failures = 0; tracker.lockoutUntil = null;
}
```
và đổi khoá map thành `lockerId + "|" + phone`.

---

## Bổ sung: các mục "chưa test" nay đã test

| Mục | Kết quả |
|---|---|
| Khoá OTP sau 5 lần sai | ✅ Hoạt động (khoá 2 phút, đếm ngược chính xác) — nhưng xem Issue #19 |
| OTP hết hạn sau 5 phút | ✅ Hoạt động (mã cũ trả "không chính xác hoặc đã hết hạn") |
| Nhận hàng bằng OTP thành công | ✅ `200` + `"Ngăn tủ số 1 đang được mở"` + `relayPin: 18`; đơn chuyển `PICKUP_OPENED` |
| Bảo trì 1 ngăn | ✅ Hoạt động, 2 bước xác nhận, ngăn → `OUT_OF_SERVICE` — nhưng xem Issue #18 |
| Bảo trì toàn tủ | ✅ Hoạt động, chặn khi còn đơn PENDING (`409` + danh sách mã đơn), publish MQTT |
| Tủ đang bảo trì từ chối đơn mới | ✅ `409 "Tủ ... đang bảo trì, vui lòng chọn tủ khác"` |
| Mở khoá khẩn cấp (force unlock) | ✅ 2 bước + cảnh báo rõ ràng; ngăn → `EMPTY` |
| Thu hồi 4 bước | ⚠️ Bước 1-2 OK (quét QR → `SHIPPER_VERIFIED`); bước 3 **BỊ CHẶN** bởi Issue #15/#16 |
| Quên mật khẩu | ❌ Không có chức năng — xem Issue #17 |

### Đã test bổ sung sau khi ghi Issue #15

Sau khi xác định nguyên nhân Issue #15, tôi test lại **toàn bộ luồng thu hồi và nhận hàng** theo đường KHÔNG gọi `token/generate`:

| Bước | Kết quả |
|---|---|
| Thu hồi bước 3 — Mở cửa ngăn | ✅ `200 "Đã gửi lệnh mở cửa ngăn để thu hồi bưu kiện ORD-651C1EF2!"` |
| Thu hồi bước 4 — Chốt thu hồi | ✅ `200 "Thu hồi bưu kiện ORD-651C1EF2 về kho bãi thành công!"`; đơn → `COMPLETED`, ngăn → `EMPTY` |
| Nhận hàng → `COMPLETED` | ✅ Publish `pickup_success` → đơn `DEPOSITED` → `COMPLETED`, ngăn → `EMPTY` |

→ **Kết luận:** nghiệp vụ backend đúng. Lỗi nằm ở frontend gọi `token/generate` quá thường xuyên (Issue #15), không phải ở luồng thu hồi.

### Vẫn chưa test được
- **Trình duyệt khác** (Safari/Firefox): chỉ test Chromium.
- **Tủ thật (ESP32)**: mọi bản tin MQTT đều phát giả lập qua `mqtt-probe.mjs`.

### Trạng thái dữ liệu sau khi kết thúc test
Toàn bộ đơn test đã chốt, CSDL sạch:
```
ORD-6E3EF068  COMPLETED   (nạp → khách nhận)
ORD-651C1EF2  COMPLETED   (quá hạn → shipper thu hồi)
ORD-D9859A51  CANCELLED   (hết hạn giữ chỗ)
LOCKER_HN_01: #1 EMPTY, #2 EMPTY
LOCKER_HN_02: #1 EMPTY, #2 EMPTY
lockers: HN_01 = ONLINE, HN_02 = ONLINE (không còn MAINTENANCE)
```
