package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.KioskEvent;
import com.ptit.smartlocker.entity.*;
import com.ptit.smartlocker.repository.*;
import com.ptit.smartlocker.service.KioskEventService;
import com.ptit.smartlocker.service.MqttService;
import com.ptit.smartlocker.service.ShipperService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Test tầng MQTT — phần phức tạp nhất của backend (MqttService ~1037 dòng)
 * và trước đây KHÔNG có test nào.
 *
 * <p>Hai lỗi bảo mật thật đã từng lọt vào bản chạy được vì thiếu đúng những test
 * dưới đây:
 * <ul>
 *   <li>{@code QR_send} mở được tủ dù chưa có shipper xác thực</li>
 *   <li>{@code select_compartment} mở cửa và lấy ngăn do client chọn</li>
 * </ul>
 *
 * <p>Gọi vào {@code messageArrived} (cửa vào công khai duy nhất), đúng đường mà
 * bản tin MQTT thật đi qua. MQTT đã tắt trong {@code src/test/resources/application.properties}
 * nên không có lệnh nào phát xuống tủ phần cứng thật.
 */
@SpringBootTest
@Transactional
class MqttTopicRoutingTests {

    @Autowired private MqttService mqttService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private CommandLogRepository commandLogRepository;
    @Autowired private DeviceEventRepository deviceEventRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private KioskEventService kioskEventService;
    @Autowired private ShipperService shipperService;
    @Autowired private UserRepository userRepository;
    @Autowired private com.ptit.smartlocker.repository.PickupCredentialRepository credentialRepository;

    /**
     * Spy trên {@link MqttService} để bắt được các lần gọi {@code publishRawMessage}.
     *
     * <p>Vì sao bắt buộc phải spy: trong test `mqtt.enabled=false` nên `mqttClient` là null,
     * {@code publishRawMessage} không làm gì cả — nếu không spy thì KHÔNG thể quan sát
     * payload {@code verified/order} mà chỉ kiểm được gián tiếp qua `command_logs`.
     */
    @MockitoSpyBean private MqttService mqttServiceSpy;

    private Locker locker;

    @BeforeEach
    void setUp() {
        locker = lockerRepository.findById("LOCKER_HN_01").orElse(null);
        assertNotNull(locker, "Seed data phải có LOCKER_HN_01 (chạy seed.sql hoặc LockerDataSeeder)");
    }

    /** Gửi một bản tin MQTT giả vào đúng đường xử lý thật. */
    private void publish(String topic, String payload) {
        mqttService.messageArrived(topic, new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private Order taoDonCoMaVanDon(String orderId, String trackingCode, Integer compartmentIndex) {
        Order order = taoDonPending(orderId, compartmentIndex);
        order.setTrackingCode(trackingCode);
        return orderRepository.save(order);
    }

    /** Các sự kiện Kiosk PHÁT SINH SAU mốc {@code moc} của đúng tủ này. */
    private List<KioskEvent> suKienSau(long moc) {
        return kioskEventService.since(locker.getLockerId(), moc);
    }

    private List<String> loaiSuKienSau(long moc) {
        return suKienSau(moc).stream().map(KioskEvent::getType).collect(Collectors.toList());
    }

    private Order taoDonPending(String orderId, Integer compartmentIndex) {
        Compartment comp = null;
        if (compartmentIndex != null) {
            comp = compartmentRepository
                    .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), compartmentIndex)
                    .orElse(null);
        }
        Order order = Order.builder()
                .orderId(orderId)
                .customerName("Khách Test")
                .customerPhone("0912345678")
                .deliveryType("LOCKER")
                .locker(locker)
                .compartment(comp)
                .expectedDate(LocalDate.now())
                .status("PENDING")
                .totalAmount(BigDecimal.valueOf(50000))
                .productName("Kiện test")
                .build();
        return orderRepository.save(order);
    }

    private long demCommandLog() {
        return commandLogRepository.count();
    }

    private long demDeviceEvent() {
        return deviceEventRepository.count();
    }

