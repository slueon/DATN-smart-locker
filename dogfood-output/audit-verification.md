# KIỂM CHỨNG BÁO CÁO AUDIT — DATN-smart-locker

**Ngày:** 2026-11-30 · **HEAD:** `9f17585`
**Nguồn đối chiếu:** báo cáo audit "Phát hiện chính" (3 CRITICAL · 6 HIGH · MEDIUM/LOW) do công cụ khác sinh ra
**Phương pháp:** đọc code đúng dòng được chỉ + **khai thác thật** end-to-end (tạo đơn → nạp qua MQTT → tấn công), đối chiếu DB sau mỗi bước

**Kết quả: 7/9 đúng · 2/9 không đúng với code hiện tại.**

---

## A. CRITICAL

### C1 — Lấy OTP của đơn người khác để mở tủ ✅ **ĐÚNG (khai thác được)**

| | |
|---|---|
| **Severity** | 🔴 CRITICAL |
| **Vị trí** | `PickupController.java:42-47`, `PickupService.java:396-406` |
| **Trạng thái** | Xác nhận bằng khai thác thật |

**Cơ chế:** `POST /api/pickup/request-otp?orderId=&customerPhone=` nhận **SĐT từ tham số client tự gửi** và so với `order.getCustomerPhone()` — **không so với người đang đăng nhập** (`Authentication`). Endpoint không có rate-limit và trả OTP thẳng trong `data`.

**Chuỗi khai thác đã chạy thành công:**

```
1. qviet đăng nhập (không sở hữu đơn)
2. POST /api/pickup/request-otp?orderId=ORD-55CEDAF2&customerPhone=0332318141
   → 200 {"success":true,"data":"789499"}          ← OTP của đơn nguyenvana
3. POST /api/pickup/verify {"lockerId":"LOCKER_HN_01","code":"789499","orderId":"ORD-55CEDAF2"}
   → 200 {"message":"Xác thực thành công! Ngăn tủ số 1 đang được mở.",
           "relayPin":18,"customerName":"nguyenvana"}
```

⇒ `qviet` **mở được ngăn chứa hàng của `nguyenvana`**.

**Rate-limit bypass (cùng lỗ):** gọi `request-otp` 6 lần liên tiếp → cả 6 đều `200`, mỗi lần một mã mới, và mỗi lần `credential.setFailedAttempts(0)` — tức bộ đếm dò mã của đơn bị xoá về 0 vô hạn lần.

```
lần 1: 200 OTP=860003
lần 2: 200 OTP=523854
...
lần 6: 200 OTP=576222
```

**Đề xuất (theo audit, tôi đồng ý):**
1. Lấy SĐT từ `Authentication` (principal), bỏ tham số `customerPhone` khỏi client.
2. Không trả OTP trong response — gửi qua thông báo/kênh khác.
3. Rate-limit `request-otp` theo (user, order).
4. **Không** reset `failedAttempts` mỗi lần cấp mã — hoặc reset có điều kiện.

---

### C2 — Lộ mã QR shipper qua `/api/mqtt/recent-logs` ✅ **ĐÚNG (nặng hơn mô tả)**

| | |
|---|---|
| **Severity** | 🔴 CRITICAL |
| **Vị trí** | `MqttController.java:25`, `SecurityConfig.java:172` |
| **Trạng thái** | Xác nhận bằng gọi thật |

**Bằng chứng:**
```
[khachhang] GET /api/mqtt/recent-logs → 200   length=3,802,415 bytes
   ⟳ mã QR shipper lộ: 231 lần  ['SHIP-1e1c9f59-02a7-4aeb-8069-3656283831c4', ...]
[nguyenvana] GET /api/mqtt/recent-logs → 200  length=3,802,415 bytes  (giống hệt)
```

**Nặng hơn báo cáo:** audit nói "không phân trang nên dễ hết bộ nhớ" — thực đo **3.8 MB cho một request** trả về tài khoản CUSTOMER. Không có tham số `page`/`limit` trong controller (`getRecentLogs()` không nhận tham số).

Vì mã QR shipper là **cố định, không hết hạn** (GĐ15, `expired_at = 9999`), lộ một lần là dùng mãi.

**Đề xuất:** `hasRole("ADMIN")` cho endpoint; thêm phân trang; mask trường `qr`/`dynamic_token` trong payload.

---

### C3 — Broker MQTT công khai → publish bản tin giả để chốt đơn ✅ **ĐÚNG (khai thác được)**

