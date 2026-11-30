package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.service.ShipperService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — Đợt 2, T9: {@code chotPhienNapHang} không được ghi đè bằng entity CŨ.
 *
 * <p>Lỗi cũ: luồng MQTT đọc đơn {@code PENDING_OPENED} (không khoá, ngoài transaction) rồi truyền
 * entity đó vào {@code chotPhienNapHang}. Nếu giữa chừng shipper bấm "Xác nhận nạp" trên web và
 * {@code depositPackage} đã commit {@code DEPOSITED}/{@code OCCUPIED}, hàm chốt vẫn kiểm trạng thái
 * trên entity cũ, rồi merge: đơn về {@code PENDING}, ngăn {@code EMPTY} — hàng nằm trong ngăn mà hệ
 * thống coi là trống.
 *
 * <p>Không {@code @Transactional}: cần dữ liệu đã commit để mô phỏng hai luồng; dọn ở {@link #don()}.
 */
@SpringBootTest
class DepositSessionLostUpdateTests {

    private static final String LOCKER = "LOCKER_HN_05";
    private static final String ORD = "ORD-T9-LOST-UPDATE";

    @Autowired private ShipperService shipperService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;

    @BeforeEach
    void setUp() {
        don();
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment c = comp();
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        orderRepository.save(Order.builder()
                .orderId(ORD).customerName("Khách T9").customerPhone("0990290001")
                .deliveryType("LOCKER").locker(locker).compartment(c)
                .expectedDate(LocalDate.now()).status("PENDING_OPENED")
                .shipperReservedAt(LocalDateTime.now()).reserveExpiresAt(LocalDateTime.now().plusHours(2))
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện T9").build());
    }

    @AfterEach
    void don() {
        orderRepository.findById(ORD).ifPresent(orderRepository::delete);
        compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).ifPresent(c -> {
            c.setStatus("EMPTY");
            compartmentRepository.save(c);
        });
    }

    @Test
    @DisplayName("T9: đơn đã DEPOSITED (web chốt trước) ⇒ chốt MQTT bằng entity cũ không kéo về PENDING/EMPTY")
    void khongGhiDeBangEntityCu() {
        // Luồng MQTT đọc đơn lúc còn PENDING_OPENED.
        Order cu = orderRepository.findByIdWithCompartment(ORD).orElseThrow();
        Compartment nganCu = cu.getCompartment();

        // Trong lúc đó luồng web đã nạp xong và commit.
        Order web = orderRepository.findById(ORD).orElseThrow();
        web.setStatus("DEPOSITED");
        web.setDepositedAt(LocalDateTime.now());
        orderRepository.save(web);
        Compartment c = comp();
        c.setStatus("OCCUPIED");
        compartmentRepository.save(c);

        // Cảm biến báo cửa đóng (kiện nhẹ ⇒ conHang=false) với entity CŨ.
        boolean daNap = shipperService.chotPhienNapHang(cu, nganCu, false);

        assertFalse(daNap);
        Order sau = orderRepository.findByIdWithCompartment(ORD).orElseThrow();
        assertEquals("DEPOSITED", sau.getStatus(), "Đơn đã nạp không được bị kéo về PENDING");
        assertNotNull(sau.getCompartment(), "Đơn đã nạp không được mất ngăn");
        assertEquals("OCCUPIED", comp().getStatus(), "Ngăn có hàng không được về EMPTY");
    }

    private Compartment comp() {
        return compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow();
    }
}
