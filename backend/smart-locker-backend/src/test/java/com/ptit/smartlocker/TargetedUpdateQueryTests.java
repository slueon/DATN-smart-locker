package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — Đợt 3: kiểm câu UPDATE có chọn cột trên DỮ LIỆU ĐÃ COMMIT (không
 * {@code @Transactional}), để chắc kết quả đến từ SQL chứ không từ bản entity trong bộ nhớ.
 *
 * <p>Mô phỏng đúng tình huống race: MqttService đã đọc entity, rồi luồng khác đổi DB, rồi MqttService ghi.
 */
@SpringBootTest
class TargetedUpdateQueryTests {

    private static final String LOCKER = "LOCKER_HN_08";

    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;

    private String statusTruoc;

    @BeforeEach
    void setUp() {
        statusTruoc = lockerRepository.findById(LOCKER).orElseThrow().getConnectionStatus();
    }

    @AfterEach
    void don() {
        Locker l = lockerRepository.findById(LOCKER).orElseThrow();
        l.setConnectionStatus(statusTruoc);
        lockerRepository.save(l);
        Compartment c = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 2).orElseThrow();
        c.setStatus("EMPTY");
        compartmentRepository.save(c);
    }

    @Test
    @DisplayName("touchHeartbeat: admin bật MAINTENANCE sau khi bản tin đã đọc tủ ⇒ không bị ghi về ONLINE")
    void touchHeartbeatGiuBaoTri() {
        Locker l = lockerRepository.findById(LOCKER).orElseThrow();
        l.setConnectionStatus("MAINTENANCE");
        lockerRepository.save(l);

        LocalDateTime now = LocalDateTime.now().withNano(0);
        lockerRepository.touchHeartbeat(LOCKER, now, "ONLINE");

        Locker sau = lockerRepository.findById(LOCKER).orElseThrow();
        assertEquals("MAINTENANCE", sau.getConnectionStatus());
        assertNotNull(sau.getLastHeartbeat());
    }

    @Test
    @DisplayName("compareAndSetStatus: luồng khác đã đổi ngăn sang OCCUPIED ⇒ bản tin cũ (EMPTY→...) không ghi đè")
    void compareAndSetKhongGhiDe() {
        Compartment c = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 2).orElseThrow();
        c.setStatus("OCCUPIED");
        compartmentRepository.save(c);

        int n = compartmentRepository.compareAndSetStatus(c.getCompartmentId(), "RESERVED", "EMPTY");

        assertEquals(0, n);
        assertEquals("OCCUPIED",
                compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 2).orElseThrow().getStatus());
    }

    @Test
    @DisplayName("updateSensors: chỉ ghi cột cảm biến, null giữ nguyên, KHÔNG đụng trạng thái ngăn")
    void updateSensorsChiCotCamBien() {
        Compartment c = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 2).orElseThrow();
        c.setStatus("OCCUPIED");
        c.setIsDoorClosed(true);
        compartmentRepository.save(c);

        compartmentRepository.updateSensors(c.getCompartmentId(), 321.0, null, null);

        Compartment sau = compartmentRepository.findByLocker_LockerIdAndCompIndex(LOCKER, 2).orElseThrow();
        assertEquals(321.0, sau.getCurrentWeight());
        assertTrue(sau.getIsDoorClosed(), "doorClosed=null phải giữ giá trị cũ");
        assertEquals("OCCUPIED", sau.getStatus());
    }
}