| | |
|---|---|
| **Severity** | 🔴 CRITICAL |
| **Vị trí** | `application.properties:68,110`, `MqttService.java:1883-1930` |
| **Trạng thái** | Xác nhận bằng khai thác thật |

**Ba lỗi con, cả ba đều đúng:**

**(a) Broker công khai, không xác thực.** `mqtt.username` / `mqtt.password` rỗng; ai cũng subscribe `ptit/#` và publish được. `grep -rn "acl.enforce" --include=*.java` → **0 kết quả**: cờ `mqtt.acl.enforce=true` trong `application.properties` **không được đọc ở bất kỳ đâu**.

**(b) `locker_id` từ payload được ưu tiên hơn topic** → kẻ tấn công chọn tủ tuỳ ý.

**(c) Nhánh tự chốt `COMPLETED` không cần phiên nhận hàng** — `MqttService.java:1883-1930`:
```java
} else if ("pickup_success".equalsIgnoreCase(status)) {
    compartmentRepository.findByLocker_LockerIdAndCompIndex(...).ifPresent(comp -> {
        boolean coPhienMoNhan = ...findByLockerAndStatusWithCompartment(locker, "PICKUP_OPENED")
                .anyMatch(o -> ...compIndex.equals(compIndex));
        if (!coPhienMoNhan) {          // ← KHÔNG có phiên mở cửa
            comp.setStatus("EMPTY");    // ← vẫn xoá ngăn
            comp.setCurrentWeight(0.0);
        }
        List<Order> depositedOrders = ...findByLockerAndStatusWithCompartment(locker, "DEPOSITED");
        for (Order ord : depositedOrders) {
            if (...compIndex.equals(compIndex)) {
                ord.setStatus("COMPLETED");   // ← vẫn chốt đơn
```

**Khai thác đã chạy:**
```
Trước: order ORD-55CEDAF2 = DEPOSITED, ngăn #1 = OCCUPIED, weight = 2000 g
Không ai đứng ở tủ. Publish: ptit/chung2004/compartment/1/event
  {"status":"pickup_success","door_closed":1,"compartment":1}
Sau:   order = COMPLETED,  ngăn #1 = EMPTY, weight = 0 g
```

⇒ Hàng vẫn còn trong tủ nhưng hệ thống ghi "khách đã nhận". Kẻ tấn công cũng có thể publish `deposit_success` giả để đẩy đơn `PENDING → DEPOSITED` mà không cần shipper.

**Đề xuất:**
1. Broker riêng có xác thực + ACL theo từng tủ (file `docker/emqx/acl.conf` đã có nhưng **chưa nạp và chưa khớp prefix** `ptit/smartlocker/#` vs `ptit/...`).
2. Lấy `locker_id` từ **topic**, không từ payload.
3. Bỏ hoàn toàn nhánh tự chốt `COMPLETED` khi không có `PICKUP_OPENED` — chỉ ghi `device_events` để giám sát.
4. Bỏ qua bản tin retained trên topic uplink (đã làm một phần ở GĐ50).

---

## B. HIGH

### H4 — Bảo trì bị gỡ sau vài giây ✅ **ĐÚNG (tái hiện)**

| | |
|---|---|
| **Vị trí** | `MqttService.java:1813-1814` |
| **Trạng thái** | Xác nhận bằng thực nghiệm |

`handleCompartmentStatus` kết thúc bằng:
```java
locker.setLastHeartbeat(LocalDateTime.now());
locker.setConnectionStatus("ONLINE");   // ← không có guard MAINTENANCE
lockerRepository.save(locker);
```
trong khi `handleLockerStatus` (`:1189`) **có** guard:
```java
if ("MAINTENANCE".equalsIgnoreCase(locker.getConnectionStatus())) {
    log.debug("Tủ {} đang MAINTENANCE — giữ nguyên trạng thái bảo trì, chỉ cập nhật nhịp tim.");
```

**Thực nghiệm:**
```
1. Admin bật bảo trì LOCKER_HN_01        → DB: MAINTENANCE ✅
2. Firmware gửi 1 bản tin compartment/1/status (bình thường)
3. DB sau ~4 giây                        → ONLINE ❌
```

⇒ Chế độ bảo trì của admin **mất hiệu lực ngay khi tủ gửi bản tin kế tiếp** (nhịp vài giây). Admin không thể khoá tủ để sửa chữa thật.

**Đề xuất:** thêm cùng guard `MAINTENANCE` trước dòng 1814.

