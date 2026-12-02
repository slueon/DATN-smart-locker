# BẢNG TỔNG HỢP 19 BUG — DATN-smart-locker

**Ngày test:** 2026-11-26 → 2026-11-27
**Môi trường:** backend `:8080` (Spring Boot 4.0.8) + frontend `:5173` (React 19/Vite) + MySQL `smart_locker_db` + MQTT `ssl://broker.emqx.io:8883`
**Phương pháp:** browser thật (CDP) + gọi API bằng curl + đối chiếu trực tiếp CSDL bằng SQL + phát bản tin MQTT giả lập firmware

**Tổng:** 🔴 2 Critical · 🟠 7 High · 🟡 6 Medium · 🔵 4 Low

---

## A. BẢNG CHÍNH — 19 bug kèm dẫn chứng

| # | Bug | Mức | Vị trí mã | Dẫn chứng chứng minh |
|---|-----|-----|-----------|----------------------|
| **1** | Admin báo **"cấp tài khoản thành công" giả** khi backend từ chối; chèn user ma vào danh sách | 🔴 Critical | `frontend/src/components/AdminTab.jsx:281-296` | Nhánh `catch` tự tạo `newUser` + `setUserMsg(...thành công!)`. **Thực nghiệm:** nhập username `admin` (đã tồn tại) → UI hiện *"Đã cấp tài khoản SHIPPER cho 'Trùng Tên QA' thành công!"*, bộ đếm 5→7. Nhưng `select id,username from users` = **vẫn 5 dòng**, không có user mới. Backend thật trả `400 {"message":"Tên đăng nhập 'admin' đã tồn tại!"}`. Kèm console error React: `Encountered two children with the same key, 6` |
| **2** | **Layout mobile vỡ hoàn toàn** — sidebar chiếm 66% màn hình, không có hamburger | 🔴 Critical | `frontend/src/components/Sidebar.jsx:114` | `collapsed ? 'w-20' : 'w-64'` — cứng 256px, không breakpoint. **Đo thực tế @390px:** `aside.width=256px (66%)`, `main.width=134px`, `hamburgerCount=0`. Ảnh: tiêu đề bị cắt *"Cổng ..."*, nhãn KPI xuống dòng từng chữ, nút "Xem mã QR định danh" đè lên card khác. Bấm thu gọn thủ công → `80px (21%)` ⇒ có cơ chế nhưng không tự kích hoạt |
| **3** | Nhận **`totalAmount` âm**, đơn −999.999 đ vẫn ghi `PAID` | 🟠 High | `backend/.../service/OrderService.java:74` | `BigDecimal totalAmount = request.getTotalAmount() != null ? ... : BigDecimal.ZERO;` — không kiểm số âm. **Thực nghiệm:** POST checkout `"totalAmount":-999999` → `200 {"success":true}`. `select order_id,total_amount,payment_status from orders` → `ORD-00C9FD2C \| -999999.00 \| PAID`. `paymentStatus` do client quyết định (mặc định `PAID`) |
| **4** | Nhãn **"N ngăn trống" không cập nhật** sau khi đặt trước | 🟠 High | `frontend/src/components/ShipperTab.jsx:1587` | `` `${reserveCompartments.length} ngăn trống` `` — stale closure. **Thực nghiệm:** chốt tủ HN_02 ngăn #1 → DB `1 RESERVED + 1 EMPTY`, nhưng UI vẫn hiện **"2 ngăn trống"** trong khi sơ đồ ngay cạnh hiện `#1 Đã Đặt Trước`. Ảnh `issue-reserve-count-stale.png` |
| **5** | Thẻ đơn PENDING hiện **"Ngăn #"** trống (không số) | 🟠 High | `frontend/src/components/ShipperTab.jsx:1365` | `Ngăn #{ord.compartmentIndex}` — không guard. `compartmentIndex=null` cho đơn chưa gán → render `"Ngăn #"`. DOM xác nhận: `[{"t":"\"Ngăn #\""},{"t":"\"Ngăn #1\""}]`. Cùng file dòng 716 đã có guard đúng ⇒ bỏ sót |
| **6** | Sơ đồ ở màn **thu hồi** báo "Ngăn Trống / 0.00 kg" cho đơn **đang có hàng** | 🟠 High | `frontend/src/components/ShipperRecallTab.jsx:1016-1023` | `<LockerCabinetVisualizer>` **thiếu prop `compartments`** → `LockerCabinetVisualizer.jsx:56` rơi về `defaultSlots` (`status:'AVAILABLE', weight:0.0`). **Thực nghiệm:** đơn `ORD-651C1EF2` OVERDUE, DB `compartment_id=2 status=OCCUPIED current_weight=0` + `weight=2500` ở lần trước; UI hiện đơn "Quá hạn 24h" nhưng sơ đồ ghi "Ngăn Trống / 0.00 kg". So sánh: màn khách cùng ngăn hiện đúng "Đang Có Hàng / 2.50 kg" |
| **7** | Header **`IP:` hiển thị rỗng** | 🟠 High | `frontend/src/components/AdminTab.jsx:658` | `IP: {locker.ipAddress}`. API thật `GET /api/lockers` → `{address, connectionStatus, lastHeartbeat, latitude, lockerId, longitude, name, totalCompartments, ...}` — **không có `ipAddress`**. Trường này chỉ tồn tại trong data giả `store.js:39-175`. DOM: 3 span có `innerText === "IP:"` |
| **8** | **Mở modal xem mã QR của chính mình làm mất xác thực tại tủ** | 🟠 High | `backend/.../service/ShipperService.java:193-194` | `token.setIsVerified(false); token.setLockerId(null);` mỗi lần `generateDynamicToken`. **Chuỗi bằng chứng SQL:** ① quét QR qua MQTT → `is_verified=1, locker_id=LOCKER_HN_01` ② gọi `POST /token/generate` → `is_verified=0, locker_id=NULL` ③ `POST /recall-overdue/open` → `400 "Mã QR Shipper chưa được quét xác thực tại trạm tủ!"`. Đường không gọi `token/generate` → `200 "Đã gửi lệnh mở cửa ngăn..."` |
| **9** | UI nói **"Đã xác thực shipper"** nhưng API từ chối; nút bật/tắt thất thường | 🟠 High | `frontend/src/components/ShipperRecallTab.jsx:371-403` | `shipperVerified` bật từ **một sự kiện Kiosk duy nhất**, backend lại kiểm `is_verified` của token hiện tại. **Thực nghiệm:** panel hiện "Đã xác thực shipper" + nút "Mở Cửa Ngăn #2" sáng (`disabled=false`), bấm vào → `400 "Vui lòng quét mã QR xác thực danh tính Shipper trước khi gửi hàng!"`. Polling thêm: `kiosk-events?after=6` trả `events:[]` → cờ tắt, nút biến mất. Mâu thuẫn trực tiếp với #8 |
| **10** | Bộ lọc **"Tất cả"** ẩn 4 đơn CANCELLED nhưng KPI **"Tổng bưu kiện"** vẫn đếm | 🟡 Medium | `frontend/src/components/CustomerPickupTab.jsx:982` vs `:494` | KPI dùng `orders.length` (chưa lọc); danh sách dùng `filteredOrders` (ẩn CANCELLED). **Số đo API:** `by-phone` → `total=7 {OVERDUE:1, DEPOSITED:1, CANCELLED:4, COMPLETED:1}`. UI: `TỔNG BƯU KIỆN = 7` nhưng `DANH SÁCH ĐƠN (3)`; tab "Đơn đã huỷ" = 4 |
| **11** | KPI **"Hạ tầng Tủ & Ngăn"** wrap 2 dòng ở desktop 1440px, card cao lệch | 🟡 Medium | `frontend/src/components/AdminTab.jsx:494` | `text-3xl` (30px) + `line-height:36px` trong card 217px. **Đo DOM:** parent `height=72px` = đúng 2 dòng; 3 card còn lại `height=21px`. Ảnh: `10 Trạm / 20` xuống dòng `Ngăn` |
| **12** | Trả **`400` thay vì `404`** khi không tìm thấy đơn | 🟡 Medium | `backend/.../service/OrderService.java:200` + `controller/OrderController.java:63-67` | `orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng: ..."))` → `GlobalExceptionHandler` ánh xạ `RuntimeException → 400`. **Thực nghiệm:** `GET /api/orders/ORD-NOTEXIST` → `400`, không phải `404`. Controller còn `catch (Exception) → badRequest` ghi đè cả `BusinessException → 409` |
| **13** | Login với `username=null` **rò rỉ message NullPointerException nội bộ** | 🟡 Medium | `backend/.../service/AuthService` (`String.trim()` trên null) | **Thực nghiệm:** `POST /api/auth/login -d '{}'` → `{"message":"Cannot invoke \"String.trim()\" because the return value of \"com.ptit.smartlocker.dto.AuthDTO$LoginRequest.getUsername()\" is null"}` — lộ tên package/class |
| **14** | Link **"Quên mật khẩu?"** không có chức năng | 🟡 Medium | `frontend/src/components/LoginPage.jsx:209-211` | `<span className="... cursor-pointer hover:underline">Quên mật khẩu?</span>` — **không `onClick`**, không route. `grep -rn "forgot\|reset-password\|resetPassword" src/main/java` → **0 kết quả**. Bấm không phản ứng |
| **15** | Nhật ký bảo trì hiện **"Ngăn #3"** khi khoá **ngăn #1** | 🟡 Medium | `frontend/src/components/LockerNetworkMapTab.jsx:1321` | `{m.compartmentId != null ? `Ngăn #${m.compartmentId}` : 'Toàn tủ'}` — dùng **PK** thay `comp_index`. **Bằng chứng SQL:** `compartments: compartment_id=3, comp_index=1`; `locker_maintenance_logs: compartment_id=3, action=LOCK, reason_code=GIA_CO`; UI ghi `11:21:12 27/11/2026 \| Ngăn #3 \| Khoá GIA_CO \| admin` |
| **16** | Khoá chống dò OTP **theo TRẠM** — 1 khách khoá cả trạm của mọi người; bộ đếm không reset | 🟡 Medium | `backend/.../service/PickupService.java:77` + `:528-542` | `Map<String, LockerFailureTracker> lockerFailureMap` khoá theo `lockerId`; `recordLockerFailure` chỉ kiểm `failures >= 5`, **không reset khi hết hạn**. **Thực nghiệm:** `nguyenvana` sai 5 lần tại HN_01 → `qviet` (khách KHÁC) nhận đồ hợp lệ → `409 "Trạm tủ đang tạm khóa... thử lại sau 110 giây!"`. Sau khi hết khoá, **1 lần sai** → khoá tiếp `105 giây` |
| **17** | Tile bản đồ dùng **endpoint Google Maps không chính thức** | 🔵 Low | `frontend/src/components/LockerMap.jsx:138-146` | `L.tileLayer('https://mt{s}.google.com/vt/lyrs=m&x={x}&y={y}&z={z}', {attribution:'&copy; Google Maps ...'})` — không API key, không tài liệu, vi phạm ToS. Fallback OSM DE có (`:155`) nhưng attribution vẫn ghi "Google Maps". So sánh `ShipperRouteMap.jsx:344` dùng `tile.openstreetmap.org` đúng |
| **18** | Bundle JS **709 KB** không code-split | 🔵 Low | `frontend/vite.config` + toàn bộ import tĩnh | `npm run build` → `dist/assets/index-BtYYO9Xm.js 708.64 kB │ gzip: 202.97 kB` + cảnh báo `(!) Some chunks are larger than 500 kB after minification` |
| **19** | **108 warning lint**, có code chết + `catch` nuốt lỗi | 🔵 Low | `frontend/src/components/ShipperTab.jsx:562,815`; `CustomerPickupTab.jsx:482` | `npm run lint` → **108 warning, 0 error**. `handleProceedDepositStep`, `handleOpenDoorAndDeposit` khai báo nhưng **không dùng** (comment dòng 1167 xác nhận `handleStartDepositProcess` "không được gọi ở đâu cả sau GĐ17"). `catch (e)` không dùng `e` tại `CustomerPickupTab:482`. Nhiều `exhaustive-deps` thiếu — có thể chính là nguyên nhân #4 |

