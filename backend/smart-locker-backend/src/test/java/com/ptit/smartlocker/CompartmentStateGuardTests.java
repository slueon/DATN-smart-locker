package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.ShipperIdentityToken;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.ShipperIdentityTokenRepository;
import com.ptit.smartlocker.service.LockerService;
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
 * Review 2026-11 — Đợt 2, T6/T7/T8: bản tin cảm biến và các hàm dọn dẹp không được đè trạng thái
 * ngăn/tủ mà một luồng khác đang giữ.
 *
 * <p>Firmware {@code Tu_1} ánh xạ {@code LOCKER_HN_01}. Test chạy trong transaction, rollback sau mỗi ca.
 */
@SpringBootTest
@Transactional
class CompartmentStateGuardTests {

    private static final String LOCKER = "LOCKER_HN_01";

    @Autowired private MqttService mqttService;
    @Autowired private LockerService lockerService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private com.ptit.smartlocker.repository.UserRepository userRepository;

    private Locker locker;

    @BeforeEach
    void setUp() {
        locker = lockerRepository.findById(LOCKER).orElseThrow();
        locker.setConnectionStatus("ONLINE");
        lockerRepository.save(locker);
        for (int i = 1; i <= 2; i++) {
            Compartment c = comp(i);
            c.setStatus("EMPTY");
            compartmentRepository.save(c);
        }
    }

    // ------------------------------------------------------------------ T6

    @Test
    @DisplayName("T6: tủ đang MAINTENANCE nhận bản tin trạng thái ngăn ⇒ vẫn MAINTENANCE")
    void trangThaiNganKhongGoBaoTri() {
        locker.setConnectionStatus("MAINTENANCE");
        lockerRepository.save(locker);

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":1,\"has_item\":0}");

