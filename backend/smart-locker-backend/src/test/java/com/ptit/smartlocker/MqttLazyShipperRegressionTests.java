package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.*;
import com.ptit.smartlocker.repository.*;
import com.ptit.smartlocker.service.MqttService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review lần 2 (2026-11) — lỗi mới do bản sửa T10: {@code coPhienShipperChoDon} đọc
 * {@code order.getAssignedShipper().getUsername()} (quan hệ LAZY) NGOÀI transaction.
 *
 * <p>Callback MQTT thật (Paho) không có transaction ⇒ {@code LazyInitializationException}. Các test
 * cũ dùng {@code @Transactional} nên session còn mở và không bắt được lỗi. Test này cố ý KHÔNG
 * {@code @Transactional} để chạy đúng như runtime.
 */
@SpringBootTest
class MqttLazyShipperRegressionTests {

    private static final String LOCKER = "LOCKER_HN_01";
    private static final String ORD = "ORD-LAZY-REG";
    private static final String TOKEN = "SHIP-LAZY-REG";

    @Autowired private MqttService mqttService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;

    @BeforeEach
    void setUp() {
        don();
        User shipper = userRepository.save(User.builder().username("lazyreg_shipper").password("x")
                .fullName("Lazy Reg").phone("0990440001").role("SHIPPER").build());
        Compartment c = comp();
        c.setStatus("RESERVED");
        c.setIsDoorClosed(true);
        compartmentRepository.save(c);
        orderRepository.save(Order.builder().orderId(ORD).trackingCode(ORD).customerName("Khách lazy")
                .customerPhone("0990440009").deliveryType("LOCKER")
                .locker(lockerRepository.findById(LOCKER).orElseThrow()).compartment(c)
                .expectedDate(LocalDate.now()).status("PENDING").assignedShipper(shipper)
                .shipperReservedAt(LocalDateTime.now()).reserveExpiresAt(LocalDateTime.now().plusHours(2))
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện lazy").build());
        tokenRepository.save(ShipperIdentityToken.builder().shipperId("lazyreg_shipper").dynamicToken(TOKEN)
                .createdAt(LocalDateTime.now()).expiredAt(LocalDateTime.now().plusMinutes(10))
                .isVerified(true).lockerId(LOCKER).build());
    }

    @AfterEach
    void don() {
        orderRepository.findById(ORD).ifPresent(orderRepository::delete);
        tokenRepository.findByDynamicToken(TOKEN).ifPresent(tokenRepository::delete);
        userRepository.findByUsername("lazyreg_shipper").ifPresent(userRepository::delete);
        Compartment c = comp();
        c.setStatus("EMPTY");
        c.setIsDoorClosed(true);
        compartmentRepository.save(c);
    }

    @Test
    @DisplayName("Lần 2 #1: cửa mở với đơn đã giao shipper (ngoài transaction) ⇒ mở phiên PENDING_OPENED, ghi cảm biến")
    void cuaMoNgoaiTransactionMoPhienNap() {
        mqttService.messageArrived("ptit/Tu_1/compartment/1/status", new MqttMessage(
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":0,\"has_item\":0}".getBytes(StandardCharsets.UTF_8)));

        assertEquals("PENDING_OPENED", orderRepository.findById(ORD).orElseThrow().getStatus(),
                "Shipper được giao đang xác thực tại tủ ⇒ phải mở phiên nạp");
        assertFalse(comp().getIsDoorClosed(), "Trạng thái cửa phải được ghi (handler không được dừng giữa chừng)");
    }

    private Compartment comp() {
        return compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow();
    }
}
