package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.KioskEvent;
import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.PickupCredential;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.PickupCredentialRepository;
import com.ptit.smartlocker.service.KioskEventService;
import com.ptit.smartlocker.service.MqttService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — T4: {@code pickup_success} KHÔNG được tự chốt đơn khi chưa có phiên lấy hàng.
 *
 * <p>Lỗi cũ: nhánh "di sản" trong {@code handleCompartmentEvent} — khi ngăn không có đơn
 * {@code PICKUP_OPENED}, một bản tin {@code pickup_success} (giả, trên broker công cộng không xác
 * thực, hoặc lệch trạng thái) đặt ngăn {@code EMPTY}, đơn {@code DEPOSITED → COMPLETED}, mã đánh
 * dấu đã dùng. Hàng vẫn trong tủ nhưng khách mất quyền lấy, ngăn bị cấp cho đơn khác.
 *
 * <p>Mọi luồng lấy hàng hợp lệ đều đi qua {@code verifyAndPickup} ⇒ đơn {@code PICKUP_OPENED}
 * trước khi firmware mở cửa, nên bỏ nhánh này không chặn luồng thật nào.
 */
@SpringBootTest
@Transactional
class PickupSuccessWithoutSessionTests {

    private static final String LOCKER = "LOCKER_HN_01";
    private static final String ORD = "ORD-T4-NO-SESSION";

    @Autowired private MqttService mqttService;
    @Autowired private KioskEventService kioskEventService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PickupCredentialRepository credentialRepository;

    @BeforeEach
    void setUp() {
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment comp = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow();
        comp.setStatus("OCCUPIED");
        compartmentRepository.save(comp);
        Order order = orderRepository.save(Order.builder()
                .orderId(ORD).customerName("Khách T4").customerPhone("0990140001")
                .deliveryType("LOCKER").locker(locker).compartment(comp)
                .expectedDate(LocalDate.now()).status("DEPOSITED")
                .depositedAt(LocalDateTime.now()).expiryDeadline(LocalDateTime.now().plusDays(1))
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện T4").build());
        credentialRepository.save(PickupCredential.builder()
                .order(order).qrToken("QR-T4").otpCode("112233").isUsed(false).failedAttempts(0)
                .expiredAt(LocalDateTime.now().plusDays(1)).build());
    }

    @Test
    @DisplayName("T4: pickup_success khi đơn còn DEPOSITED (không có phiên) ⇒ giữ nguyên đơn, ngăn, mã")
    void khongTuChotKhiKhongCoPhien() {
        long moc = kioskEventService.latestSeq();

        String payload = "{\"locker_id\":\"Tu_1\",\"status\":\"pickup_success\",\"compartment\":1}";
        mqttService.messageArrived("ptit/Tu_1/compartment/1/event",
                new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)));

        assertEquals("DEPOSITED", orderRepository.findById(ORD).orElseThrow().getStatus(),
                "Không có phiên PICKUP_OPENED thì không được chốt COMPLETED");
        assertEquals("OCCUPIED",
                compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow().getStatus(),
                "Ngăn còn hàng không được đặt EMPTY");
        assertFalse(Boolean.TRUE.equals(credentialRepository.findByOrder_OrderId(ORD).orElseThrow().getIsUsed()),
                "Mã nhận hàng vẫn phải dùng được");
        assertTrue(kioskEventService.since(LOCKER, moc).stream().map(KioskEvent::getType)
                        .noneMatch(KioskEventService.PICKUP_SUCCESS::equals),
                "Không được báo khách 'lấy hàng thành công'");
    }
}
