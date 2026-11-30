package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.PickupDTO;
import com.ptit.smartlocker.entity.*;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.repository.*;
import com.ptit.smartlocker.service.PickupService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — Đợt 2, T11: bộ đếm nhập sai OTP theo trạm tủ không được lách.
 *
 * <p>Lỗi cũ: (a) khoá bộ đếm là lockerId thô, trong khi truy vấn so khớp không phân biệt hoa/thường
 * ⇒ đổi {@code LOCKER_HN_10} thành {@code locker_hn_10} là có bộ đếm mới; (b) xác thực lại đơn
 * {@code PICKUP_OPENED} của chính mình xoá sạch bộ đếm ⇒ kẻ dò mã reset được giữa các đợt thử.
 *
 * <p>Bộ đếm nằm trong bộ nhớ của bean (không rollback theo transaction) nên dọn bằng reflection ở
 * {@link #don()}; dùng tủ {@code LOCKER_HN_10} riêng cho test này.
 */
@SpringBootTest
@Transactional
class OtpBruteForceGuardTests {

    private static final String LOCKER = "LOCKER_HN_10";

    @Autowired private PickupService pickupService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PickupCredentialRepository credentialRepository;

    @BeforeEach
    void setUp() {
        don();
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment c = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow();
        c.setStatus("OCCUPIED");
        compartmentRepository.save(c);
        Order o = orderRepository.save(Order.builder()
                .orderId("ORD-T11").customerName("Khách T11").customerPhone("0990311001")
                .deliveryType("LOCKER").locker(locker).compartment(c)
                .expectedDate(LocalDate.now()).status("PICKUP_OPENED")
                .depositedAt(LocalDateTime.now()).expiryDeadline(LocalDateTime.now().plusDays(1))
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện T11").build());
        credentialRepository.save(PickupCredential.builder()
                .order(o).qrToken("QR-T11").otpCode("777111").isUsed(false).failedAttempts(0)
                .expiredAt(LocalDateTime.now().plusDays(1)).otpExpiredAt(LocalDateTime.now().plusMinutes(5))
                .build());
    }

    @AfterEach
    void don() {
        try {
            Field f = PickupService.class.getDeclaredField("lockerFailureMap");
            f.setAccessible(true);
            // Bean là proxy @Transactional ⇒ đọc trường trên object thật phía sau proxy.
            Object target = org.springframework.test.util.AopTestUtils.getTargetObject(pickupService);
            ((Map<?, ?>) f.get(target)).clear();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("T11: đổi hoa/thường lockerId không lách được khoá trạm sau 5 lần sai")
    void doiHoaThuongKhongLachDuoc() {
        String[] bienThe = {"LOCKER_HN_10", "locker_hn_10", "Locker_Hn_10", "LOCKER_hn_10", "locker_HN_10"};
        for (String id : bienThe) {
            assertThrows(BusinessException.class, () -> pickupService.verifyAndPickup(otp(id, "000000")));
        }

        BusinessException ex = assertThrows(BusinessException.class,
                () -> pickupService.verifyAndPickup(otp("lOcKeR_hN_10", "000001")));
        assertTrue(ex.getMessage().contains("tạm khóa"), "Trạm phải bị khoá chung mọi biến thể: " + ex.getMessage());
    }

    @Test
    @DisplayName("T11: mở lại đơn PICKUP_OPENED của mình không xoá bộ đếm nhập sai của trạm")
    void moLaiDonCuaMinhKhongResetBoDem() {
        for (int i = 0; i < 4; i++) {
            assertThrows(BusinessException.class, () -> pickupService.verifyAndPickup(otp(LOCKER, "000000")));
        }
        // Kẻ dò mã có đơn đang PICKUP_OPENED của chính mình — mở lại bằng mã đúng.
        pickupService.verifyAndPickup(PickupDTO.VerifyCredentialRequest.builder()
                .lockerId(LOCKER).authMethod("OTP").code("777111").orderId("ORD-T11").build());

        assertThrows(BusinessException.class, () -> pickupService.verifyAndPickup(otp(LOCKER, "000002")));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> pickupService.verifyAndPickup(otp(LOCKER, "000003")));
        assertTrue(ex.getMessage().contains("tạm khóa"), "Lần sai thứ 5 vẫn phải khoá trạm: " + ex.getMessage());
    }

    private PickupDTO.VerifyCredentialRequest otp(String lockerId, String code) {
        return PickupDTO.VerifyCredentialRequest.builder().lockerId(lockerId).authMethod("OTP").code(code).build();
    }
}