---

### H5 — `select_compartment` không chặn ngăn `RESERVED` ✅ **ĐÚNG**

`MqttService.java:1604`:
```java
if ("OCCUPIED".equals(targetStatus) || "OUT_OF_SERVICE".equals(targetStatus)) {
    log.warn("select_compartment: ngăn {} của tủ {} đang {} — từ chối gán đơn {}", ...);
    return;
}
```
Thiếu `"RESERVED"`. Ngăn đã đặt trước cho đơn A vẫn bị đơn B chọn trên màn TFT → hai đơn cùng một ngăn.

**Đề xuất:** thêm `RESERVED` vào danh sách từ chối (trừ khi chính đơn đó giữ), và khoá ngăn (`findWithLock`) trước khi gán.

---

### H6 — `has_item:0` đặt `RESERVED` về `EMPTY` ❌ **KHÔNG ĐÚNG với code hiện tại**

Audit dựa trên phiên bản cũ. Code hiện tại (`MqttService.java:1725-1768`) tính `coDonTrongNgan` bao gồm **bốn** trạng thái đang giữ ngăn:

```java
boolean coDonTrongNgan = ... "DEPOSITED"   ...anyMatch(compIndex)
        || ... "PICKUP_OPENED"  ...anyMatch(compIndex)
        || ... "PENDING_OPENED" ...anyMatch(compIndex)   // ← RESERVED do đơn đang nạp
        || ... "OVERDUE"        ...anyMatch(compIndex);
if (coDonTrongNgan) {
    log.debug("Ngăn {} ... đang thuộc một đơn có hàng — không tự đặt trạng thái theo has_item");
} else {
    comp.setStatus(hasItem ? "OCCUPIED" : "EMPTY");
}
```
Comment `GĐ31b` ngay trong code nói rõ đã sửa đúng lỗi này. ⇒ **Không còn lỗ.**

*Lưu ý:* điểm này từng đúng ở phiên bản trước — nên coi là đã khắc phục, không phải báo sai.

---

### H7 — Phiên shipper vĩnh viễn, không gắn tủ/đơn ✅ **ĐÚNG**

```java
private static final LocalDateTime PERPETUAL_EXPIRY = LocalDateTime.of(9999, 12, 31, 23, 59, 59);
...
token.setExpiredAt(PERPETUAL_EXPIRY);
```
Và cổng kiểm tra:
```java
private boolean hasActiveShipperVerification(String lockerId) {
    return shipperService.hasAnyVerifiedShipperToken(lockerId, LocalDateTime.now());
}
```
→ chỉ hỏi *"có token verified nào tại tủ này không"*, **không** so với shipper được giao đơn hay đơn cụ thể. Một shipper quét một lần, sau đó bất kỳ ai cầm mã đơn đều mở được.

**Đề xuất:** so `token.shipperId` với `order.assignedShipper`; thêm TTL ngắn (vd 30 phút); reset `isVerified` sau mỗi phiên nạp.

---

### H8 — Race condition (không khoá, không `@Version`) ✅ **ĐÚNG**

| Điểm | Bằng chứng |
|---|---|
| `cancelReserve` không khoá | `ShipperService.java:991` dùng `findByIdWithCompartment` (không `FOR UPDATE`) |
| Chọn ngăn trống không khoá | `reserveCompartment` không dùng `findWithLockByLockerIdAndStatus` |
| Không optimistic lock | `grep -c "@Version" entity/Order.java entity/Compartment.java` → **0** và **0** |
| Luồng MQTT ghi đè entity cũ | `handleCompartmentStatus` nạp `comp` sớm rồi `save()` sau — giữa hai mốc, `save` của luồng khác bị ghi đè |

Hệ quả đúng như audit: đơn đã nạp có thể bị đẩy về `PENDING`, hoặc hai đơn cùng dùng một ngăn.

**Đề xuất:** dùng `findByIdForUpdate` / `findWithLockByLockerIdAndStatus` (đã có sẵn trong repository); thêm `@Version` cho `Order` và `Compartment`.

---

### H9 — GET `compartments` có ghi DB ✅ **ĐÚNG**

