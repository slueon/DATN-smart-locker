package com.ptit.smartlocker;

import com.ptit.smartlocker.config.LockerDataSeeder;
import com.ptit.smartlocker.dto.ShipperDTO;
import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.ShipperIdentityToken;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.DeviceEventRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.ShipperIdentityTokenRepository;
import com.ptit.smartlocker.repository.UserRepository;
import com.ptit.smartlocker.service.MqttService;
import com.ptit.smartlocker.service.ShipperService;
import jakarta.persistence.EntityManager;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tủ thật mất kết nối: broker gửi {@code OFFLINE} thay tủ (Last Will). Trước đây hệ thống chỉ nhìn
 * nhịp tim nên tủ đã tắt vẫn hiện Online và vẫn nạp được hàng thêm hơn 5 phút.
 */
@SpringBootTest
@Transactional
class LockerOfflineTests {

    private static final String TU_THAT = "LOCKER_HN_01";
    private static final String TU_AO = "LOCKER_HN_02";
    private static final String TOKEN = "TOKEN-OFFLINE-TEST";
    private static final String MAT_KET_NOI = "đang mất kết nối";

    @Autowired private MqttService mqttService;
    @Autowired private ShipperService shipperService;
    @Autowired private LockerDataSeeder lockerDataSeeder;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private DeviceEventRepository deviceEventRepository;
    @Autowired private ShipperIdentityTokenRepository tokenRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private EntityManager entityManager;

    private void publish(String topic, String payload) {
        mqttService.messageArrived(topic, new MqttMessage(payload.getBytes(StandardCharsets.UTF_8)));
    }

    /** Mốc cách đây {@code phut} phút, cắt phần lẻ để so được với giá trị đọc lại từ CSDL. */
    private static LocalDateTime cachDay(int phut) {
        return LocalDateTime.now().minusMinutes(phut).truncatedTo(ChronoUnit.SECONDS);
    }

    private void datTu(String lockerId, String trangThai, LocalDateTime nhipTim) {
        Locker locker = lockerRepository.findById(lockerId).orElseThrow();
        locker.setConnectionStatus(trangThai);
        locker.setLastHeartbeat(nhipTim);
        lockerRepository.saveAndFlush(locker);
    }

    /** Đọc lại từ CSDL, không lấy bản đang giữ trong bộ nhớ. */
    private Locker docLai(String lockerId) {
        entityManager.flush();
        entityManager.clear();
        return lockerRepository.findById(lockerId).orElseThrow();
    }

    private Order taoDon(String orderId, String lockerId) {
        Compartment ngan = compartmentRepository.findByLocker_LockerIdAndCompIndex(lockerId, 1).orElseThrow();
        ngan.setStatus("EMPTY");
        compartmentRepository.save(ngan);
        return orderRepository.save(Order.builder()
                .orderId(orderId)
                .customerName("Khách Test")
                .customerPhone("0912345678")
                .assignedShipper(userRepository.findByUsername("shipper").orElseThrow())
                .deliveryType("LOCKER")
                .locker(ngan.getLocker())
                .compartment(ngan)
                .expectedDate(LocalDate.now())
                .status("PENDING")
                .totalAmount(BigDecimal.valueOf(50000))
                .productName("Kiện test")
                .build());
    }

    private ShipperDTO.DepositResponse napHang(String orderId, String lockerId) {
        LocalDateTime now = LocalDateTime.now();
        tokenRepository.save(ShipperIdentityToken.builder()
                .shipperId("shipper")
                .dynamicToken(TOKEN)
                .createdAt(now)
                .expiredAt(now.plusMinutes(5))
                .isVerified(true)
                .lockerId(lockerId)
                .build());
        return shipperService.depositPackage(ShipperDTO.DepositPackageRequest.builder()
                .lockerId(lockerId)
                .dynamicToken(TOKEN)
                .orderId(orderId)
                .weightGrams(0.8)
                .isDoorClosed(true)
                .build(), "shipper");
    }

    // ───────────── bản tin trạng thái ─────────────

    @Test
    @DisplayName("OFFLINE → tủ sang OFFLINE, nhịp tim giữ nguyên mốc cũ")
    void offlineKhongLamMoiNhipTim() {
        LocalDateTime nhipCuoi = cachDay(2);
        datTu(TU_THAT, "ONLINE", nhipCuoi);

        publish("ptit/Tu_1/status", "OFFLINE");

        Locker sau = docLai(TU_THAT);
        assertEquals("OFFLINE", sau.getConnectionStatus());
        assertEquals(nhipCuoi, sau.getLastHeartbeat(), "OFFLINE do broker gửi thay tủ, không phải nhịp tim");
    }

