package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.ShipperIdentityToken;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.ShipperIdentityTokenRepository;
import com.ptit.smartlocker.repository.UserRepository;
import com.ptit.smartlocker.service.MqttService;
import com.ptit.smartlocker.service.ShipperService;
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
 * GĐ80 — THU HỒI Ở TỦ THẬT CHỐT BẰNG NÚT "Đã lấy hàng &amp; đóng cửa" (Hình 2.18 của đồ án), nhưng
 * backend chỉ chốt khi cảm biến xác nhận: ngăn đã mở cho đúng đơn này, cửa đã đóng, ngăn đã trống.
 *
 * <p>Lỗi đo được trên tủ {@code Tu_1} (01–02/12): 2/3 lần thu hồi, nút cũ chốt {@code COMPLETED} khi
 * cửa còn mở 5–6 giây. Đóng cửa KHÔNG còn tự chốt (GĐ77 đã gỡ).
 */
@SpringBootTest
@Transactional
class ShipperRecallSensorTests {

    private static final String LOCKER = "LOCKER_HN_01";
    private static final String ORD = "ORD-GD80-OVERDUE";
    private static final String TOKEN = "SHIP-GD80-OK";
    private static final int NGAN = 1;

    @Autowired private MqttService mqttService;
    @Autowired private ShipperService shipperService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private UserRepository userRepository;

    @BeforeEach
    void setUp() {
        Locker locker = lockerRepository.findById(LOCKER).orElseThrow();
        assertNotEquals(Boolean.TRUE, locker.getIsVirtual(), "Bộ test này dành cho tủ thật");
        Compartment comp = ngan();
        comp.setStatus("OCCUPIED");
        comp.setIsDoorClosed(true);
        comp.setCurrentWeight(194.8);
        comp.setIrDetected(false);
        compartmentRepository.save(comp);
        orderRepository.save(Order.builder()
                .orderId(ORD).customerName("Khách GĐ80").customerPhone("0990800001")
                .deliveryType("LOCKER").locker(locker).compartment(comp)
                .expectedDate(LocalDate.now()).status("OVERDUE")
                .totalAmount(BigDecimal.valueOf(1000)).productName("Kiện GĐ80")
                .assignedShipper(userRepository.findByUsername("shipper").orElseThrow()).build());
        LocalDateTime now = LocalDateTime.now();
        tokenRepository.save(ShipperIdentityToken.builder()
                .shipperId("shipper").dynamicToken(TOKEN)
                .createdAt(now).expiredAt(now.plusMinutes(5))
                .isVerified(true).lockerId(LOCKER).build());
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

    private void bamXacNhan() {
        shipperService.recallOverduePackage(ORD, TOKEN, "shipper");
    }

    /** Bấm xác nhận bị từ chối với đúng lý do; đơn và ngăn giữ nguyên. */
    private void bamXacNhanBiTuChoi(String lyDo) {
        BusinessException ex = assertThrows(BusinessException.class, this::bamXacNhan);
        assertTrue(ex.getMessage().contains(lyDo), "Lý do: " + ex.getMessage());
        khangDinh("OVERDUE", "OCCUPIED");
    }

    private void khangDinh(String don, String trangThaiNgan) {
        assertEquals(don, orderRepository.findById(ORD).orElseThrow().getStatus(), "Trạng thái đơn");
        assertEquals(trangThaiNgan, ngan().getStatus(), "Trạng thái ngăn");
    }

    @Test
    @DisplayName("Mở → lấy hàng → đóng cửa → bấm xác nhận ⇒ COMPLETED + EMPTY")
    void layHangDongCuaRoiBamThiChot() {
        moCua();
        trangThai(0, 194.8, 0);
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        khangDinh("OVERDUE", "OCCUPIED"); // đóng cửa KHÔNG tự chốt, phải bấm nút

        bamXacNhan();
        khangDinh("COMPLETED", "EMPTY");
    }

    @Test
    @DisplayName("Bấm khi cửa còn mở ⇒ từ chối (đúng lỗi đo được 01–02/12)")
    void cuaConMoThiTuChoi() {
        moCua();
        trangThai(0, 0, 0);
        bamXacNhanBiTuChoi("chưa đóng");
    }

    @Test
    @DisplayName("Đóng cửa mà còn hàng ⇒ từ chối; làm lại từ đầu, lấy hàng ra thì chốt được")
    void conHangThiTuChoiRoiLamLai() {
        moCua();
        trangThai(0, 194.8, 0);
        trangThai(1, 194.8, 0);
        bamXacNhanBiTuChoi("còn trong ngăn");

        moCua();
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        bamXacNhan();
        khangDinh("COMPLETED", "EMPTY");
    }

    @Test
    @DisplayName("Kiện quá nhẹ: cân 0 nhưng hồng ngoại còn thấy vật ⇒ coi là còn hàng")
    void kienNheDuaVaoHongNgoai() {
        moCua();
        trangThai(0, 0, 1);
        trangThai(1, 0, 1);
        bamXacNhanBiTuChoi("còn trong ngăn");
    }

    @Test
    @DisplayName("Chưa bấm mở cửa thu hồi ⇒ từ chối dù cảm biến báo ngăn trống")
    void chuaMoCuaThiTuChoi() {
        trangThai(1, 0, 0);
        bamXacNhanBiTuChoi("Chưa mở cửa");
    }

    @Test
    @DisplayName("Admin mở khẩn cấp sau lệnh thu hồi ⇒ không xác nhận thu hồi được")
    void moKhanCapSauThuHoiThiTuChoi() {
        moCua();
        mqttService.publishCommand(LOCKER, NGAN, "OPEN_DOOR", "EMERGENCY_OVERRIDE", null);
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        bamXacNhanBiTuChoi("Chưa mở cửa");
    }

    @Test
    @DisplayName("Tín hiệu của tủ (pickup_success, item_uncollected) không tự chốt thu hồi")
    void suKienTuKhongTuChot() {
        moCua();
        trangThai(0, 0, 0);
        trangThai(1, 0, 0);
        gui("event", "{\"status\":\"pickup_success\",\"door_closed\":1,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        gui("event", "{\"status\":\"item_uncollected\",\"weight\":0,\"compartment\":1,\"locker_id\":\"Tu_1\"}");
        khangDinh("OVERDUE", "OCCUPIED");
    }
}