        Locker sau = lockerRepository.findById(LOCKER).orElseThrow();
        assertEquals("MAINTENANCE", sau.getConnectionStatus(), "Bản tin ngăn không được gỡ chế độ bảo trì");
        assertNotNull(sau.getLastHeartbeat(), "Nhịp tim vẫn phải được ghi");
    }

    // ------------------------------------------------------------------ T7

    @Test
    @DisplayName("T7: ngăn RESERVED của đơn PENDING nhận has_item:0 ⇒ vẫn RESERVED")
    void hasItemKhongNhaNganDangDatTruoc() {
        Compartment c = comp(1);
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        saveOrder("ORD-T7-RES", c, "PENDING", true);

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":1,\"has_item\":0}");

        assertEquals("RESERVED", comp(1).getStatus(), "has_item:0 không được nhả ngăn đang có đơn đặt trước");
    }

    @Test
    @DisplayName("T7: ngăn OUT_OF_SERVICE nhận has_item:1 ⇒ vẫn OUT_OF_SERVICE")
    void hasItemKhongGoNganBaoTri() {
        Compartment c = comp(1);
        c.setStatus("OUT_OF_SERVICE");
        compartmentRepository.save(c);

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":120,\"door_closed\":1,\"has_item\":1}");

        assertEquals("OUT_OF_SERVICE", comp(1).getStatus(), "Cảm biến không được gỡ bảo trì ngăn");
    }

    @Test
    @DisplayName("T7: ngăn RESERVED trống (không đơn nào giữ) nhận has_item:0 ⇒ về EMPTY như cũ")
    void hasItemVanDonNganMoCoi() {
        Compartment c = comp(1);
        c.setStatus("RESERVED");
        compartmentRepository.save(c);

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":1,\"has_item\":0}");

        assertEquals("EMPTY", comp(1).getStatus());
    }

    @Test
    @DisplayName("T7: select_compartment chọn ngăn RESERVED của đơn khác ⇒ từ chối, không gán trùng")
    void selectKhongLayNganDaDatTruocCuaDonKhac() {
        Compartment c1 = comp(1);
        c1.setStatus("RESERVED");
        compartmentRepository.save(c1);
        saveOrder("ORD-T7-A", c1, "PENDING", true);
        Order b = saveOrder("ORD-T7-B", null, "PENDING", false);
        b.setTrackingCode("TRACK-T7-B");
        orderRepository.save(b);
        tokenRepository.save(ShipperIdentityToken.builder().shipperId("shipper").dynamicToken("SHIP-T7")
                .createdAt(LocalDateTime.now()).expiredAt(LocalDateTime.now().plusMinutes(5))
                .isVerified(true).lockerId(LOCKER).build());

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":0,\"qr\":\"TRACK-T7-B\"}");

        assertNull(orderRepository.findById("ORD-T7-B").orElseThrow().getCompartment(),
                "Đơn B không được gán vào ngăn đang giữ cho đơn A");
    }

    @Test
    @DisplayName("Đợt 3: cửa mở mà shipper của đơn PENDING chưa xác thực tại tủ ⇒ không mở phiên nạp cho đơn đó")
    void cuaMoKhongMoPhienChoDonCuaShipperKhac() {
        com.ptit.smartlocker.entity.User shipperA = userRepository.save(com.ptit.smartlocker.entity.User.builder()
                .username("dot3_shipper_a").password("x").fullName("Đợt 3 A").phone("0990330001").role("SHIPPER").build());
        Compartment c = comp(1);
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        Order x = saveOrder("ORD-D3-X", c, "PENDING", false);
        x.setAssignedShipper(shipperA);
        orderRepository.save(x);
        // Chỉ shipper khác có phiên tại tủ.
        tokenRepository.save(ShipperIdentityToken.builder().shipperId("shipper").dynamicToken("SHIP-D3-OTHER")
                .createdAt(LocalDateTime.now()).expiredAt(LocalDateTime.now().plusMinutes(5))
                .isVerified(true).lockerId(LOCKER).build());

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":0,\"has_item\":0}");

        assertEquals("PENDING", orderRepository.findById("ORD-D3-X").orElseThrow().getStatus(),
                "Đơn của shipper A không được mở phiên khi A không có mặt ở tủ");
    }

    @Test
    @DisplayName("Đợt 3: cửa mở và shipper của đơn đang xác thực tại tủ ⇒ mở phiên nạp như cũ")
    void cuaMoMoPhienChoDungShipper() {
        com.ptit.smartlocker.entity.User shipperA = userRepository.save(com.ptit.smartlocker.entity.User.builder()
                .username("dot3_shipper_a2").password("x").fullName("Đợt 3 A2").phone("0990330002").role("SHIPPER").build());
        Compartment c = comp(1);
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        Order x = saveOrder("ORD-D3-Y", c, "PENDING", true);
        x.setAssignedShipper(shipperA);
        orderRepository.save(x);
        tokenRepository.save(ShipperIdentityToken.builder().shipperId("dot3_shipper_a2").dynamicToken("SHIP-D3-A2")
                .createdAt(LocalDateTime.now()).expiredAt(LocalDateTime.now().plusMinutes(5))
                .isVerified(true).lockerId(LOCKER).build());

        publish("ptit/Tu_1/compartment/1/status",
                "{\"locker_id\":\"Tu_1\",\"weight\":0,\"door_closed\":0,\"has_item\":0}");

        assertEquals("PENDING_OPENED", orderRepository.findById("ORD-D3-Y").orElseThrow().getStatus());
        assertEquals("RESERVED", comp(1).getStatus(), "Ngăn đang mở nạp không được về EMPTY");
    }

    // ------------------------------------------------------------------ T8

    @Test
    @DisplayName("T8: GET danh sách ngăn không nhả ngăn RESERVED của đơn đang PENDING_OPENED")
    void getCompartmentsKhongNhaPhienNap() {
        Compartment c = comp(1);
        c.setStatus("RESERVED");
        compartmentRepository.save(c);
        saveOrder("ORD-T8-OPEN", c, "PENDING_OPENED", true);

        lockerService.getCompartmentsByLocker(LOCKER);

        assertEquals("RESERVED", comp(1).getStatus(), "Shipper đang mở cửa nạp — ngăn không được về EMPTY");
    }

    @Test
    @DisplayName("T8: mở khẩn cấp ngăn đang PICKUP_OPENED ⇒ ngăn vẫn OCCUPIED")
    void moKhanCapKhongNhaPhienLay() {
        Compartment c = comp(1);
        c.setStatus("OCCUPIED");
        compartmentRepository.save(c);
        saveOrder("ORD-T8-PICK", c, "PICKUP_OPENED", false);

        lockerService.forceUnlockCompartment(LOCKER, 1);

        assertEquals("OCCUPIED", comp(1).getStatus(), "Khách đang lấy hàng — ngăn không được về EMPTY");
    }

    // ------------------------------------------------------------------ helpers

    private Compartment comp(int idx) {
        return compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, idx).orElseThrow();
    }

    private Order saveOrder(String id, Compartment c, String status, boolean reserved) {
        LocalDateTime now = LocalDateTime.now();
        return orderRepository.save(Order.builder()
                .orderId(id).customerName("Khách Đợt 2").customerPhone("0990200001")
                .deliveryType("LOCKER").locker(locker).compartment(c)
                .expectedDate(LocalDate.now()).status(status)
                .shipperReservedAt(reserved ? now : null)
                .reserveExpiresAt(reserved ? now.plusHours(2) : null)
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện Đợt 2").build());
    }

    private void publish(String topic, String payload) {
        mqttService.messageArrived(topic, new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