    @Test
    @DisplayName("Tủ bật lại, gửi ONLINE → về ONLINE và có nhịp tim mới")
    void onlineDuaTuTroLai() {
        datTu(TU_THAT, "OFFLINE", cachDay(10));

        publish("ptit/Tu_1/status", "ONLINE");

        Locker sau = docLai(TU_THAT);
        assertEquals("ONLINE", sau.getConnectionStatus());
        assertTrue(sau.getLastHeartbeat().isAfter(cachDay(1)));
    }

    @Test
    @DisplayName("Thiết bị lạ gửi ONLINE hoặc trạng thái ngăn → tủ thật đang tắt vẫn OFFLINE")
    void thietBiLaKhongLamTuTatThanhOnline() {
        LocalDateTime nhipCuoi = cachDay(10);
        datTu(TU_THAT, "OFFLINE", nhipCuoi);
        Compartment ngan = compartmentRepository.findByLocker_LockerIdAndCompIndex(TU_THAT, 1).orElseThrow();
        ngan.setStatus("EMPTY");
        ngan.setCurrentWeight(0.0);
        compartmentRepository.saveAndFlush(ngan);

        publish("ptit/May_La/status", "ONLINE");
        publish("ptit/status", "{\"locker_id\":\"May_La\",\"status\":\"ONLINE\"}");
        publish("ptit/compartment/1/status",
                "{\"locker_id\":\"May_La\",\"has_item\":1,\"door_closed\":1,\"weight\":999}");

        Locker sau = docLai(TU_THAT);
        assertEquals("OFFLINE", sau.getConnectionStatus());
        assertEquals(nhipCuoi, sau.getLastHeartbeat());
        Compartment nganSau = compartmentRepository.findByLocker_LockerIdAndCompIndex(TU_THAT, 1).orElseThrow();
        assertEquals("EMPTY", nganSau.getStatus());
        assertEquals(0.0, nganSau.getCurrentWeight(), 0.001);
        assertEquals(3, deviceEventRepository.findAll().stream()
                        .filter(e -> "HW_MQTT_UNMAPPED".equals(e.getEventType())
                                && e.getEventPayload() != null && e.getEventPayload().contains("May_La"))
                        .count(),
                "Bản tin của thiết bị lạ vẫn phải để lại vết để tra");
    }

    @Test
    @DisplayName("Thiết bị lạ gửi OFFLINE → tủ thật đang chạy vẫn ONLINE")
    void thietBiLaKhongLamTuDangChayThanhOffline() {
        datTu(TU_THAT, "ONLINE", cachDay(0));

        publish("ptit/May_La/status", "OFFLINE");

        assertEquals("ONLINE", docLai(TU_THAT).getConnectionStatus());
    }

    @Test
    @DisplayName("Khởi động lại backend → tủ thật vẫn OFFLINE, tủ ảo về ONLINE")
    void khoiDongLaiGiuOffline() {
        datTu(TU_THAT, "OFFLINE", cachDay(1));
        datTu(TU_AO, "OFFLINE", null);

        lockerDataSeeder.run();

        assertEquals("OFFLINE", docLai(TU_THAT).getConnectionStatus());
        assertEquals("ONLINE", docLai(TU_AO).getConnectionStatus());
    }

    // ───────────── chặn giao hàng ─────────────

    @Test
    @DisplayName("Nạp hàng vào tủ thật vừa mất kết nối → bị chặn dù nhịp tim còn mới")
    void napHangVaoTuOfflineBiChan() {
        datTu(TU_THAT, "OFFLINE", cachDay(1));
        taoDon("ORD-OFFLINE-NAP", TU_THAT);

        BusinessException ex = assertThrows(BusinessException.class, () -> napHang("ORD-OFFLINE-NAP", TU_THAT));

        assertTrue(ex.getMessage().contains(MAT_KET_NOI), ex.getMessage());
        assertEquals("PENDING", orderRepository.findById("ORD-OFFLINE-NAP").orElseThrow().getStatus());
        assertEquals("EMPTY", compartmentRepository
                .findByLocker_LockerIdAndCompIndex(TU_THAT, 1).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("Chọn tủ thật vừa mất kết nối cho đơn → bị chặn dù nhịp tim còn mới")
    void chonTuOfflineBiChan() {
        datTu(TU_THAT, "OFFLINE", cachDay(1));
        taoDon("ORD-OFFLINE-CHON", TU_AO);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> shipperService.assignLocker("ORD-OFFLINE-CHON", TU_THAT));

        assertTrue(ex.getMessage().contains(MAT_KET_NOI), ex.getMessage());
        assertEquals(TU_AO, orderRepository.findById("ORD-OFFLINE-CHON").orElseThrow().getLocker().getLockerId());
    }

    @Test
    @DisplayName("Tủ ảo không có thiết bị → không bị chặn dù cột ghi OFFLINE")
    void tuAoKhongBiChan() {
        datTu(TU_AO, "OFFLINE", null);
        taoDon("ORD-OFFLINE-AO", TU_AO);

        assertTrue(napHang("ORD-OFFLINE-AO", TU_AO).isSuccess());
    }
}
