package com.ptit.smartlocker;

import com.ptit.smartlocker.dto.KioskEvent;
import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Notification;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.ShipperIdentityToken;
import com.ptit.smartlocker.entity.User;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.NotificationRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.ShipperIdentityTokenRepository;
import com.ptit.smartlocker.repository.UserRepository;
import com.ptit.smartlocker.service.KioskEventService;
import com.ptit.smartlocker.service.MqttService;
import com.ptit.smartlocker.service.ShipperService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GĐ77 — THU HỒI HÀNG QUÁ HẠN Ở TỦ THẬT DO CẢM BIẾN CHỐT, không do nút bấm trên web.
 *
 * <p>Lỗi đo được trên tủ {@code Tu_1} (01–02/12): 2/3 lần thu hồi, đơn {@code COMPLETED} khi cửa còn
 * mở 5–6 giây; {@code pickup_success} / {@code item_uncollected} của tủ bị bỏ qua.
 */
@SpringBootTest
@Transactional
class ShipperRecallSensorTests {

    private static final String LOCKER = "LOCKER_HN_01";
    private static final String ORD = "ORD-GD77-OVERDUE";
    private static final String TOKEN = "SHIP-GD77-OK";
    private static final int NGAN = 1;

    @Autowired private MqttService mqttService;
    @Autowired private ShipperService shipperService;
    @Autowired private KioskEventService kioskEventService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    private User shipper;
    private long moc;

    @BeforeEach
    void setUp() {
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        Compartment comp = ngan();
        comp.setStatus("OCCUPIED");
        comp.setIsDoorClosed(true);
        comp.setCurrentWeight(194.8);
        comp.setIrDetected(false);
        compartmentRepository.save(comp);
        shipper = userRepository.findByUsername("shipper").orElseThrow();
        orderRepository.save(Order.builder()
                .orderId(ORD).customerName("Khách GĐ77").customerPhone("0990770001")
                .deliveryType("LOCKER").locker(locker).compartment(comp)
                .expectedDate(LocalDate.now()).status("OVERDUE")
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện GĐ77")
                .assignedShipper(shipper).build());
        LocalDateTime now = LocalDateTime.now();
        tokenRepository.save(ShipperIdentityToken.builder()
                .shipperId("shipper").dynamicToken(TOKEN)
                .createdAt(now).expiredAt(now.plusMinutes(5))
                .isVerified(true).lockerId(LOCKER).build());
        moc = kioskEventService.latestSeq();
    }

    /** NotificationService ghi bằng giao dịch RIÊNG: test phải đọc/dọn cũng bằng giao dịch riêng. */
    @BeforeEach
    @AfterEach
    void donThongBao() {
        giaoDichRieng().executeWithoutResult(s -> notificationRepository.deleteAll(thongBao()));
    }

    private TransactionTemplate giaoDichRieng() {
        TransactionTemplate rieng = new TransactionTemplate(transactionManager);
        rieng.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return rieng;
    }

    private List<Notification> thongBao() {
        return notificationRepository.findAll().stream().filter(n -> ORD.equals(n.getOrderId())).toList();
    }

