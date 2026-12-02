package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.PickupDTO;
import com.ptit.smartlocker.entity.CommandLog;
import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.PickupCredential;
import com.ptit.smartlocker.repository.CommandLogRepository;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.PickupCredentialRepository;
import com.ptit.smartlocker.service.PickupService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mở gộp (user chốt 2026-12-01) — một khách có nhiều đơn ở CÙNG một tủ: MỘT mã QR/OTP hợp lệ mở
 * hết các ngăn của khách đó; mỗi ngăn vẫn chốt riêng theo cảm biến.
 *
 * <p>Lỗi trước khi sửa: {@code verifyAndPickup} chỉ mở đúng ngăn của mã vừa khớp, khách phải lấy
 * mã thứ hai cho đơn còn lại. Dùng tủ ảo {@code LOCKER_HN_02} (2 ngăn) để không đụng tủ thật.
 */
@SpringBootTest
@Transactional
class MultiCompartmentPickupTests {

    private static final String LOCKER = "LOCKER_HN_02";
    private static final String PHONE = "0912000777";
    private static final String ORD_A = "ORD-GOP-A";
    private static final String ORD_B = "ORD-GOP-B";
    private static final String OTP_A = "135791";

    @Autowired private PickupService pickupService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PickupCredentialRepository credentialRepository;
    @Autowired private CommandLogRepository commandLogRepository;

    private Object delayCu;

    @BeforeEach
    void setUp() {
        // Lệnh mở thứ 2 bình thường trễ 1,5 s qua TaskScheduler; test phát liền để kiểm được.
        delayCu = ReflectionTestUtils.getField(pickupService, "multiOpenDelayMs");
        ReflectionTestUtils.setField(pickupService, "multiOpenDelayMs", 0L);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(pickupService, "multiOpenDelayMs", delayCu);
    }