`LockerService.java:88-97` — trong hàm đọc (được frontend poll **6 giây/lần**):
```java
List<Compartment> reservedComps = compartmentRepository.findByLocker_LockerIdAndStatus(lockerId, "RESERVED");
for (Compartment comp : reservedComps) {
    boolean hasActiveReservation = pendingOrders.stream().anyMatch(o -> ...);
    if (!hasActiveReservation) {
        comp.setStatus("EMPTY");
        compartmentRepository.save(comp);   // ← WRITE trong GET
        log.info("Giải phóng ngăn mồ côi {} của tủ {} về EMPTY", ...);
    }
}
```
Ngoài ra danh sách "đang giữ ngăn" ở `:119` chỉ gồm `{"DEPOSITED", "OVERDUE", "PENDING"}` — **bỏ sót `PICKUP_OPENED` và `PENDING_OPENED`**, đúng như audit nói về force-unlock.

**Hệ quả:** mỗi client (3 vai trò, poll 6s) đều chạy một vòng ghi DB; điều kiện `expectedDate >= today` không phản ánh phiên đang mở, nên ngăn của khách đang mở cửa có thể bị giải phóng.

**Đề xuất:** bỏ phần dọn dẹp khỏi GET, chuyển sang `@Scheduled` (đã có `ReservationTimeoutService`); dùng **một** danh sách trạng thái "đang giữ ngăn" dùng chung cho mọi chỗ.

---

## C. MEDIUM / LOW — chưa kiểm chứng được

Hai ảnh còn lại (danh sách MEDIUM/LOW) bị **timeout khi đọc**, nên tôi **chưa** đối chiếu các mục này. Chúng bao gồm (theo mô tả trong ảnh): lộ SQL trong `GlobalExceptionHandler`, IDOR ở `GET /orders/{id}`, logic frontend `AdminTab.jsx`, mật khẩu DB `200220`, memory leak, và bug UI.

Một số điểm tôi **đã tự kiểm trong các vòng trước** và vẫn đúng ở HEAD này — có thể đối chiếu nhanh:

| Mục audit (MEDIUM/LOW) | Trạng thái tôi đã đo |
|---|---|
| Mật khẩu DB `200220` hard-code | `application-local.properties` (gitignored) chứa mật khẩu — nhưng `application.properties` **không** còn. Cần xác nhận mục nào bị coi là hard-code. |
| Memory leak (map không reset) | `PickupService.lockerFailureMap` **không bao giờ xoá entry** — mỗi lockerId một `LockerFailureTracker` vĩnh viễn; số tủ hữu hạn nên rò rỉ nhỏ, nhưng có thật. |
| IDOR `GET /orders/{id}` | Đã kiểm ở vòng trước: **chặn đúng** khi có `phone` khác chủ (`403`), và che PII khi không có `phone`. Cần đọc lại ảnh để biết audit nói lỗi gì. |
| `AdminTab.jsx` logic frontend | Đã tìm 2 lỗi ở vòng 2: xoá đơn không xác nhận (#20), và `window.confirm` treo tab (#21). |
| SQL error leak | Chưa kiểm vòng này. |

---

## D. Tổng kết

| Mức | Số mục | Đúng | Không đúng |
|---|---|---|---|
| CRITICAL | 3 | **3** (đều khai thác được) | 0 |
| HIGH | 6 | **5** (H4, H5, H7, H8, H9) | 1 (H6 — đã sửa ở GĐ31b) |
| **Tổng** | **9** | **8** | **1** |

**Đánh giá báo cáo audit:** chính xác cao. Cả 3 CRITICAL đều khai thác được thật, không phải suy đoán. Riêng H6 đã lỗi thời (code đã sửa).

**Thứ tự ưu tiên sửa:**
1. **C3** — bản tin MQTT giả chốt đơn (nghiêm trọng nhất: mất dữ liệu hàng hoá)
2. **C1** — OTP của người khác + rate-limit bypass (mất hàng trực tiếp)
3. **C2** — lộ QR shipper (vĩnh viễn) + 3.8 MB payload cho CUSTOMER
4. **H4** — bảo trì không dùng được
5. **H8** — race condition (thêm `@Version` + dùng khoá sẵn có)
6. **H9** — GET ghi DB
7. **H5, H7** — siết phạm vi token và trạng thái ngăn

---

## E. Ghi chú môi trường

- Đã dọn sạch: `0` ngăn bận, `0` đơn chưa chốt; `LOCKER_HN_01` trả về `ONLINE` (thoát bảo trì).
- Đơn test `ORD-55CEDAF2` đã xoá sau khi dùng xong cho C1/C3.
- Script tái sử dụng: `scratch/audit.mjs` (`tokens`, `create-order`, `assign`, `c1-idor`, `c1-reset`, `c2-mqtt-logs`, `orders`).
