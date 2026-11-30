package com.ptit.smartlocker;

import com.ptit.smartlocker.config.GlobalExceptionHandler;
import com.ptit.smartlocker.dto.ApiResponse;
import com.ptit.smartlocker.dto.CommandLogDTO;
import com.ptit.smartlocker.entity.CommandLog;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.User;
import com.ptit.smartlocker.repository.CommandLogRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.UserRepository;
import com.ptit.smartlocker.service.MqttService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — Đợt 3: che lỗi tầng dữ liệu và lọc lịch sử mở tủ theo shipper.
 */
@SpringBootTest
@Transactional
class ReviewDot3Tests {

    @Autowired private MqttService mqttService;
    @Autowired private CommandLogRepository commandLogRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private UserRepository userRepository;

    @Test
    @DisplayName("Đợt 3: lỗi DB (DataIntegrityViolation) ⇒ 500 câu chung, không lộ SQL/constraint")
    void cheLoiTangDuLieu() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ResponseEntity<ApiResponse<Void>> res = handler.handleRuntime(new DataIntegrityViolationException(
                "could not execute statement [Duplicate entry '0909' for key 'users.UK_phone'] [insert into users ...]"));

        assertEquals(500, res.getStatusCode().value());
        assertFalse(res.getBody().getMessage().contains("UK_phone"), res.getBody().getMessage());
        assertFalse(res.getBody().getMessage().contains("insert into"), res.getBody().getMessage());
    }

    @Test
    @DisplayName("Đợt 3: RuntimeException nghiệp vụ (tiếng Việt) vẫn trả nguyên văn 400 như cũ")
    void loiNghiepVuGiuNguyen() {
        ResponseEntity<ApiResponse<Void>> res = new GlobalExceptionHandler()
                .handleRuntime(new RuntimeException("Mã QR định danh Shipper không hợp lệ!"));

        assertEquals(400, res.getStatusCode().value());
        assertEquals("Mã QR định danh Shipper không hợp lệ!", res.getBody().getMessage());
    }

    @Test
    @DisplayName("Đợt 3: lịch sử mở tủ của SHIPPER chỉ có lệnh thuộc đơn được giao cho mình")
    void lichSuMoTuChiCuaShipper() {
        Locker locker = lockerRepository.findById("LOCKER_HN_09").orElseThrow();
        User a = userRepository.save(User.builder().username("dot3_log_a").password("x")
                .fullName("Log A").phone("0990340001").role("SHIPPER").build());
        User b = userRepository.save(User.builder().username("dot3_log_b").password("x")
                .fullName("Log B").phone("0990340002").role("SHIPPER").build());
        saveOrder("ORD-D3-LOG-A", locker, a);
        saveOrder("ORD-D3-LOG-B", locker, b);
        saveLog("CMD-D3-A", locker, "ORD-D3-LOG-A");
        saveLog("CMD-D3-B", locker, "ORD-D3-LOG-B");

        List<String> cuaA = mqttService.getCommandHistory("LOCKER_HN_09", 200, "dot3_log_a").stream()
                .map(CommandLogDTO::getOrderId).toList();
        List<String> admin = mqttService.getCommandHistory("LOCKER_HN_09", 200, null).stream()
                .map(CommandLogDTO::getOrderId).toList();

        assertTrue(cuaA.contains("ORD-D3-LOG-A"), cuaA.toString());
        assertFalse(cuaA.contains("ORD-D3-LOG-B"), "Shipper A không được thấy lệnh của đơn shipper B: " + cuaA);
        assertTrue(admin.containsAll(List.of("ORD-D3-LOG-A", "ORD-D3-LOG-B")), "ADMIN vẫn thấy toàn bộ");
    }

    private void saveOrder(String id, Locker locker, User shipper) {
        orderRepository.save(Order.builder().orderId(id).customerName("Khách log").customerPhone("0990340009")
                .deliveryType("LOCKER").locker(locker).expectedDate(LocalDate.now()).status("DEPOSITED")
                .assignedShipper(shipper).totalAmount(BigDecimal.valueOf(1000)).productName("Kiện log").build());
    }

    private void saveLog(String id, Locker locker, String orderId) {
        commandLogRepository.save(CommandLog.builder().commandId(id).locker(locker).compartmentId(1)
                .commandType("OPEN_DOOR").sentAt(LocalDateTime.now()).status("SENT")
                .triggeredBy("SHIPPER_DEPOSIT").orderId(orderId).build());
    }
}
