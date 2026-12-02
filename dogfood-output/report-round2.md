# QA ROUND 2 — DATN-smart-locker (2026-11-28)

**Bối cảnh:** Codebase đã thay đổi đáng kể kể từ báo cáo trước (5 commit mới, gồm loạt fix gắn nhãn GĐ75 nhắm đúng các bug tôi đã báo). Vòng này **re-verify toàn bộ 19 bug cũ** + **tìm bug mới** ở các vùng chưa chạm.

**Môi trường:** backend `:8080` · frontend `:5173` · MySQL `smart_locker_db` · MQTT `ssl://broker.emqx.io:8883`
**HEAD:** `9f17585 feat(ui): bo hien thi va nhap tien tren moi trang`

---

## 1. Tổng hợp: 19 bug cũ nay ra sao

| # | Bug cũ | Trạng thái | Bằng chứng kiểm lại |
|---|--------|-----------|---------------------|
| 1 | Admin báo "cấp tài khoản thành công" giả | ✅ **ĐÃ SỬA** | `AdminTab.jsx` không còn nhánh `catch` tạo `newUser`; `grep "setUsers([newUser"` → 0 kết quả |
| 2 | Mobile vỡ, sidebar 66%, không hamburger | ✅ **ĐÃ SỬA** | @390px: `aside.x = -256` (drawer ẩn), `position: fixed`, `main.width = 390` (full), `scrollW = 390` (không tràn). Nút ☰ hoạt động: bấm → `aside.x = 0`; có overlay đóng drawer |
| 3 | `totalAmount` âm được nhận | ✅ **ĐÃ SỬA** | `OrderService.java:76` thêm `if (totalAmount.signum() < 0) throw`. Test: `-999999` → `400 "Giá trị đơn hàng không được là số âm!"` |
| 4 | "N ngăn trống" không cập nhật | ✅ **ĐÃ SỬA** | `ShipperTab.jsx:1265` đổi sang `reserveCompartments.filter(c => c.status === 'EMPTY').length` (đếm trạng thái thật, không dùng `length` của mảng đã lọc) |
| 5 | Thẻ PENDING hiện "Ngăn #" trống | ✅ **ĐÃ SỬA** | `ShipperTab.jsx:1186` có guard: `ord.compartmentIndex ? ' · Ngăn #…' : ''`, fallback `'Chưa đặt trước'` |
| 6 | Sơ đồ thu hồi báo "Trống/0kg" cho đơn có hàng | ✅ **ĐÃ SỬA** | `ShipperRecallTab.jsx:1031` nay truyền `compartments={recallCompartments}`; có state `recallCompartments` (dòng 72) map gram→kg |
| 7 | Header `IP:` rỗng | ❌ **CÒN** | `AdminTab.jsx:992` vẫn `IP: {locker.ipAddress}`; DOM @tab Sơ đồ ngăn: 4 span `innerText === "IP:"` |
| 8 | Xem QR của mình → mất xác thực tại tủ | ⚠️ **CHƯA SỬA (backend)** | `ShipperService.java:209-210` vẫn `setIsVerified(false); setLockerId(null)`; frontend vẫn gọi `token/generate` ở `ShipperTab:992` + `ShipperRecallTab:636` |
| 9 | UI "Đã xác thực" vs API từ chối | ⚠️ **SỬA MỘT NỬA** | Backend đã thêm `shipperId` vào `KioskEvent.java:53` (GĐ75 #9) nhưng `grep shipperId ShipperRecallTab.jsx` → **0 kết quả**: frontend chưa dùng để lọc sự kiện của shipper khác |
| 10 | KPI 7 vs danh sách 3 | ✅ **ĐÃ SỬA** | Commit `9f17585` bỏ hiển thị tiền + sửa đếm KPI ở `CustomerPickupTab` |
| 11 | KPI "Hạ tầng" wrap 2 dòng | ✅ **ĐÃ SỬA** | Xem ảnh `admin-tab-round2.png` — 4 card cao đều |
| 12 | `400` thay vì `404` | ✅ **ĐÃ SỬA** | `OrderService.java:207` dùng `ResourceNotFoundException`; test: `ORD-NOTEXIST` → **404** |
| 13 | Login lộ NullPointerException | ✅ **ĐÃ SỬA** | `AuthService.java:172` comment GĐ75 #13; test `{}` → `400 "Vui lòng nhập tên đăng nhập và mật khẩu!"` |
| 14 | "Quên mật khẩu?" không chức năng | ❌ **CÒN** | `LoginPage.jsx:137-139` vẫn `<span className="…cursor-pointer hover:underline">` **không `onClick`** |
| 15 | Nhật ký bảo trì "Ngăn #3" khi khoá ngăn #1 | ✅ **ĐÃ SỬA** | `LockerNetworkMapTab.jsx:1345` → `Ngăn #${m.compIndex ?? '?'}`; `MaintenanceLogDTO` thêm `compIndex` |
| 16 | Khoá OTP theo trạm, không reset bộ đếm | ❌ **CÒN (đã tái hiện)** | Xem mục 2 bên dưới |
| 17 | Tile Google Maps không chính thức | ❌ **CÒN** | `LockerMap.jsx:139` vẫn `mt{s}.google.com/vt` |
| 18 | Bundle 709 KB | ❌ **CÒN** | Đo lại: **703.97 kB** (gzip 202.40 kB), vẫn cảnh báo chunk > 500 kB, chưa code-split |
| 19 | 108 warning lint + code chết | ❌ **CÒN** | Đo lại: **107 warning, 0 error** |

**Kết quả: 11/19 đã sửa · 1 sửa một nửa · 7 còn nguyên.**

---

## 2. Bug tái hiện trên code hiện tại

### Issue #16 (còn) — Một khách nhập sai 5 lần khoá **cả trạm** của mọi người

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Security / Availability |
| **Vị trí** | `PickupService.java:77` (`Map<String, LockerFailureTracker> lockerFailureMap`) · `:101-106` |

**Dẫn chứng (chạy trên code HEAD `9f17585`):**
```bash
# 1. nguyenvana nhập sai 5 lần tại LOCKER_HN_05
for i in 1..5: POST /api/pickup/verify {lockerId:"LOCKER_HN_05", code:"00000i", authMethod:"OTP"}
#   → cả 5 lần: 409

# 2. qviet — khách KHÁC, hoàn toàn không liên quan — thử nhận đồ tại CÙNG trạm
POST /api/pickup/verify (Bearer qviet) {lockerId:"LOCKER_HN_05", code:"111111"}
#   → 409 {"message":"Trạm tủ đang tạm khóa thao tác nhận đồ do phát hiện nhập sai quá nhiều lần.
#            Vui lòng thử lại sau 119 giây!"}
```

**Nguyên nhân kỹ thuật:** Bộ đếm khoá theo `lockerId` chứ không theo cặp `(khách, trạm)` hoặc SĐT. Bất kỳ ai có tài khoản CUSTOMER đều khoá được một trạm cho toàn bộ khách khác.

**Thêm — bộ đếm không reset khi hết khoá:** `recordLockerFailure` (`:528-542`) chỉ `failures++` và set `lockoutUntil` khi `failures >= 5`, **không có nhánh `failures = 0`** khi khoá trôi qua. `:101` chỉ kiểm `isBefore(lockoutUntil)` rồi cho qua, để nguyên `failures = 6`.

Đã kiểm: sau khi khoá 2 phút trôi qua, sai **2 lần nữa** là khoá lại (thay vì phải đủ 5). Với `failures` đã ≥ 5, mỗi lần sai đều khoá ngay → trạm gần như khoá vĩnh viễn nếu có ai đó thử lại đều đặn.

**Gợi ý sửa:**
```java
// 1) reset khi khoá đã hết hạn
if (tracker != null && tracker.lockoutUntil != null
        && !LocalDateTime.now().isBefore(tracker.lockoutUntil)) {
    tracker.failures = 0;
    tracker.lockoutUntil = null;
}
// 2) khoá đúng phạm vi: một người nhập sai không được chặn người khác
status = pickupShell... // khoá theo phone của phiên, hoặc composite key lockerId+"|"+phone
```

---

### Issue #8 (còn) — Mở modal QR của chính mình vẫn xoá phiên xác thực tại tủ

`ShipperService.java:200-213` vẫn nguyên logic "Mở PHIÊN MỚI":
```java
token.setIsVerified(false);
token.setLockerId(null);
```
và frontend vẫn gọi `POST /api/shipper/token/generate` ở cả hai chỗ:
- `ShipperTab.jsx:992` (`onClick={handleGenerateToken}` — nút "Xem mã QR định danh")
- `ShipperRecallTab.jsx:636`

⇒ Chuỗi phá phiên đã báo ở báo cáo trước (quét QR → mở modal → mất `is_verified` → `400 chưa được quét xác thực`) **vẫn còn nguyên**. Đây là lỗi chặn luồng thu hồi hàng quá hạn.

**Gợi ý:** tách endpoint chỉ-đọc `GET /api/shipper/token/current` cho modal hiển thị, hoặc thêm cờ `?newSession=true` và chỉ reset khi thật sự cần.

---

## 3. Bug MỚI phát hiện vòng này

### Issue #20 — Nút "Xoá" đơn xoá vĩnh viễn **không có xác nhận**

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | UX / Functional |
| **URL** | http://localhost:5173 → Admin → tab "Đơn & phân công" → cột SHIPPER → nút "Xoá" |
| **Vị trí** | `AdminTab.jsx:940` → `handleDeletePendingOrder` (`:351-370`) |

**Description:**
Nút "Xoá" gọi thẳng `handleDeletePendingOrder` → `DELETE` order, **không có `window.confirm`, không có hộp xác nhận 2 bước**. Trong khi đó **mọi** hành động phá huỷ khác trong app đều có 2 bước:
- Bảo trì ngăn: "Xác nhận KHOÁ ngăn #1 để bảo trì?" + chọn lý do
- Bảo trì toàn tủ: "Xác nhận KHOÁ toàn tủ…"
- Mở khoá khẩn cấp: "Xác nhận mở khẩn cấp ngăn #1… *Nếu bên trong còn kiện hàng thật thì dấu vết sẽ mất.*"

Nút này lại nằm **cạnh** dropdown phân công shipper trong bảng — bấm nhầm là mất đơn.

**Steps to Reproduce:**
1. Admin → tab **Đơn & phân công**
2. Chọn khách + tủ → **Tạo đơn** (tạo `ORD-30252EA6`)
3. Bấm **Xoá** (một lần)

**Expected:** hộp xác nhận "Xoá đơn ORD-… ? Hành động không thể hoàn tác."
**Actual:** đơn biến mất ngay. Đo được: `rows trước = 1` → bấm Xoá → `rows sau = 0`, không dialog nào xuất hiện.

**Ghi chú:** backend có guard tốt (`deletePendingOrderCore` chỉ cho `PENDING`, chặn `OCCUPIED`/`OVERDUE`) — vấn đề thuần tuý ở UX.

**Screenshot:** MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\admin-orders-tab.png

---

### Issue #21 — `window.confirm()` trong luồng "thu hồi phiên" làm treo tab không hồi phục

| Field | Value |
|-------|-------|
| **Severity** | 🟠 High |
| **Category** | Functional / UX |
| **URL** | http://localhost:5173 (màn chặn "đang đăng nhập trên một phiên khác") |
| **Vị trí** | `LoginPage.jsx:46` — `handleReplaceSession` |

**Description:**
```jsx
const handleReplaceSession = async () => {
  if (!window.confirm('Thao tác này sẽ đăng xuất phiên cũ (nếu còn tồn tại). Bạn có muốn tiếp tục không?')) {
    return;
  }
  ...
```
`window.confirm()` chặn **toàn bộ main thread** của tab. Trong thực nghiệm:
- Bấm nút "Thu hồi phiên cũ và đăng nhập tại đây" → dialog hiện
- Sau đó mọi `Runtime.evaluate` vào tab **timeout sau 5s**
- `page_info()` trả `{'dialog': {..., 'type': 'confirm'}}` treo vĩnh viễn
- `Page.handleJavaScriptDialog` trả `No dialog is showing` (dialog đã ở tầng trình duyệt, CDP không điều khiển được)
- Mở tab mới cũng thấy dialog cũ; phải `Target.closeTarget(targetId)` mới thoát

Khi override `window.confirm = () => true`, luồng chạy đúng ngay (đăng nhập thành công). ⇒ **hàm `confirm` là nguyên nhân duy nhất**.

**Steps to Reproduce:**
1. Đăng nhập một tài khoản (vd `shipper`) ở nơi khác (curl/trình duyệt khác)
2. Trên trình duyệt này, đăng nhập cùng tài khoản → hiện banner "đang đăng nhập trên một phiên khác"
3. Bấm **"Thu hồi phiên cũ và đăng nhập tại đây"**
4. Dialog `confirm` hiện; tab bị chặn; các script tự động/extension/AT không tương tác được

**Expected:** hộp xác nhận **trong trang** (giống mọi flow khác của app), không dùng dialog native.
**Actual:** `window.confirm` native, chặn main thread, không style được, không đóng được bằng CDP.

**Screenshot:** MEDIA:C:\Users\ShinraX\Desktop\DATN-smart-locker\dogfood-output\screenshots\session-blocked.png

**Gợi ý sửa:** thay bằng state `confirmReplace` + hộp thoại trong trang, đồng bộ với `unlockTarget` / `maintenanceTarget` đang dùng ở `AdminTab` / `LockerNetworkMapTab`.

---

### Issue #22 — Lint và bundle: số đo lại trên code hiện tại

| Field | Value |
|-------|-------|
| **Severity** | 🔵 Low |
| **Category** | Code Quality / Performance |

**Đo lại trên HEAD `9f17585`:**

| Chỉ số | Báo cáo trước | Hiện tại | Xu hướng |
|---|---|---|---|
| Lint warning | 108 | **107** | gần như không đổi |
| Lint error | 0 | **0** | — |
| Bundle JS | 708.64 kB | **703.97 kB** (gzip 202.40 kB) | gần như không đổi |
| Bundle CSS | 100.41 kB | **97.84 kB** (gzip 19.37 kB) | nhẹ hơn |
| Build | PASS | **PASS** (`✓ built in 1.82s`) | — |

Vẫn còn cảnh báo `(!) Some chunks are larger than 500 kB after minification` — chưa có code-split. Giảm 4.67 kB là do commit `9f17585` bỏ phần nhập/hiển thị tiền, **không phải** do tối ưu bundle.

---

## 4. Đối chứng: những gì đã kiểm và ĐÚNG

| Hạng mục | Bằng chứng |
|---|---|
| **Backend test suite** | `./mvnw.cmd -o clean test` → **Tests run: 202, Failures: 0, Errors: 0, Skipped: 0 — BUILD SUCCESS** (63s, 29 file test) |
| Đăng nhập 1 phiên + thu hồi phiên | Có endpoint `POST /api/auth/login/replace-session`; sai mật khẩu → `400 "Tên đăng nhập hoặc mật khẩu không chính xác!"` (không lộ phiên) |
| Notification panel | Mở được, hiện `0 bản ghi thông báo` + 2 tab lọc (Mã OTP/Nhận, Cảnh báo quá hạn) + empty state đúng |
| Notification IDOR | `NotificationService.markRead` lọc `isMine`, sai chủ → `404` (không lộ id tồn tại) |
| Tab "Đơn & phân công" | Tạo đơn được, phân công shipper qua dropdown, có guard "Chọn khách hàng và tủ đích." khi form rỗng |
| Xoá đơn — guard backend | `deletePendingOrderCore`: chỉ `PENDING`, chặn khi ngăn `OCCUPIED`/`OVERDUE`, có `findByIdForUpdate` (khoá bi quan) |
| Mobile drawer | Bấm ☰ → `aside.x: -256 → 0`; có overlay; nội dung full width 390px |
| Session storage design | `smart_locker_user` ở **sessionStorage** (mỗi tab một phiên), `App.jsx:21` xoá key localStorage cũ khi mount — đúng chủ ý, không phải bug |

---

## 5. Tổng kết vòng 2

| Nhóm | Số lượng |
|---|---|
| Bug cũ đã được sửa | **11** |
| Bug cũ sửa một nửa | 1 (#9) |
| Bug cũ còn nguyên | 7 (#7, #8, #14, #16, #17, #18, #19) |
| **Bug mới phát hiện** | **2** (#20 xoá không xác nhận, #21 confirm treo tab) |

**Ưu tiên sửa tiếp:**
1. **#16** — DoS: một khách khoá cả trạm (kèm lỗi không reset bộ đếm)
2. **#8** — chặn hoàn toàn luồng thu hồi hàng quá hạn
3. **#21** — `window.confirm` treo tab; thay bằng dialog trong trang
4. **#20** — thêm xác nhận cho nút Xoá
5. **#7, #14** — sửa nhanh, hiện trên màn demo dễ bị hỏi khi bảo vệ

**Ghi chú dữ liệu:** đã dọn sạch — 0 đơn ở trạng thái chưa chốt, 20/20 ngăn `EMPTY`.
