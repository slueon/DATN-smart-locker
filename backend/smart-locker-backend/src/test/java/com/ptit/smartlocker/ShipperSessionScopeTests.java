package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.ShipperDTO;
import com.ptit.smartlocker.entity.*;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.repository.*;
import com.ptit.smartlocker.service.MqttService;
import com.ptit.smartlocker.service.ShipperService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — Đợt 2, T10: phiên shipper đã xác thực phải có hạn, gắn đúng tủ và đúng shipper.
 *
 * <p>Lỗi cũ: {@code isVerified} chỉ reset khi shipper bấm lấy QR lần sau, hạn là năm 9999. API nạp/thu
 * hồi không so tủ của token với tủ của đơn; luồng quét nhãn đơn trên MQTT chỉ hỏi "tủ có token đã xác
 * thực nào không" chứ không hỏi token đó có phải của shipper được giao đơn.
 */
@SpringBootTest
@Transactional
class ShipperSessionScopeTests {

    private static final String LOCKER = "LOCKER_HN_04";

    @Autowired private ShipperService shipperService;
    @Autowired private MqttService mqttService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private CommandLogRepository commandLogRepository;

    private User shipperA;

    @BeforeEach
    void setUp() {
        shipperA = userRepository.save(User.builder().username("t10_shipper_a").password("x")
                .fullName("T10 A").phone("0990310001").role("SHIPPER").build());
        userRepository.save(User.builder().username("t10_shipper_b").password("x")
                .fullName("T10 B").phone("0990310002").role("SHIPPER").build());
        Compartment c = comp();
        c.setStatus("EMPTY");
        compartmentRepository.save(c);
        orderRepository.save(Order.builder()
                .orderId("ORD-T10").customerName("Khách T10").customerPhone("0990310009")
                .deliveryType("LOCKER").locker(lockerRepository.findById(LOCKER).orElseThrow())
                .expectedDate(LocalDate.now()).status("PENDING").assignedShipper(shipperA)
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện T10").build());
    }

    @Test
    @DisplayName("T10: token xác thực ở tủ KHÁC ⇒ không nạp được đơn của tủ này")
    void tokenTuKhacKhongNapDuoc() {
        token("SHIP-T10-A", "t10_shipper_a", "LOCKER_HN_03", LocalDateTime.now().plusMinutes(10));

        assertThrows(AccessDeniedException.class, () -> shipperService.depositPackage(deposit("SHIP-T10-A"),
                "t10_shipper_a"));
        assertEquals("PENDING", orderRepository.findById("ORD-T10").orElseThrow().getStatus());
    }

    @Test
    @DisplayName("T10: phiên đã hết hạn ⇒ không nạp được, báo quét lại")
    void phienHetHanKhongNapDuoc() {
        token("SHIP-T10-A", "t10_shipper_a", LOCKER, LocalDateTime.now().minusMinutes(1));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> shipperService.depositPackage(deposit("SHIP-T10-A"), "t10_shipper_a"));
        assertTrue(ex.getMessage().contains("hết hạn"), ex.getMessage());
    }

    @Test
    @DisplayName("T10: quét QR ở tủ ⇒ phiên có hạn (không còn năm 9999)")
    void quetQrDatHanPhien() {
        token("SHIP-T10-NEW", "t10_shipper_a", null, LocalDateTime.of(9999, 12, 31, 23, 59, 59)).setIsVerified(false);

        shipperService.verifyDynamicToken(LOCKER, "SHIP-T10-NEW");

        LocalDateTime han = tokenRepository.findByDynamicToken("SHIP-T10-NEW").orElseThrow().getExpiredAt();
        assertTrue(han.isBefore(LocalDateTime.now().plusHours(2)), "Phiên phải có hạn ngắn, đang là " + han);
        assertTrue(han.isAfter(LocalDateTime.now()), "Phiên vừa quét phải còn hiệu lực");
    }

    @Test
    @DisplayName("T10: quét nhãn đơn đã đặt trước của shipper A khi chỉ shipper B xác thực ở tủ ⇒ không mở")
    void quetNhanDonCuaShipperKhacKhongMo() {
        Order o = orderRepository.findById("ORD-T10").orElseThrow();
        Compartment c = comp();
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        o.setCompartment(c);
        o.setTrackingCode("TRACK-T10");
        o.setShipperReservedAt(LocalDateTime.now());
        o.setReserveExpiresAt(LocalDateTime.now().plusHours(2));
        orderRepository.save(o);
        token("SHIP-T10-B", "t10_shipper_b", LOCKER, LocalDateTime.now().plusMinutes(10));
        long truoc = commandLogRepository.count();

        // LOCKER_HN_04 là tủ ảo nên không có id firmware; topic phẳng + locker_id = id tủ trong DB.
        mqttService.messageArrived("ptit/qr/order", new MqttMessage(
                ("{\"locker_id\":\"" + LOCKER + "\",\"qr\":\"TRACK-T10\"}").getBytes(StandardCharsets.UTF_8)));

        assertEquals(truoc, commandLogRepository.count(),
                "Shipper B không được mở ngăn của đơn giao cho shipper A");
    }

    // ------------------------------------------------------------------ helpers

    private ShipperIdentityToken token(String value, String shipperId, String lockerId, LocalDateTime han) {
        return tokenRepository.save(ShipperIdentityToken.builder().shipperId(shipperId).dynamicToken(value)
                .createdAt(LocalDateTime.now()).expiredAt(han).isVerified(true).lockerId(lockerId).build());
    }

    private ShipperDTO.DepositPackageRequest deposit(String token) {
        ShipperDTO.DepositPackageRequest r = new ShipperDTO.DepositPackageRequest();
        r.setLockerId(LOCKER);
        r.setDynamicToken(token);
        r.setOrderId("ORD-T10");
        r.setWeightGrams(500.0);
        r.setIsDoorClosed(true);
        return r;
    }

    private Compartment comp() {
        return compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 1).orElseThrow();
    }
}