    private Compartment ngan() {
        return compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, NGAN).orElseThrow();
    }

    private void gui(String kenh, String payload) {
        mqttService.messageArrived("ptit/Tu_1/compartment/" + NGAN + "/" + kenh,
                new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private void trangThai(int cuaDong, double can, int ir) {
        gui("status", "{\"has_item\":" + (can > 0 || ir == 1 ? 1 : 0) + ",\"ir_detected\":" + ir
                + ",\"door_closed\":" + cuaDong + ",\"weight\":" + can + ",\"locker_id\":\"Tu_1\"}");
    }

    private void moCua() {
        shipperService.openForRecall(ORD, TOKEN, "shipper");
    }

    private List<String> suKien() {
        return kioskEventService.since(LOCKER, moc).stream()
                .filter(e -> ORD.equals(e.getOrderId())).map(KioskEvent::getType).toList();
    }

    private void khangDinh(String don, String trangThaiNgan) {
        assertEquals(don, orderRepository.findById(ORD).orElseThrow().getStatus(), "Trạng thái đơn");
        assertEquals(trangThaiNgan, ngan().getStatus(), "Trạng thái ngăn");
    }

    @Test
    @DisplayName("Mở → lấy hàng → đóng cửa, ngăn trống ⇒ tự chốt COMPLETED + EMPTY, báo web đúng 1 lần")
    void dongCuaNganTrongThiChot() {
        moCua();
        trangThai(0, 194.8, 0);
        trangThai(0, 0, 0);
        khangDinh("OVERDUE", "OCCUPIED"); // hàng đã ra nhưng cửa còn mở ⇒ chưa chốt

        trangThai(1, 0, 0);
        khangDinh("COMPLETED", "EMPTY");

        // Tủ gửi thêm kết luận sau ~1 giây: không được chốt/báo lần hai.
        gui("event", "{\"status\":\"pickup_success\",\"door_closed\":1,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        assertEquals(List.of(KioskEventService.RECALL_SUCCESS), suKien());
    }

    @Test
    @DisplayName("Đóng cửa mà CÒN hàng ⇒ giữ OVERDUE + OCCUPIED, báo shipper; mở lại lấy ra thì chốt")
    void quenHangThiGiuDonRoiLayLaiDuoc() {
        moCua();
        trangThai(0, 194.8, 0);
        trangThai(1, 194.8, 0);
        gui("event", "{\"status\":\"item_uncollected\",\"weight\":194.8,\"compartment\":1,\"locker_id\":\"Tu_1\"}");

        khangDinh("OVERDUE", "OCCUPIED");
        assertTrue(suKien().contains(KioskEventService.RECALL_LEFT_BEHIND));
        assertFalse(suKien().contains(KioskEventService.RECALL_SUCCESS));
        List<Notification> tb = giaoDichRieng().execute(s -> thongBao());
        assertEquals(1, tb.size(), "Hai bản tin của tủ chỉ thành một thông báo, và không báo khách");
        assertEquals(shipper.getPhone(), tb.get(0).getRecipientPhone());

        moCua();
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        khangDinh("COMPLETED", "EMPTY");
    }

    @Test
    @DisplayName("Kiện quá nhẹ: cân 0 nhưng hồng ngoại còn thấy vật ⇒ coi là còn hàng")
    void kienNheDuaVaoHongNgoai() {
        moCua();
        trangThai(0, 0, 1);
        trangThai(1, 0, 1);
        khangDinh("OVERDUE", "OCCUPIED");
        assertEquals(List.of(KioskEventService.RECALL_LEFT_BEHIND), suKien());
    }

    @Test
    @DisplayName("Bản tin 'đang đóng' đến trước khi cửa bật ra ⇒ KHÔNG chốt")
    void chuaMoCuaThiKhongChot() {
        moCua();
        trangThai(1, 0, 0);
        khangDinh("OVERDUE", "OCCUPIED");
        assertTrue(suKien().isEmpty());
    }

    @Test
    @DisplayName("Không có lệnh thu hồi ⇒ cửa mở/đóng và pickup_success không chốt đơn quá hạn")
    void khongCoPhienThiKhongChot() {
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        gui("event", "{\"status\":\"pickup_success\",\"door_closed\":1,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        khangDinh("OVERDUE", "OCCUPIED");
        assertTrue(suKien().isEmpty());
    }

    @Test
    @DisplayName("Admin mở khẩn cấp sau lệnh thu hồi ⇒ phiên hết hiệu lực, không chốt đơn")
    void moKhanCapKhongChotThuHoi() {
        moCua();
        mqttService.publishCommand(LOCKER, NGAN, "OPEN_DOOR", "EMERGENCY_OVERRIDE", null);
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        khangDinh("OVERDUE", "OCCUPIED");
        assertTrue(suKien().isEmpty());
    }

    @Test
    @DisplayName("Mất bản tin đóng cửa ⇒ pickup_success (cửa đã đóng) vẫn chốt; cửa còn mở thì chờ")
    void pickupSuccessDoKhiMatBanTinCua() {
        moCua();
        trangThai(0, 0, 0);
        gui("event", "{\"status\":\"pickup_success\",\"door_closed\":0,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        khangDinh("OVERDUE", "OCCUPIED");
        gui("event", "{\"status\":\"pickup_success\",\"door_closed\":1,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        khangDinh("COMPLETED", "EMPTY");
    }

    @Test
    @DisplayName("Tủ thật: gọi xác nhận tay trên web ⇒ 409, đơn và ngăn giữ nguyên")
    void tuThatKhongChoXacNhanTay() {
        moCua();
        assertThrows(BusinessException.class,
                () -> shipperService.recallOverduePackage(ORD, TOKEN, "shipper"));
        khangDinh("OVERDUE", "OCCUPIED");
    }
}
