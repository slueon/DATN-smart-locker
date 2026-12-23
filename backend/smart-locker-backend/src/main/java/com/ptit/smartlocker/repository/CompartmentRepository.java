package com.ptit.smartlocker.repository;

import com.ptit.smartlocker.entity.Compartment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CompartmentRepository extends JpaRepository<Compartment, Integer> {
    List<Compartment> findByLocker_LockerId(String lockerId);
    Optional<Compartment> findByLocker_LockerIdAndCompIndex(String lockerId, Integer compIndex);
    List<Compartment> findByLocker_LockerIdAndSizeAndStatus(String lockerId, String size, String status);
    List<Compartment> findByLocker_LockerIdAndStatus(String lockerId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Compartment c WHERE c.locker.lockerId = :lockerId AND c.compIndex = :compIndex")
    Optional<Compartment> findWithLockByLockerIdAndCompIndex(
            @Param("lockerId") String lockerId,
            @Param("compIndex") Integer compIndex
    );

    /**
     * Khoá mọi ngăn của tủ khi đổi trạng thái bảo trì. Bản tin bảo trì mang trạng thái CẢ HAI ngăn:
     * hai admin khoá hai ngăn cùng lúc mà không khoá dòng thì bản tin sau ghi đè mất ngăn trước.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Compartment c WHERE c.locker.lockerId = :lockerId ORDER BY c.compIndex ASC")
    List<Compartment> findWithLockByLockerId(@Param("lockerId") String lockerId);

    /**
     * Khóa dòng bi quan (Pessimistic Write Lock - SELECT ... FOR UPDATE)
     * Ngăn chặn nhiều giao dịch cùng tranh chấp một ngăn tủ EMPTY
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Compartment c WHERE c.locker.lockerId = :lockerId AND c.status = :status ORDER BY c.compIndex ASC")
    List<Compartment> findWithLockByLockerIdAndStatus(
            @Param("lockerId") String lockerId,
            @Param("status") String status
    );

    /**
     * GĐ11 — nạp TOÀN BỘ ngăn của MỌI tủ trong <b>một</b> câu query, kèm {@code locker}.
     *
     * <p><b>Vì sao cần:</b> {@code GET /api/shipper/suggest-lockers} phải biết từng tủ còn bao
     * nhiêu ngăn {@code EMPTY} phù hợp cỡ kiện. Cách sai là gọi
     * {@code findByLocker_LockerIdAndStatus} trong vòng lặp 10 tủ → 10 câu SELECT (N+1). Cách sai
     * thứ hai là {@code findAll()} rồi gọi {@code c.getLockerId()}: quan hệ {@code locker} là LAZY
     * nên mỗi ngăn lại phát một SELECT nữa. {@code JOIN FETCH} gộp cả hai vào đúng 1 câu.
     */
    @Query("SELECT c FROM Compartment c JOIN FETCH c.locker ORDER BY c.locker.lockerId ASC, c.compIndex ASC")
    List<Compartment> findAllWithLocker();

    /**
     * Review 2026-11 — ghi CHỈ cột cảm biến (null = giữ nguyên giá trị cũ). Trước đây MqttService
     * {@code save(comp)} cả entity đọc từ đầu bản tin (ngoài transaction) nên ghi đè trạng thái ngăn
     * mà luồng nạp/lấy hàng vừa commit trong lúc đó (ví dụ OCCUPIED → RESERVED).
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE Compartment c SET c.currentWeight = COALESCE(:weight, c.currentWeight), "
            + "c.isDoorClosed = COALESCE(:doorClosed, c.isDoorClosed), "
            + "c.irDetected = COALESCE(:irDetected, c.irDetected) WHERE c.compartmentId = :id")
    int updateSensors(@Param("id") Integer id, @Param("weight") Double weight,
                      @Param("doorClosed") Boolean doorClosed, @Param("irDetected") Boolean irDetected);

    /**
     * Review 2026-11 — đổi trạng thái ngăn CHỈ KHI DB vẫn đúng trạng thái đã đọc (compare-and-set).
     * Trả 0 nếu luồng khác đã đổi trước ⇒ không ghi đè.
     */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE Compartment c SET c.status = :newStatus WHERE c.compartmentId = :id AND c.status = :expected")
    int compareAndSetStatus(@Param("id") Integer id, @Param("expected") String expected,
                            @Param("newStatus") String newStatus);
}