    /**
     * Dựng một đơn ĐỦ ĐIỀU KIỆN NẠP — chính là tổ hợp mà test cũ bỏ sót.
     *
     * <p>Đủ 4 điều kiện để {@code handleOrderScan} đi tới nhánh mở tủ:
     * {@code status=PENDING}, {@code compartment != null}, {@code shipper_reserved_at != null},
     * {@code orders.locker_id} = tủ nhận bản tin. Thiếu {@code shipperReservedAt} thì hàm
     * {@code return} sớm ở {@code ready.isEmpty()} và khối {@code hasActiveShipperVerification}
     * KHÔNG BAO GIỜ chạy — đó đúng là lý do test cũ vô nghĩa.
     */
    private Order taoDonDaDatTruoc(String orderId, String trackingCode, int compartmentIndex) {
        Compartment comp = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), compartmentIndex)
                .orElseThrow();
        comp.setStatus("RESERVED");
        compartmentRepository.save(comp);

        Order order = Order.builder()
                .orderId(orderId)
                .customerName("Khách Test")
                .customerPhone("0912345678")
                .deliveryType("LOCKER")
                .locker(locker)
                .compartment(comp)
                .expectedDate(LocalDate.now())
                .status("PENDING")
                .totalAmount(BigDecimal.valueOf(50000))
                .productName("Kiện test")
                .trackingCode(trackingCode)
                .shipperReservedAt(LocalDateTime.now().minusMinutes(1))
                .build();
        return orderRepository.save(order);
    }

    /** Tạo token CHƯA quét (đúng trạng thái sau khi shipper bấm "Xem mã QR định danh"). */
    private ShipperIdentityToken taoTokenChuaQuet(String dynamicToken) {
        LocalDateTime now = LocalDateTime.now();
        ShipperIdentityToken token = ShipperIdentityToken.builder()
                .shipperId("shipper")
                .dynamicToken(dynamicToken)
                .createdAt(now)
                .expiredAt(now.plusMinutes(5))
                .isVerified(false)
                .build();
        return tokenRepository.save(token);
    }

    /** Tạo phiên shipper đã xác thực tại một tủ cụ thể. */
    private ShipperIdentityToken taoPhienShipper(String dynamicToken, String lockerId) {
        LocalDateTime now = LocalDateTime.now();
        ShipperIdentityToken token = ShipperIdentityToken.builder()
                .shipperId("shipper")
                .dynamicToken(dynamicToken)
                .createdAt(now)
                .expiredAt(now.plusMinutes(5))
                .isVerified(true)
                .lockerId(lockerId)
                .build();
        return tokenRepository.save(token);
    }

    /** Các payload đã được phát tới các topic kết thúc bằng {@code /verified/order}. */
    private List<String> cacPayloadVerifiedOrder() {
        ArgumentCaptor<String> topicCap = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> payloadCap = ArgumentCaptor.forClass(String.class);
        verify(mqttServiceSpy, atLeastOnce())
                .publishRawMessage(topicCap.capture(), payloadCap.capture(), anyInt());
        List<String> topics = topicCap.getAllValues();
        List<String> payloads = payloadCap.getAllValues();
        return java.util.stream.IntStream.range(0, Math.min(topics.size(), payloads.size()))
                .filter(i -> topics.get(i).endsWith("/verified/order"))
                .mapToObj(payloads::get)
                .collect(Collectors.toList());
    }

    // ─────────────────────────────────────────────────────────────
    // 1. PHÂN LOẠI TOPIC — sai một chữ là tủ không giao tiếp
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Topic lạ được ghi nhận là UNCLASSIFIED để truy vết, không im lặng bỏ qua")
    void topicLaDuocGhiNhanDeTruyVet() {
        // Hành vi có chủ đích: bản tin không khớp hợp đồng nào vẫn được ghi 1 dòng
        // HW_MQTT_UNCLASSIFIED. Không im lặng nuốt mất, vì khi tủ "không giao tiếp được"
        // thì đây chính là dấu vết duy nhất để biết firmware đang gửi topic gì.
        publish("ptit/khong_biet_day_la_gi/abc", "{}");

        boolean coUnclassified = deviceEventRepository.findAll().stream()
                .anyMatch(e -> "HW_MQTT_UNCLASSIFIED".equals(e.getEventType()));
        assertTrue(coUnclassified,
                "Topic không thuộc hợp đồng phải được ghi HW_MQTT_UNCLASSIFIED để debug");
    }

    @Test
    @DisplayName("Downlink do chính backend phát bị bỏ qua (chống echo, không tự xử lý lại)")
    void downlinkCuaChinhMinhBiBoQua() {
        long truoc = demDeviceEvent();
        // ptit/Tu_1/verified/shipper là DOWNLINK (topic riêng từng tủ) → backend nghe lại phải bỏ qua
        publish("ptit/Tu_1/verified/shipper", "1");
        assertEquals(truoc, demDeviceEvent(),
                "Nghe lại downlink của chính mình không được sinh event");
    }

    @Test
    @DisplayName("Heartbeat dạng JSON có locker_id: nhận đúng, cập nhật connection_status")
    void heartbeatJsonCoLockerId() {
        publish("ptit/status", "{\"locker_id\":\"Tu_1\",\"status\":\"ONLINE\"}");
        Locker sau = lockerRepository.findById(locker.getLockerId()).orElseThrow();
        assertEquals("ONLINE", sau.getConnectionStatus(),
                "Heartbeat JSON phải được map đúng tủ qua locker_id");
    }

    // ─────────────────────────────────────────────────────────────
    // 2. QR_SEND — LỖI BẢO MẬT THẬT ĐÃ TỪNG XẢY RA
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("QR_send khi CHƯA có shipper xác thực: KHÔNG được mở tủ")
    void qrSendKhongCoXacThucThiKhongMoTu() {
        taoDonPending("ORD-TEST-NOAUTH", 1);
        long cmdTruoc = demCommandLog();

        publish("ptit/QR_send", "ORD-TEST-NOAUTH");

        assertEquals(cmdTruoc, demCommandLog(),
                "Chưa quét QR shipper mà đã mở tủ là lỗ hổng bảo mật (đã từng xảy ra thật)");
    }

    @Test
    @DisplayName("QR_send với đơn không tồn tại: không mở tủ, không lỗi")
    void qrSendDonKhongTonTai() {
        long cmdTruoc = demCommandLog();
        publish("ptit/QR_send", "ORD-KHONG-CO-THAT");
        assertEquals(cmdTruoc, demCommandLog(), "Đơn không tồn tại không được phát lệnh mở");
    }

    // ─────────────────────────────────────────────────────────────
    // 3. SELECT_COMPARTMENT — LỖI BẢO MẬT THẬT ĐÃ TỪNG XẢY RA
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("select_compartment KHÔNG được phát lệnh mở tủ (tủ tự mở bằng phần cứng)")
    void selectCompartmentKhongPhatLenhMo() {
        Order don = taoDonPending("ORD-TEST-SELECT", null);
        // Task 2: select_compartment chỉ được GHI NHẬN khi có phiên shipper còn hiệu lực tại đúng
        // tủ. Test này kiểm "không phát lệnh mở", nên cần phiên hợp lệ để đi qua nhánh ghi nhận.
        taoPhienShipper("SHIP-TEST-SELECT", locker.getLockerId());
        long cmdTruoc = demCommandLog();

        // Kể cả khi có shipper đã xác thực, backend vẫn KHÔNG được ra lệnh mở:
        // theo MQTT_GUIDE.md dòng 71/127, firmware tự mở ngăn tại thao tác chọn.
        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":0,\"qr\":\"ORD-TEST-SELECT\"}");

        assertEquals(cmdTruoc, demCommandLog(),
                "Backend không được phát lệnh mở cho select_compartment — đây là lỗi đã vá");
        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertNotNull(sau.getCompartment(), "Ngăn Kiosk chọn phải được ghi nhận vào đơn");
        assertEquals(1, sau.getCompartment().getCompIndex(),
                "compartment gửi lên là 0-based, DB lưu 1-based → phải là ngăn 1");
    }

    // ─────────────────────────────────────────────────────────────
    // 4. VERIFIED/ORDER — LÕI TÍNH NĂNG ĐẶT TRƯỚC (T3)
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Quét mã đơn CHƯA đặt trước: không có chỗ nào để phát verified/order=1")
    void donChuaDatTruocKhongMoTu() {
        // Đơn có ngăn (do checkout gán) nhưng shipper_reserved_at = NULL
        taoDonPending("ORD-TEST-CHUADAT", 1);
        long cmdTruoc = demCommandLog();

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"ORD-TEST-CHUADAT\"}");

        assertEquals(cmdTruoc, demCommandLog(),
                "Đơn chưa đặt trước (shipper_reserved_at NULL) không được tự mở tủ");
    }

    @Test
    @DisplayName("Quét mã đơn đã DEPOSITED: không mở lại")
    void donDaDepositedKhongMoLai() {
        Order don = taoDonPending("ORD-TEST-DA-GUI", 1);
        don.setStatus("DEPOSITED");
        orderRepository.save(don);
        long cmdTruoc = demCommandLog();

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"ORD-TEST-DA-GUI\"}");

        assertEquals(cmdTruoc, demCommandLog(), "Đơn đã DEPOSITED không được mở tủ lần nữa");
    }

    // ─────────────────────────────────────────────────────────────
    // 4b. XÁC THỰC SHIPPER — nhánh THẬT SỰ chạy khi đơn đã đặt trước
    //
    // Bộ test cũ chỉ có `qrSendKhongCoXacThucThiKhongMoTu` với đơn KHÔNG có
    // `shipper_reserved_at`, nên `handleOrderScan` return sớm và khối
    // `hasActiveShipperVerification` chưa bao giờ được thực thi — xoá cả khối đó
    // mà test vẫn PASS. Ba test dưới đây khoá đúng nhánh đó, cả hai chiều.
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Đơn ĐÃ đặt trước nhưng CHƯA có phiên shipper: không mở tủ, phát verified/order=-1")
    void donDaDatTruocKhongCoPhienShipperThiKhongMo() {
        taoDonDaDatTruoc("ORD-TEST-AUTH-NO", "TRACK-AUTH-NO", 1);
        // KHÔNG tạo ShipperIdentityToken nào → findActiveVerifiedTokensForLocker trả rỗng.
        long cmdTruoc = demCommandLog();
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-AUTH-NO\"}");

        // (1) Không được phát lệnh mở: đây là assertion bắt được việc xoá khối xác thực,
        //     vì nếu khối bị xoá thì publishCommand chạy và command_logs +1.
        assertEquals(cmdTruoc, demCommandLog(),
                "Đơn đã đặt trước nhưng chưa có phiên shipper thì KHÔNG được mở tủ");

        // (2) Đơn phải giữ nguyên PENDING.
        Order sau = orderRepository.findById("ORD-TEST-AUTH-NO").orElseThrow();
        assertEquals("PENDING", sau.getStatus(), "Đơn không được đổi trạng thái");

        // (3) Phải phát THẬT -1 (R3) — im lặng thì TFT treo chờ, còn 0 thì TFT cho chọn ngăn trống.
        List<String> payloads = cacPayloadVerifiedOrder();
        assertTrue(payloads.contains("-1"),
                "Thiếu phiên shipper phải phát verified/order=-1, thực tế: " + payloads);
        assertFalse(payloads.contains("0"),
                "Không được phát verified/order=0 (TFT sẽ cho mở ngăn trống), thực tế: " + payloads);
        assertFalse(payloads.contains("1"),
                "Không được phát verified/order=1 khi chưa có phiên shipper, thực tế: " + payloads);
    }

    @Test
    @DisplayName("Đơn ĐÃ đặt trước + CÓ phiên shipper đúng tủ: mở đúng ngăn, phát verified/order=1")
    void donDaDatTruocCoPhienShipperThiMoDungNgan() {
        taoDonDaDatTruoc("ORD-TEST-AUTH-OK", "TRACK-AUTH-OK", 1);
        taoPhienShipper("SHIP-TEST-AUTH-OK", locker.getLockerId());
        long cmdTruoc = demCommandLog();
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-AUTH-OK\"}");

        // Đối chứng dương: nếu ai đó chặn mọi trường hợp thì test A vẫn pass nhưng test này FAIL.
        assertEquals(cmdTruoc + 1, demCommandLog(),
                "Có phiên shipper hợp lệ thì phải phát đúng 1 lệnh mở");
        CommandLog cmd = commandLogRepository.findAll().stream()
                .filter(c -> c.getLocker() != null
                        && locker.getLockerId().equals(c.getLocker().getLockerId()))
                .reduce((a, b) -> b)
                .orElseThrow(() -> new AssertionError("Không thấy command_log của LOCKER_HN_01"));
        assertEquals("OPEN_DOOR", cmd.getCommandType(), "Lệnh phải là OPEN_DOOR");
        assertEquals(1, cmd.getCompartmentId(), "Phải mở đúng ngăn 1 của đơn");

        List<String> payloads = cacPayloadVerifiedOrder();
        assertTrue(payloads.contains("1"),
                "Có phiên shipper hợp lệ phải phát verified/order=1, thực tế: " + payloads);
    }

    @Test
    @DisplayName("Phiên shipper xác thực tại TỦ KHÁC: không mở (khoá lỗi cross-locker)")
    void phienShipperDangKyTaiTuKhacThiKhongMo() {
        taoDonDaDatTruoc("ORD-TEST-AUTH-KHAC-TU", "TRACK-AUTH-KHAC-TU", 1);
        // Phiên hợp lệ nhưng đăng ký tại LOCKER_HN_03, không phải tủ của đơn.
        taoPhienShipper("SHIP-TEST-AUTH-KHAC-TU", "LOCKER_HN_03");
        long cmdTruoc = demCommandLog();
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-AUTH-KHAC-TU\"}");

        assertEquals(cmdTruoc, demCommandLog(),
                "Phiên xác thực ở tủ khác KHÔNG được mở tủ này");
        List<String> payloads = cacPayloadVerifiedOrder();
        assertFalse(payloads.contains("1"),
                "Không được phát verified/order=1 khi phiên thuộc tủ khác, thực tế: " + payloads);
    }

    @Test
    @DisplayName("Quét đơn khác khi ngăn 2 đã đặt trước: báo tủ ngăn 2 đang giữ TRƯỚC verified/order=0")
    void quetDonKhacThiBaoTuNganDangGiu() {
        taoDonDaDatTruoc("ORD-GIU-A", "TRACK-GIU-A", 2);
        taoDonCoMaVanDon("ORD-GIU-B", "TRACK-GIU-B", null);
        taoPhienShipper("SHIP-GIU", locker.getLockerId());
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-GIU-B\"}");

        InOrder thuTu = inOrder(mqttServiceSpy);
        thuTu.verify(mqttServiceSpy).publishRawMessage("ptit/Tu_1/reserved/compartment", "1,1", 1);
        thuTu.verify(mqttServiceSpy).publishRawMessage("ptit/Tu_1/verified/order", "0", 1);
        verify(mqttServiceSpy).publishRawMessage("ptit/Tu_1/reserved/compartment", "0,0", 1);
    }

    @Test
    @DisplayName("Huỷ đặt trước rồi quét lại: báo tủ ngăn đã nhả")
    void nhaNganRoiQuetLaiThiBaoTuNganTrong() {
        Order a = taoDonDaDatTruoc("ORD-NHA-A", "TRACK-NHA-A", 2);
        a.setAssignedShipper(userRepository.save(User.builder().username("nha_ngan_shipper").password("x")
                .fullName("Shipper Nhả Ngăn").phone("0990330009").role("SHIPPER").build()));
        orderRepository.save(a);
        shipperService.cancelReserve(a.getOrderId(), "nha_ngan_shipper");
        taoDonCoMaVanDon("ORD-NHA-B", "TRACK-NHA-B", null);
        taoPhienShipper("SHIP-NHA", locker.getLockerId());
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-NHA-B\"}");

        verify(mqttServiceSpy).publishRawMessage("ptit/Tu_1/reserved/compartment", "1,0", 1);
    }

    @Test
    @DisplayName("Mã không tồn tại dù ĐÃ có phiên shipper: phát -1, không phát 0")
    void maKhongTonTaiThiPhatAmMot() {
        taoPhienShipper("SHIP-MA-SAI", locker.getLockerId());
        clearInvocations(mqttServiceSpy);

        publish("ptit/qr/order", "{\"locker_id\":\"Tu_1\",\"qr\":\"MA-KHONG-CO-THAT\"}");

        List<String> payloads = cacPayloadVerifiedOrder();
        assertTrue(payloads.contains("-1"), "Mã sai phải phát -1, thực tế: " + payloads);
        assertFalse(payloads.contains("0"), "Phát 0 thì TFT cho mở ngăn trống, thực tế: " + payloads);
    }

    @Test
    @DisplayName("Đặt trước xong: chỉ báo tủ SAU khi commit")
    void datTruocBaoTuSauCommit() {
        taoDonPending("ORD-BAO-TU", null);
        Compartment c = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 2).orElseThrow();
        c.setStatus("EMPTY");
        compartmentRepository.save(c);
        clearInvocations(mqttServiceSpy);

        shipperService.reserveCompartment("ORD-BAO-TU", null, 2, 1);
        verify(mqttServiceSpy, never()).publishRawMessage("ptit/Tu_1/reserved/compartment", "1,1", 1);

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        verify(mqttServiceSpy).publishRawMessage("ptit/Tu_1/reserved/compartment", "1,1", 1);
    }

    @Test
    @DisplayName("Nghe lại reserved/compartment của chính mình: bỏ qua")
    void ngheLaiReservedThiBoQua() {
        long truoc = demDeviceEvent();
        publish("ptit/Tu_1/reserved/compartment", "1,1");
        assertEquals(truoc, demDeviceEvent());
    }

    // ─────────────────────────────────────────────────────────────
    // 4c. SELECT_COMPARTMENT THEO MÃ VẬN ĐƠN + SỰ KIỆN KIOSK (task 2)
    //
    // Firmware gửi `qr` là mã IN TRÊN NHÃN, và chỉ gửi sau khi tự mở ngăn. Code cũ chỉ tra
    // order_id nên mọi ca thật đều "không tìm thấy đơn"; nó cũng ghi ngăn kể cả khi không có
    // phiên shipper. Năm test dưới đây khoá đúng hành vi mới.
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("select_compartment bằng MÃ VẬN ĐƠN + có phiên shipper: gắn đúng ngăn, không lệnh mở")
    void selectCompartmentBangMaVanDonCoPhienShipperThiGanNgan() {
        Order don = taoDonCoMaVanDon("ORD-SEL-A", "TRACK-SEL-A", null);
        taoPhienShipper("SHIP-SEL-A", locker.getLockerId());
        long cmdTruoc = demCommandLog();

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":1,\"qr\":\"TRACK-SEL-A\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertNotNull(sau.getCompartment(),
                "Tra bằng tracking_code phải ra đơn và gắn được ngăn");
        assertEquals(2, sau.getCompartment().getCompIndex(),
                "compartment trong payload là 0-based → DB 1-based, tức ngăn 2");
        assertEquals(cmdTruoc, demCommandLog(),
                "KHÔNG được phát lệnh mở: tủ đã tự mở bằng phần cứng");
    }

    @Test
    @DisplayName("DOWNLINK vs UPLINK dưới {dev}/locker/: chỉ 'open' là downlink, còn lại phải xử lý")
    void chiLockerOpenMoiLaDownlink() {
        // BUG ĐÃ SỬA 13/11: trước đây `seg[1] == "locker"` là coi downlink và bỏ qua, nên firmware
        // đổi sang topic có {dev} thì `select_compartment` bị nuốt im lặng — không gán ngăn, không
        // có sự kiện COMPARTMENT_SELECTED cho web, log không một dòng.
        //
        // Test này dùng topic CÓ {dev} (khác các test cũ dùng topic phẳng) để bắt đúng lỗi đó.

        // UPLINK: phải được xử lý → gắn được ngăn cho đơn.
        Order don = taoDonCoMaVanDon("ORD-DEV-A", "TRACK-DEV-A", null);
        taoPhienShipper("SHIP-DEV-A", locker.getLockerId());

        publish("ptit/Tu_1/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":0,\"qr\":\"TRACK-DEV-A\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertNotNull(sau.getCompartment(),
                "select_compartment có {dev} là UPLINK — phải xử lý, không được coi là downlink");
        assertEquals(1, sau.getCompartment().getCompIndex(),
                "compartment 0-based → ngăn 1");
    }

    @Test
    @DisplayName("UPLINK khác dưới {dev}/locker/ (scan_order_qr/request) không bị nuốt")
    void scanOrderQrRequestCoDevKhacKhongBiNuot() {
        // `{dev}/locker/scan_order_qr/request` cũng là uplink. Kiểm bằng cách: sau khi xoá sạch
        // lỗi, bản tin phải sinh event HW_MQTT (được router xử lý) chứ không bị return sớm.
        long moc = demDeviceEvent();

        publish("ptit/Tu_1/locker/scan_order_qr/request",
                "{\"locker_id\":\"Tu_1\",\"action\":\"scan_order_qr\"}");

        assertTrue(demDeviceEvent() > moc,
                "scan_order_qr/request có {dev} phải vào router (sinh device_event), "
                        + "không được bị coi là downlink rồi bỏ qua");
    }

    @Test
    @DisplayName("select_compartment khi KHÔNG có phiên shipper: không ghi ngăn, không phát lệnh")
    void selectCompartmentKhongCoPhienShipperThiKhongGhi() {
        Order don = taoDonCoMaVanDon("ORD-SEL-B", "TRACK-SEL-B", null);
        long cmdTruoc = demCommandLog();
        long moc = kioskEventService.latestSeq();

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":0,\"qr\":\"TRACK-SEL-B\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertNull(sau.getCompartment(), "Không có phiên shipper thì KHÔNG được ghi ngăn");
        assertEquals(cmdTruoc, demCommandLog(), "Vẫn không phát lệnh mở ở nhánh này");
        assertFalse(loaiSuKienSau(moc).contains(KioskEventService.COMPARTMENT_SELECTED),
                "Không ghi nhận thì cũng không báo COMPARTMENT_SELECTED cho web");
    }

    @Test
    @DisplayName("select_compartment đổi ngăn cho đơn CHƯA đặt trước: ngăn cũ RESERVED → EMPTY")
    void selectCompartmentDoiNganDonChuaDatTruocThiNhaNganCu() {
        // Ngăn cũ do checkout gán chỉ là gợi ý. Đơn chưa đặt trước được phép đổi ngăn, và ngăn cũ
        // đang RESERVED phải nhả về EMPTY — nếu không ngăn đó bị khoá vĩnh viễn.
        Compartment cu = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 1).orElseThrow();
        cu.setStatus("RESERVED");
        compartmentRepository.save(cu);

        Order don = taoDonCoMaVanDon("ORD-SEL-C", "TRACK-SEL-C", 1);
        taoPhienShipper("SHIP-SEL-C", locker.getLockerId());

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":1,\"qr\":\"TRACK-SEL-C\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertEquals(2, sau.getCompartment().getCompIndex(),
                "Đơn chưa đặt trước phải được đổi sang ngăn Kiosk vừa chọn (1-based = 2)");
        Compartment compCu = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 1).orElseThrow();
        assertEquals("EMPTY", compCu.getStatus(), "Ngăn cũ đang RESERVED phải được nhả về EMPTY");
    }

    // ─────────────────────────────────────────────────────────────
    // 5. HEARTBEAT DẠNG CHUỖI THUẦN (firmware hiện tại đang gửi kiểu này)
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("Sau khi chọn ngăn, deposit_success chuyển đơn sang DEPOSITED và báo sự kiện")
    void depositSuccessSauKhiChonNganThiDonDeposited() {
        // Luồng đầy đủ của firmware: chọn ngăn → bỏ hàng, đóng cửa → cảm biến báo nạp xong.
        Order don = taoDonCoMaVanDon("ORD-SEL-D", "TRACK-SEL-D", null);
        taoPhienShipper("SHIP-SEL-D", locker.getLockerId());

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":1,\"qr\":\"TRACK-SEL-D\"}");

        long moc = kioskEventService.latestSeq();
        publish("ptit/compartment/2/event",
                "{\"locker_id\":\"Tu_1\",\"compartment\":2,\"status\":\"deposit_success\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertEquals("DEPOSITED", sau.getStatus(),
                "deposit_success trên ngăn 2 phải chuyển đơn (đang ở ngăn 2) sang DEPOSITED");
        assertNotNull(sau.getDepositedAt(), "Phải ghi thời điểm nạp");

        assertTrue(suKienSau(moc).stream()
                        .anyMatch(e -> KioskEventService.DEPOSIT_SUCCESS.equals(e.getType())
                                && don.getOrderId().equals(e.getOrderId())),
                "Phải ghi DEPOSIT_SUCCESS kèm orderId để web hiện popup nạp xong; thực tế: "
                        + loaiSuKienSau(moc));
    }

    @Test
    @DisplayName("GĐ72 (#2): deposit_success đặt hạn lưu kho đúng luật và đồng bộ hạn mã nhận hàng")
    void depositSuccessDatHanLuuKhoDungLuatVaDongBoMa() {
        Order don = taoDonCoMaVanDon("ORD-SEL-G72", "TRACK-SEL-G72", null);
        credentialRepository.save(com.ptit.smartlocker.entity.PickupCredential.builder()
                .order(don)
                .qrToken("QR-SEL-G72")
                .otpCode("")
                .isUsed(false)
                .failedAttempts(0)
                .expiredAt(LocalDateTime.now().plusHours(3)) // hạn cũ lúc tạo đơn — phải bị thay
                .build());
        taoPhienShipper("SHIP-SEL-G72", locker.getLockerId());

        publish("ptit/locker/select_compartment",
                "{\"locker_id\":\"Tu_1\",\"compartment\":1,\"qr\":\"TRACK-SEL-G72\"}");
        publish("ptit/compartment/2/event",
                "{\"locker_id\":\"Tu_1\",\"compartment\":2,\"status\":\"deposit_success\"}");

        Order sau = orderRepository.findById(don.getOrderId()).orElseThrow();
        assertEquals("DEPOSITED", sau.getStatus());
        assertEquals(com.ptit.smartlocker.service.ShipperService.hanLuuKho(sau.getDepositedAt()),
                sau.getExpiryDeadline(), "Hạn lưu kho phải là hết 24h00 ngày hôm sau (trước GĐ72: now + 2 ngày)");
        assertEquals(sau.getExpiryDeadline(),
                credentialRepository.findByOrder_OrderId(don.getOrderId()).orElseThrow().getExpiredAt(),
                "Hạn mã nhận hàng phải đồng bộ với hạn lưu kho");
    }

    @Test
    @DisplayName("Heartbeat plaintext 'ONLINE' vẫn cập nhật nhịp tim (không được bỏ qua)")
    void heartbeatPlaintextVanCapNhatNhipTim() {
        // Firmware hiện tại publish ptit/Tu_1/status với payload "ONLINE" (không JSON, không locker_id).
        // Nếu bỏ qua thì dashboard admin báo tủ offline sai.
        Locker truoc = lockerRepository.findById(locker.getLockerId()).orElseThrow();
        truoc.setConnectionStatus("OFFLINE");
        truoc.setLastHeartbeat(null);
        lockerRepository.save(truoc);

        publish("ptit/Tu_1/status", "ONLINE");

        Locker sau = lockerRepository.findById(locker.getLockerId()).orElseThrow();
        assertEquals("ONLINE", sau.getConnectionStatus(),
                "Payload plaintext ONLINE phải được chấp nhận");
        assertNotNull(sau.getLastHeartbeat(),
                "Nhịp tim phải được cập nhật dù payload thiếu locker_id");
    }

    @Test
    @DisplayName("Tu_2 tự ánh xạ tới LOCKER_HN_02 cho uplink và downlink")
    void deviceIdTu2DuocAnhXaTuDong() {
        Locker lockerThuHai = lockerRepository.findById("LOCKER_HN_02").orElseThrow();
        lockerThuHai.setConnectionStatus("OFFLINE");
        lockerThuHai.setLastHeartbeat(null);
        lockerRepository.save(lockerThuHai);

        publish("ptit/Tu_2/status", "ONLINE");

        Locker sau = lockerRepository.findById("LOCKER_HN_02").orElseThrow();
        assertEquals("ONLINE", sau.getConnectionStatus());
        assertNotNull(sau.getLastHeartbeat());
        assertEquals("Tu_2", mqttService.resolveDeviceId("LOCKER_HN_02"),
                "Lệnh từ backend phải dùng đúng ID thiết bị Tu_2");
    }

    // ─────────────────────────────────────────────────────────────
    // 6. TRẠNG THÁI NGĂN — chỉ số 1-based
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("compartment/N/status: N trong topic là 1-based, khớp comp_index trong DB")
    void trangThaiNgan1Based() {
        publish("ptit/compartment/2/status",
                "{\"locker_id\":\"Tu_1\",\"has_item\":1,\"door_closed\":0,\"weight\":120.5}");

        Compartment comp = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 2)
                .orElseThrow();
        assertEquals(120.5, comp.getCurrentWeight(), 0.01,
                "Cân nặng phải ghi vào ngăn 2 (N trong topic là 1-based)");
        assertFalse(comp.getIsDoorClosed(), "door_closed=0 phải ghi là cửa mở");
    }

    @Test
    @DisplayName("compartment/N/status không có locker_id: rơi về tủ mặc định nhưng vẫn ghi được")
    void trangThaiNganThieuLockerId() {
        // Firmware cũ chưa gửi locker_id — backend phải chấp nhận qua mqtt.locker.id.default
        publish("ptit/chung2004/compartment/1/status",
                "{\"has_item\":1,\"door_closed\":1,\"weight\":88.0}");

        Compartment comp = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 1)
                .orElseThrow();
        assertEquals(88.0, comp.getCurrentWeight(), 0.01,
                "Payload thiếu locker_id phải được nhận qua cấu hình prefix chung2004");
    }

    @Test
    @DisplayName("KioskEventService ghi đủ SHIPPER_VERIFIED / ORDER_VALID reserved=false / ORDER_INVALID")
    void kioskEventGhiDungSuKien() {
        Order don = taoDonCoMaVanDon("ORD-EVT", "TRACK-EVT", null);
        long moc = kioskEventService.latestSeq();

        // 1. Quét QR shipper hợp lệ → SHIPPER_VERIFIED. Token phải CHƯA quét (is_verified=false).
        taoTokenChuaQuet("SHIP-EVT-1");
        publish("ptit/qr/shipper",
                "{\"locker_id\":\"Tu_1\",\"qr\":\"SHIP-EVT-1\"}");

        // 2. Quét mã vận đơn của đơn CHƯA đặt trước → ORDER_VALID reserved=false.
        publish("ptit/qr/order",
                "{\"locker_id\":\"Tu_1\",\"qr\":\"TRACK-EVT\"}");

        List<KioskEvent> suKien = suKienSau(moc);
        List<String> loai = suKien.stream().map(KioskEvent::getType).collect(Collectors.toList());

        assertTrue(loai.contains(KioskEventService.SHIPPER_VERIFIED),
                "Quét QR shipper hợp lệ phải ghi SHIPPER_VERIFIED; thực tế: " + loai);
        assertTrue(loai.contains(KioskEventService.ORDER_VALID),
                "Quét mã vận đơn hợp lệ (chưa đặt trước + đã có phiên shipper) phải ghi ORDER_VALID; "
                        + "thực tế: " + loai);

        KioskEvent orderValid = suKien.stream()
                .filter(e -> KioskEventService.ORDER_VALID.equals(e.getType()))
                .reduce((a, b) -> b)
                .orElseThrow();
        assertEquals(Boolean.FALSE, orderValid.getReserved(),
                "Đơn chưa đặt trước phải báo reserved=false để web hiện 'chọn ngăn trên màn hình tủ'");
        assertEquals(don.getOrderId(), orderValid.getOrderId());
        assertEquals("TRACK-EVT", orderValid.getTrackingCode());
    }

    // ─────────────────────────────────────────────────────────────
    // GĐ20 — topic `receive/method`: tủ báo web khách để tự mở modal QR/OTP
    // ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("GĐ20: receive/method=qr phát sự kiện CUSTOMER_METHOD_CHOSEN mang message=qr")
    void receiveMethodQrPhatSuKienChoWebKhach() {
        long moc = kioskEventService.latestSeq();

        publish("ptit/Tu_1/receive/method", "{\"locker_id\":\"Tu_1\",\"method\":\"qr\"}");

        List<KioskEvent> suKien = suKienSau(moc);
        KioskEvent event = suKien.stream()
                .filter(e -> KioskEventService.CUSTOMER_METHOD_CHOSEN.equals(e.getType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Phải ghi CUSTOMER_METHOD_CHOSEN để web khách tự mở modal QR; thực tế: "
                                + loaiSuKienSau(moc)));
        assertEquals("qr", event.getMessage(),
                "message phải là 'qr' để web biết mở modal QR");
        assertEquals(locker.getLockerId(), event.getLockerId(),
                "Sự kiện phải gắn đúng tủ — nếu sai, web của tủ khác cũng mở modal");
    }

    @Test
    @DisplayName("GĐ20: receive/method=otp phát sự kiện với message=otp")
    void receiveMethodOtpPhatSuKienChoWebKhach() {
        long moc = kioskEventService.latestSeq();

        publish("ptit/Tu_1/receive/method", "{\"locker_id\":\"Tu_1\",\"method\":\"otp\"}");

        KioskEvent event = suKienSau(moc).stream()
                .filter(e -> KioskEventService.CUSTOMER_METHOD_CHOSEN.equals(e.getType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Phải ghi CUSTOMER_METHOD_CHOSEN với method=otp; thực tế: " + loaiSuKienSau(moc)));
        assertEquals("otp", event.getMessage());
    }

    @Test
    @DisplayName("GĐ20: receive/method giá trị lạ KHÔNG phát sự kiện Kiosk (không điều khiển UI)")
    void receiveMethodGiaTriLaKhongPhatSuKien() {
        long moc = kioskEventService.latestSeq();

        publish("ptit/Tu_1/receive/method", "{\"locker_id\":\"Tu_1\",\"method\":\"rac\"}");

        List<String> loai = loaiSuKienSau(moc);
        assertFalse(loai.contains(KioskEventService.CUSTOMER_METHOD_CHOSEN),
                "Giá trị lạ không được điều khiển giao diện khách (chỉ nhận qr|otp); thực tế: " + loai);

        // Nhưng vẫn phải có vết trong device_events để truy vết được bản tin rác.
        assertTrue(deviceEventRepository.findAll().stream()
                        .anyMatch(e -> "HW_MQTT_RECEIVE_METHOD".equals(e.getEventType())),
                "Vẫn phải ghi device_events HW_MQTT_RECEIVE_METHOD để truy vết");
    }

    @Test
    @DisplayName("GĐ20: tên cũ rec/method vẫn được nhận (tương thích firmware cũ)")
    void receiveMethodTenCuRecVanNhan() {
        long moc = kioskEventService.latestSeq();

        publish("ptit/rec/method", "{\"locker_id\":\"Tu_1\",\"method\":\"qr\"}");

        assertTrue(loaiSuKienSau(moc).contains(KioskEventService.CUSTOMER_METHOD_CHOSEN),
                "Tên cũ rec/method phải được nhận như receive/method; thực tế: " + loaiSuKienSau(moc));
    }

    // ─────────────────────────────────────────────────────────────
    // GĐ43 — MỘT LẦN NHẬN HÀNG CHỈ ĐƯỢC PHÁT ĐÚNG 1 LỆNH MỞ TỦ
    // ─────────────────────────────────────────────────────────────
    //
    // Trước GĐ43 có **2** đường cùng publish `locker/open` cho một lần khách nhận hàng:
    //   1. `PickupService.verifyAndPickup` (nhãn `CUSTOMER_PICKUP`) — nơi DUY NHẤT, giữ lại;
    //   2. nhánh Kiosk trong `MqttService` (nhãn `CUSTOMER_OTP`) — đã xoá ở GĐ43.
    // Đo thật lúc ban hành thẻ: 2 dòng `command_logs` cùng ngăn, cùng đơn, cùng giây 21:37:25.

    /** Dựng đơn DEPOSITED + credential (OTP + QR) của khách tại ngăn 1. */
    private void dungDonChoKhachNhan(String orderId, String otp, String qrToken) {
        Order order = taoDonPending(orderId, 1);
        order.setStatus("DEPOSITED");
        order.setDepositedAt(LocalDateTime.now());
        order.setExpiryDeadline(LocalDateTime.now().plusDays(2));
        orderRepository.save(order);

        Compartment comp = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(locker.getLockerId(), 1).orElseThrow();
        comp.setStatus("OCCUPIED");
        compartmentRepository.save(comp);

        credentialRepository.save(com.ptit.smartlocker.entity.PickupCredential.builder()
                .order(order)
                .qrToken(qrToken)
                .otpCode(otp)
                .isUsed(false)
                .failedAttempts(0)
                .expiredAt(LocalDateTime.now().plusMinutes(5))
                // GĐ69 — OTP có hạn RIÊNG; thiếu `otp_expired_at` thì nhánh OTP bị từ chối và
                // test đếm lệnh mở sẽ ra 0 thay vì 1.
                .otpExpiredAt(LocalDateTime.now().plusMinutes(5))
                .build());
    }

    @Test
    @DisplayName("GĐ43 (1): một lần nhập OTP tại tủ chỉ phát ĐÚNG 1 lệnh mở (trước: 2)")
    void otpChiPhatMotLenhMo() {
        dungDonChoKhachNhan("ORD-GD43-OTP", "777888", "QR-GD43-OTP");
        long cmdTruoc = demCommandLog();

        publish("ptit/receive/otp", "{\"locker_id\":\"Tu_1\",\"otp\":\"777888\"}");

        assertEquals(cmdTruoc + 1, demCommandLog(),
                "Một lần nhập OTP chỉ được phát ĐÚNG 1 lệnh mở. Trước GĐ43 là 2 vì cả "
                        + "PickupService và nhánh Kiosk cùng publishCommand");
    }

    @Test
    @DisplayName("GĐ43 (2): khách nhận bằng QR tại tủ cũng chỉ phát ĐÚNG 1 lệnh mở")
    void qrChiPhatMotLenhMo() {
        dungDonChoKhachNhan("ORD-GD43-QR", "111222", "QR-GD43-QR");
        long cmdTruoc = demCommandLog();

        publish("ptit/qr/receive", "{\"locker_id\":\"Tu_1\",\"qr\":\"QR-GD43-QR\"}");

        assertEquals(cmdTruoc + 1, demCommandLog(),
                "Nhận bằng QR cũng chỉ được 1 lệnh mở (cùng gốc với ca OTP)");
    }

    // ─────────────────────────────────────────────────────────────
    // Tủ có hàng của NHIỀU khách: receive/method phải báo đúng khách vừa nhập SĐT ở tủ
    // ─────────────────────────────────────────────────────────────

    @MockitoSpyBean private com.ptit.smartlocker.service.NotificationService notificationSpy;

    private Order taoDonDaNap(String orderId, String phone) {
        Order o = taoDonPending(orderId, null);
        o.setCustomerPhone(phone);
        o.setStatus("DEPOSITED");
        return orderRepository.save(o);
    }

    @Test
    @DisplayName("receive/method khi tủ có 2 khách: chỉ gửi cho khách vừa nhập SĐT ở tủ")
    @SuppressWarnings("unchecked")
    void receiveMethodHaiKhachChiBaoKhachVuaNhapSdt() {
        taoDonDaNap("ORD-TEST-2K-A", "0900000101");
        taoDonDaNap("ORD-TEST-2K-B", "0900000102");
        org.mockito.Mockito.doNothing().when(notificationSpy)
                .kioskMethodChosen(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());

        publish("ptit/Tu_1/receive/phone", "{\"locker_id\":\"Tu_1\",\"phone\":\"0900000102\"}");
        publish("ptit/Tu_1/receive/method", "{\"locker_id\":\"Tu_1\",\"method\":\"otp\"}");

        ArgumentCaptor<List<Order>> cap = ArgumentCaptor.forClass(List.class);
        verify(notificationSpy).kioskMethodChosen(eq(locker.getLockerId()), eq("otp"), cap.capture());
        List<String> phones = cap.getValue().stream().map(Order::getCustomerPhone).distinct().toList();
        assertEquals(List.of("0900000102"), phones,
                "Chỉ đơn của khách vừa nhập SĐT ở tủ được dùng để gửi thông báo");
    }
}
