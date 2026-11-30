package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.*;
import com.ptit.smartlocker.repository.*;
import com.ptit.smartlocker.service.KioskEventService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — T1: chặn chuỗi IDOR {@code request-otp → verify}.
 *
 * <p>Lỗi cũ: {@code POST /api/pickup/request-otp} chỉ so SĐT với tham số {@code customerPhone} do
 * client tự gửi, rồi trả OTP trong response. Khách A biết orderId + SĐT của B (SĐT bị che chỉ còn
 * 10⁴ khả năng) là lấy được OTP của B, gọi {@code /verify} và mở ngăn của B.
 *
 * <p>Luật mới: chủ đơn = người đang đăng nhập (SĐT trong tài khoản), không phải tham số client.
 *
 * <p>HTTP THẬT qua {@code TokenAuthFilter} ({@code RANDOM_PORT}), nên không {@code @Transactional};
 * dọn dữ liệu ở {@link #tearDown}. Dùng tủ ảo {@code LOCKER_HN_06} (không test nào khác dùng).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PickupOwnershipIdorTests {

    private static final String LOCKER = "LOCKER_HN_06";
    private static final String PHONE_A = "0990110001";
    private static final String PHONE_B = "0990110002";
    private static final String ORD_A = "ORD-T1IDOR-A";
    private static final String ORD_B = "ORD-T1IDOR-B";
    private static final String OTP_B = "135791";

    @Value("${local.server.port}") private int port;

    @Autowired private UserRepository userRepository;
    @Autowired private AuthSessionRepository authSessionRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PickupCredentialRepository credentialRepository;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private KioskEventService kioskEventService;

    private final HttpClient http = HttpClient.newHttpClient();
    private String tokenA;

    @BeforeEach
    void setUp() {
        tearDown();
        User a = saveUser("t1idor_khach_a", PHONE_A);
        saveUser("t1idor_khach_b", PHONE_B);
        tokenA = saveSession(a, "T1IDOR-TOKEN-A");
        saveDepositedOrder(ORD_A, 1, PHONE_A, "QR-T1IDOR-A", "246802");
        saveDepositedOrder(ORD_B, 2, PHONE_B, "QR-T1IDOR-B", OTP_B);
    }

    @AfterEach
    void tearDown() {
        credentialRepository.findAll().stream()
                .filter(c -> c.getOrder() != null && c.getOrder().getOrderId().startsWith("ORD-T1IDOR"))
                .forEach(credentialRepository::delete);
        orderRepository.findAll().stream()
                .filter(o -> o.getOrderId().startsWith("ORD-T1IDOR"))
                .forEach(orderRepository::delete);
        authSessionRepository.findAll().stream()
                .filter(s -> s.getToken().startsWith("T1IDOR-TOKEN"))
                .forEach(authSessionRepository::delete);
        userRepository.findAll().stream()
                .filter(u -> u.getUsername().startsWith("t1idor_"))
                .forEach(userRepository::delete);
        for (int i = 1; i <= 2; i++) {
            compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, i).ifPresent(c -> {
                c.setStatus("EMPTY");
                compartmentRepository.save(c);
            });
        }
    }

    @Test
    @DisplayName("T1: khách A gửi kèm SĐT của B để xin OTP đơn của B ⇒ 403, OTP của B không đổi và không lộ")
    void khongXinDuocOtpDonNguoiKhac() throws Exception {
        HttpResponse<String> res = post("/api/pickup/request-otp?orderId=" + ORD_B
                + "&customerPhone=" + PHONE_B, null, tokenA);

        assertEquals(403, res.statusCode(), res.body());
        PickupCredential credB = credentialRepository.findByOrder_OrderId(ORD_B).orElseThrow();
        assertEquals(OTP_B, credB.getOtpCode(), "OTP của B không được bị tạo lại bởi A");
        assertFalse(res.body().matches("(?s).*\"data\"\\s*:\\s*\"\\d{6}\".*"),
                "Response không được chứa OTP: " + res.body());
    }

    @Test
    @DisplayName("T1: chủ đơn xin OTP không cần gửi SĐT (lấy từ tài khoản) ⇒ 200 và nhận mã")
    void chuDonXinOtpDuoc() throws Exception {
        HttpResponse<String> res = post("/api/pickup/request-otp?orderId=" + ORD_A, null, tokenA);

        assertEquals(200, res.statusCode(), res.body());
        String otpMoi = credentialRepository.findByOrder_OrderId(ORD_A).orElseThrow().getOtpCode();
        assertTrue(res.body().contains(otpMoi), "Chủ đơn phải nhận được OTP mới: " + res.body());
    }

    @Test
    @DisplayName("T1: khách A dùng đúng OTP của B (kèm orderId) ⇒ bị từ chối, đơn B vẫn DEPOSITED")
    void khongMoDuocNganNguoiKhacKemOrderId() throws Exception {
        HttpResponse<String> res = post("/api/pickup/verify", verifyBody(ORD_B, OTP_B), tokenA);

        // Cùng mã + thông điệp với "không có đơn ở tủ này" ⇒ không thành kênh dò đơn người khác.
        assertEquals(404, res.statusCode(), res.body());
        assertTrue(res.body().contains("Không tìm thấy đơn hàng tại trạm tủ này"), res.body());
        assertEquals("DEPOSITED", orderRepository.findById(ORD_B).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("T1: khách A dùng đúng OTP của B (không orderId) ⇒ bị từ chối, đơn B vẫn DEPOSITED")
    void khongMoDuocNganNguoiKhacKhongOrderId() throws Exception {
        HttpResponse<String> res = post("/api/pickup/verify", verifyBody(null, OTP_B), tokenA);

        // Cùng mã + thông điệp với "mã sai" ⇒ không lộ rằng mã đó đúng là của một đơn khác.
        assertEquals(409, res.statusCode(), res.body());
        assertTrue(res.body().contains("Mã OTP/QR không chính xác hoặc đã hết hạn"), res.body());
        assertEquals("DEPOSITED", orderRepository.findById(ORD_B).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("T1: chủ đơn verify đúng OTP của mình ⇒ 200, đơn sang PICKUP_OPENED")
    void chuDonVerifyDuoc() throws Exception {
        HttpResponse<String> res = post("/api/pickup/verify", verifyBody(ORD_A, "246802"), tokenA);

        assertEquals(200, res.statusCode(), res.body());
        assertEquals("PICKUP_OPENED", orderRepository.findById(ORD_A).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("T2: khách A đọc GET /api/orders/{id} đơn của B (không gửi phone) ⇒ 403; đơn của mình ⇒ 200")
    void khongDocDuocDonNguoiKhac() throws Exception {
        HttpResponse<String> donB = get("/api/orders/" + ORD_B, tokenA);
        assertEquals(403, donB.statusCode(), donB.body());
        assertFalse(donB.body().contains("LOCKER_HN_06"), "Không được lộ tủ/ngăn của B: " + donB.body());

        HttpResponse<String> donA = get("/api/orders/" + ORD_A, tokenA);
        assertEquals(200, donA.statusCode(), donA.body());
        assertTrue(donA.body().contains(ORD_A), donA.body());
    }

    @Test
    @DisplayName("T2: kiosk-events của khách chỉ có sự kiện đơn của mình + CUSTOMER_METHOD_CHOSEN")
    void kioskEventsChiCuaMinh() throws Exception {
        long moc = kioskEventService.latestSeq();
        kioskEventService.record(LOCKER, KioskEventService.PICKUP_SUCCESS, ORD_B, null, 2, null, "của B");
        kioskEventService.record(LOCKER, KioskEventService.PICKUP_SUCCESS, ORD_A, null, 1, null, "của A");
        kioskEventService.record(LOCKER, KioskEventService.CUSTOMER_METHOD_CHOSEN, null, null, null, null, "otp");

        HttpResponse<String> res = get("/api/pickup/kiosk-events?after=" + moc, tokenA);
        assertEquals(200, res.statusCode(), res.body());
        assertFalse(res.body().contains(ORD_B), "Khách A không được thấy sự kiện của B: " + res.body());
        assertTrue(res.body().contains(ORD_A), res.body());
        assertTrue(res.body().contains(KioskEventService.CUSTOMER_METHOD_CHOSEN), res.body());
    }

    // ------------------------------------------------------------------ helpers

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String verifyBody(String orderId, String otp) {
        return "{\"lockerId\":\"" + LOCKER + "\",\"authMethod\":\"OTP\",\"code\":\"" + otp + "\""
                + (orderId != null ? ",\"orderId\":\"" + orderId + "\"" : "") + "}";
    }

    private User saveUser(String username, String phone) {
        return userRepository.save(User.builder().username(username).password("x")
                .fullName("T1 " + username).phone(phone).role("CUSTOMER").build());
    }

    private String saveSession(User u, String token) {
        authSessionRepository.save(AuthSession.builder().token(token).user(u).role(u.getRole())
                .expiresAt(LocalDateTime.now().plusHours(1)).revoked(false).build());
        return token;
    }

    private void saveDepositedOrder(String id, int compIndex, String phone, String qr, String otp) {
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment comp = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, compIndex).orElseThrow();
        comp.setStatus("OCCUPIED");
        compartmentRepository.save(comp);
        Order order = orderRepository.save(Order.builder()
                .orderId(id).customerName("Khách T1").customerPhone(phone)
                .deliveryType("LOCKER").locker(locker).compartment(comp)
                .expectedDate(LocalDate.now()).status("DEPOSITED")
                .depositedAt(LocalDateTime.now()).expiryDeadline(LocalDateTime.now().plusDays(1))
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện T1").build());
        credentialRepository.save(PickupCredential.builder()
                .order(order).qrToken(qr).otpCode(otp).isUsed(false).failedAttempts(0)
                .expiredAt(LocalDateTime.now().plusDays(1))
                .otpExpiredAt(LocalDateTime.now().plusMinutes(5))
                .build());
    }

    private HttpResponse<String> post(String path, String json, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .POST(json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (json != null) b.header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
