package com.ptit.smartlocker.repository;

import com.ptit.smartlocker.entity.Locker;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LockerRepository extends JpaRepository<Locker, String> {
    List<Locker> findByConnectionStatus(String connectionStatus);

    /**
     * Review 2026-11 — ghi nhịp tim + trạng thái kết nối bằng MỘT câu UPDATE, giữ MAINTENANCE ngay
     * trong SQL. Trước đây MqttService {@code save(locker)} cả entity đọc từ đầu bản tin: admin bật
     * bảo trì trong lúc bản tin đang xử lý thì bản cũ (ONLINE) ghi đè lên.
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query("UPDATE Locker l SET l.lastHeartbeat = :now, "
            + "l.connectionStatus = CASE WHEN l.connectionStatus = 'MAINTENANCE' THEN l.connectionStatus "
            + "ELSE :status END WHERE l.lockerId = :id")
    int touchHeartbeat(@org.springframework.data.repository.query.Param("id") String id,
                       @org.springframework.data.repository.query.Param("now") java.time.LocalDateTime now,
                       @org.springframework.data.repository.query.Param("status") String status);
}