    private void taoDon(String orderId, int compIndex, String phone, String qr, String otp, LocalDateTime hanLuuKho) {
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment comp = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, compIndex).orElseThrow();
        comp.setStatus("OCCUPIED");
        compartmentRepository.save(comp);
        orderRepository.save(Order.builder()
                .orderId(orderId)
                .customerName("Khách gộp")
                .customerPhone(phone)
                .deliveryType("LOCKER")
                .locker(locker)
                .compartment(comp)
                .expectedDate(LocalDate.now())
                .status("DEPOSITED")
                .totalAmount(BigDecimal.valueOf(1000))
                .productName("Kiện " + orderId)
                .depositedAt(LocalDateTime.now())
                .expiryDeadline(hanLuuKho)
                .build());
        credentialRepository.save(PickupCredential.builder()
                .order(orderRepository.findById(orderId).orElseThrow())
                .qrToken(qr)
                .otpCode(otp)
                .isUsed(false)
                .failedAttempts(0)
                .expiredAt(hanLuuKho)
                .otpExpiredAt(otp.isEmpty() ? null : LocalDateTime.now().plusMinutes(5))
                .build());
    }

    private PickupDTO.PickupResponse nhapOtpTaiKiosk(String otp) {
        return pickupService.verifyAndPickup(PickupDTO.VerifyCredentialRequest.builder()
                .lockerId(LOCKER).authMethod("OTP").code(otp).build());
    }

    private List<Integer> nganDaPhatLenh(String orderId) {
        return commandLogRepository.findByLocker_LockerIdOrderBySentAtDesc(LOCKER).stream()
                .filter(c -> orderId.equals(c.getOrderId()) && "CUSTOMER_PICKUP".equals(c.getTriggeredBy()))
                .map(CommandLog::getCompartmentId).toList();
    }

    private String status(String orderId) {
        return orderRepository.findById(orderId).orElseThrow().getStatus();
    }

    @Test
    @DisplayName("Mở gộp: OTP của đơn A mở cả ngăn #1 (A) và ngăn #2 (B) cùng khách; cả hai PICKUP_OPENED")
    void motOtpMoHetNganCungKhach() {
        LocalDateTime han = LocalDateTime.now().plusDays(1);
        taoDon(ORD_A, 1, PHONE, "QR-GOP-A", OTP_A, han);
        taoDon(ORD_B, 2, PHONE, "QR-GOP-B", "", han);

        PickupDTO.PickupResponse resp = nhapOtpTaiKiosk(OTP_A);

        assertTrue(resp.isSuccess());
        assertEquals(ORD_A, resp.getOrderId());
        assertEquals(1, resp.getCompartmentIndex(), "trường cũ giữ ngăn của đơn chính (TFT/web không vỡ)");
        assertEquals(List.of(1, 2), resp.getCompartments());
        assertTrue(resp.getMessage().contains("1, 2"), resp.getMessage());
        assertEquals("PICKUP_OPENED", status(ORD_A));
        assertEquals("PICKUP_OPENED", status(ORD_B));
        assertEquals(List.of(1), nganDaPhatLenh(ORD_A));
        assertEquals(List.of(2), nganDaPhatLenh(ORD_B));
    }

    @Test
    @DisplayName("Chống IDOR: đơn của KHÁCH KHÁC cùng tủ không bị mở theo mã của mình")
    void khongMoDonKhachKhac() {
        LocalDateTime han = LocalDateTime.now().plusDays(1);
        taoDon(ORD_A, 1, PHONE, "QR-GOP-A", OTP_A, han);
        taoDon(ORD_B, 2, "0912000888", "QR-GOP-B", "", han);

        PickupDTO.PickupResponse resp = nhapOtpTaiKiosk(OTP_A);

        assertEquals(List.of(1), resp.getCompartments());
        assertEquals("DEPOSITED", status(ORD_B));
        assertTrue(nganDaPhatLenh(ORD_B).isEmpty(), "không được phát lệnh mở ngăn của người khác");
    }

    @Test
    @DisplayName("Đơn cùng khách nhưng đã QUÁ HẠN lưu kho thì không gộp")
    void khongGopDonQuaHan() {
        taoDon(ORD_A, 1, PHONE, "QR-GOP-A", OTP_A, LocalDateTime.now().plusDays(1));
        taoDon(ORD_B, 2, PHONE, "QR-GOP-B", "", LocalDateTime.now().minusMinutes(1));

        PickupDTO.PickupResponse resp = nhapOtpTaiKiosk(OTP_A);

        assertEquals(List.of(1), resp.getCompartments());
        assertEquals("DEPOSITED", status(ORD_B));
        assertTrue(nganDaPhatLenh(ORD_B).isEmpty());
    }

    @Test
    @DisplayName("Chốt riêng từng ngăn: ngăn #1 hết hàng ⇒ A COMPLETED; ngăn #2 còn hàng ⇒ chỉ B về DEPOSITED + mã mới")
    void chotRiengTungNgan() {
        LocalDateTime han = LocalDateTime.now().plusDays(1);
        taoDon(ORD_A, 1, PHONE, "QR-GOP-A", OTP_A, han);
        taoDon(ORD_B, 2, PHONE, "QR-GOP-B", "", han);
        nhapOtpTaiKiosk(OTP_A);

        Order a = orderRepository.findById(ORD_A).orElseThrow();
        Order b = orderRepository.findById(ORD_B).orElseThrow();
        assertTrue(pickupService.chotPhienLayHang(a, a.getCompartment(), false));
        assertFalse(pickupService.chotPhienLayHang(b, b.getCompartment(), true));

        assertEquals("COMPLETED", status(ORD_A));
        assertEquals("DEPOSITED", status(ORD_B));
        assertTrue(credentialRepository.findByOrder_OrderId(ORD_A).orElseThrow().getIsUsed());
        PickupCredential credB = credentialRepository.findByOrder_OrderId(ORD_B).orElseThrow();
        assertFalse(credB.getIsUsed());
        assertNotEquals("QR-GOP-B", credB.getQrToken(), "ngăn còn hàng ⇒ cấp mã mới như GĐ67");
    }

    @Test
    @DisplayName("Mã đã dùng xong (đơn A COMPLETED) không còn mở được đơn B")
    void maDaDungKhongMoLai() {
        LocalDateTime han = LocalDateTime.now().plusDays(1);
        taoDon(ORD_A, 1, PHONE, "QR-GOP-A", OTP_A, han);
        nhapOtpTaiKiosk(OTP_A);
        Order a = orderRepository.findById(ORD_A).orElseThrow();
        pickupService.chotPhienLayHang(a, a.getCompartment(), false);
        taoDon(ORD_B, 2, PHONE, "QR-GOP-B", "", han);

        assertThrows(RuntimeException.class, () -> nhapOtpTaiKiosk(OTP_A));
        assertEquals("DEPOSITED", status(ORD_B));
    }
}