---

## B. ĐÃ TEST VÀ HOẠT ĐỘNG ĐÚNG (đối chứng)

| Hạng mục | Kết quả | Dẫn chứng |
|---|---|---|
| Phân quyền 3 vai trò | ✅ Đúng | CUSTOMER gọi `/api/auth/users`, `/unlock`, `/shipper/overdue-orders` → **403** cả 3; không token → **401** |
| Chống IDOR `by-phone` | ✅ Đúng | `qviet` gọi `?phone=0332318141` (người khác) → `403 "Bạn không có quyền xem đơn hàng của số điện thoại này!"` |
| Không lộ secret trong danh sách | ✅ Đúng | `GET /api/shipper/overdue-orders` → `"otpCode":null, "qrToken":null` |
| Nạp hàng qua MQTT (4 bước) | ✅ Đúng | `qr/shipper` → `verified/shipper=1`; `qr/order` → `verified/order=1` + `locker/open=0,deposit`; `compartment/1/status {has_item:1,weight:2500}` → ngăn `OCCUPIED`; `compartment/1/event deposit_success` → đơn `DEPOSITED`, `expiry_deadline=2026-11-28 00:00:00` (=24h00 hôm sau) |
| Nhận hàng OTP | ✅ Đúng | `POST /api/pickup/verify` → `200 "Xác thực thành công! Ngăn tủ số 1 đang được mở."` + `relayPin:18` |
| Chốt đơn sau khi lấy hàng | ✅ Đúng | Publish `pickup_success` → đơn `DEPOSITED`→`COMPLETED`, ngăn → `EMPTY` |
| Khoá OTP 5 lần / 2 phút | ✅ Đúng (nhưng xem #16) | 5 lần sai → `409`; lần 6 nhập **đúng** → `409 "tạm khóa... 119 giây"`; hết 2 phút → nhập đúng `200` |
| OTP hết hạn 5 phút | ✅ Đúng | Mã cũ sau 5 phút → `409 "Mã OTP/QR không chính xác hoặc đã hết hạn!"` |
| Bảo trì 1 ngăn | ✅ Đúng (nhưng xem #15) | 2 bước xác nhận → `200 "Đã khoá ngăn #1 để bảo trì."`, DB `status=OUT_OF_SERVICE` |
| Bảo trì toàn tủ | ✅ Đúng | Chặn khi còn đơn PENDING → `409` kèm danh sách mã đơn; thành công → `connection_status=MAINTENANCE` |
| Tủ MAINTENANCE từ chối đơn mới | ✅ Đúng | Checkout vào HN_02 → `409 "Tủ Giao Nhận Đại Học Hà Nội (HANU) đang bảo trì, vui lòng chọn tủ khác..."` |
| Mở khoá khẩn cấp | ✅ Đúng | 2 bước + cảnh báo *"Nếu bên trong còn kiện hàng thật thì dấu vết sẽ mất."* → ngăn `EMPTY`, `current_weight=0` |
| Thu hồi quá hạn bước 3+4 | ✅ Đúng (nếu không dính #8) | `200 "Đã gửi lệnh mở cửa ngăn..."` → `200 "Thu hồi bưu kiện ... về kho bãi thành công!"`; đơn → `COMPLETED`, ngăn → `EMPTY` |
| Validation form đăng ký | ✅ Đúng | Mật khẩu 3 ký tự → `"Mật khẩu phải có ít nhất 6 ký tự!"`; SĐT `abcdefgh` → `"Số điện thoại không đúng định dạng Việt Nam (10 chữ số)!"` |
| Chặn XSS | ✅ Đúng | Nhập `<script>alert(1)</script>` → `document.body.innerHTML.includes('<script>alert(1)</script>')` = **false**, không alert |
| Empty state | ✅ Đúng | "Đã nạp hết hàng!", "Chưa có bưu kiện nào về tủ", "Không tìm thấy trạm tủ phù hợp với bộ lọc hiện tại." |
| Build production | ✅ PASS | `npm run build` → `✓ built in 1.21s`, 0 error |

---

## C. CHƯA TEST ĐƯỢC

| Hạng mục | Lý do |
|---|---|
| Safari / Firefox | Chỉ test Chromium (CDP) |
| Tủ ESP32 thật | Mọi bản tin MQTT đều phát giả lập qua `scripts/mqtt-probe.mjs`, không có phần cứng |
| Đặt lại mật khẩu | Không tồn tại chức năng (xem #14) |

---

## D. THỨ TỰ ƯU TIÊN SỬA

| Ưu tiên | Bug | Lý do |
|---|---|---|
| 1 | #1 | Sai nghiệp vụ cấp tài khoản, sửa ~10 dòng |
| 2 | #8 | Chặn hoàn toàn luồng thu hồi hàng quá hạn |
| 3 | #2 | Mobile không dùng được |
| 4 | #3 | Nhận tiền âm, rủi ro khi bảo vệ |
| 5 | #4, #5, #6, #7 | Hiện trên màn demo, dễ bị hỏi khi bảo vệ |
| 6 | #9, #16 | Lỗi trạng thái/availability |
| 7 | #10-#15, #17-#19 | Polish + code quality |

---

## E. GHI CHÚ MÔI TRƯỜNG

- **Dữ liệu test đã dọn sạch:** `ORD-6E3EF068` COMPLETED, `ORD-651C1EF2` COMPLETED, `ORD-D9859A51` CANCELLED. Đơn `-999999` (`ORD-00C9FD2C`) đã xoá sau khi xác minh #3. User test `qauser01` đã xoá.
- **CSDL hiện tại:** 20/20 ngăn `EMPTY`; `LOCKER_HN_01` + `LOCKER_HN_02` đều `ONLINE` (không còn MAINTENANCE).
- **Báo cáo chi tiết:** `dogfood-output/report.md` (766 dòng, mỗi bug có steps to reproduce + expected/actual).
- **Ảnh bằng chứng:** `dogfood-output/screenshots/` (18 file).
