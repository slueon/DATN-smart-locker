package com.ptit.smartlocker.config;

import com.ptit.smartlocker.dto.ApiResponse;
import com.ptit.smartlocker.exception.BusinessException;
import com.ptit.smartlocker.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Ánh xạ ngoại lệ → HTTP status, dùng CHUNG một shape {@link ApiResponse}.
 *
 * <h2>Vấn đề trước đây</h2>
 * Không có {@code @ControllerAdvice} nào, và trước GĐ3 có <b>41 chỗ</b> ném {@code RuntimeException}
 * rải ở 4 service; mỗi controller lại tự {@code catch (Exception e)} rồi trả {@code badRequest}, nên
 * <b>mọi</b> lỗi đều ra 400 giống nhau: client không phân biệt được "không tìm thấy đơn" với
 * "vi phạm nghiệp vụ" hay "hệ thống lỗi".
 *
 * <p><b>Số đo hiện tại</b> (đếm bằng máy, liệt kê từng dòng trên {@code src/main}): <b>53 điểm ném lỗi</b>,
 * trong đó <b>20 đã gắn nhãn</b> (17 {@link BusinessException} → 409 + 3 {@link ResourceNotFoundException}
 * → 404, tất cả ở {@code PickupService}) và <b>33 còn là {@code RuntimeException} trần</b> → 400, gồm
 * <b>23</b> {@code throw new} + <b>10</b> {@code orElseThrow} (AuthService 10+1, ShipperService 10+4,
 * OrderService 3+3, LockerService 0+2). Con số <b>41</b> nêu trên là số đo TRƯỚC GĐ3, giữ lại để ghi
 * bối cảnh lịch sử.
 *
 * <h2>Ràng buộc KHÔNG được phá (đã đếm trước khi làm)</h2>
 * <ul>
 *   <li><b>Shape {@code ApiResponse} giữ nguyên</b> ({@code success}, {@code message}, {@code data}) —
 *       10 chỗ frontend đọc {@code err.response.data.message}.</li>
 *   <li><b>Câu message tiếng Việt giữ NGUYÊN VĂN</b> — 12 chỗ trong test phụ thuộc câu chữ.
 *       Advice này chỉ đổi HTTP status, tuyệt đối không viết lại message.</li>
 * </ul>
 *
 * <h2>Bảng ánh xạ</h2>
 * <table border="1">
 *   <tr><th>Ngoại lệ</th><th>HTTP</th></tr>
 *   <tr><td>{@link ResourceNotFoundException}</td><td>404</td></tr>
 *   <tr><td>{@link BusinessException}</td><td>409 Conflict (vi phạm nghiệp vụ vì trạng thái hiện tại)</td></tr>
 *   <tr><td>{@link IllegalArgumentException}</td><td>400</td></tr>
 *   <tr><td>{@code RuntimeException} trần (33 chỗ chưa gắn nhãn)</td><td>400 — <b>giữ đúng hành vi cũ</b></td></tr>
 *   <tr><td>Mọi {@code Exception} khác</td><td>500</td></tr>
 * </table>
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    /** Không tìm thấy đơn/tủ/ngăn/người dùng. */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(ResourceNotFoundException ex) {
        log.warn("[API 404] {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * Vi phạm nghiệp vụ: hết chỗ, sai trạng thái, đã đặt trước, mã đã khoá…
     *
     * <p>409 Conflict vì các lỗi này xảy ra khi trạng thái hiện tại của tài nguyên không cho phép
     * thao tác — khác hẳn 400 "request sai cú pháp".
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusiness(BusinessException ex) {
        log.warn("[API 409] {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * GĐ41 — lỗi QUYỀN: tài nguyên hợp lệ nhưng người gọi không được phép.
     *
     * <p>Ca dùng thật: shipper A dùng mã QR của shipper B để thu hồi hàng
     * ({@code ShipperService.recallOverduePackage}). Phải là **403**, không phải 400 — request
     * đúng cú pháp, token hợp lệ, chỉ là không thuộc tài khoản đang đăng nhập.
     *
     * <p>Đặt TRƯỚC handler {@code RuntimeException} để Spring chọn đúng kiểu cụ thể hơn
     * ({@code AccessDeniedException} là lớp con của {@code RuntimeException}; nếu không có khối
     * này thì nó rơi vào 400).
     */
    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(
            org.springframework.security.access.AccessDeniedException ex) {
        log.warn("[API 403] {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error(ex.getMessage()));
    }

    /** Tham số/đối số sai. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("[API 400] {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * {@code RuntimeException} trần — 33 chỗ chưa được gắn nhãn cụ thể.
     *
     * <p>Cố tình giữ <b>400</b> giống hành vi cũ để không phá client đang chạy: mọi thứ
     * {@code catch (Exception e) → badRequest} trước đây vẫn cho ra đúng mã đó.
     */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiResponse<Void>> handleRuntime(RuntimeException ex) {
        // Review 2026-11 — lỗi tầng dữ liệu/hệ thống (Spring DAO, JPA/Hibernate, JDBC) KHÔNG trả nguyên
        // message: nó chứa câu SQL, tên bảng, tên constraint. Chỉ RuntimeException do code nghiệp vụ tự
        // ném (message tiếng Việt cho người dùng) mới trả nguyên văn như cũ.
        if (laLoiNoiBo(ex)) {
            log.error("[API 500] Lỗi tầng dữ liệu: {}", ex.getMessage(), ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Hệ thống gặp lỗi không mong muốn. Vui lòng thử lại sau!"));
        }
        log.warn("[API 400] RuntimeException: {}", ex.getMessage());
        return ResponseEntity.badRequest().body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * Thông điệp an toàn để trả cho client từ các khối {@code catch (Exception e)} còn lại ở controller:
     * lỗi nội bộ ⇒ câu chung, lỗi nghiệp vụ ⇒ nguyên văn.
     */
    public static String thongDiepAnToan(Throwable ex) {
        if (ex == null || laLoiNoiBo(ex)) {
            if (ex != null) {
                log.error("[API] Lỗi tầng dữ liệu bị che khỏi client: {}", ex.getMessage(), ex);
            }
            return "Hệ thống gặp lỗi không mong muốn. Vui lòng thử lại sau!";
        }
        return ex.getMessage();
    }

    /** Ngoại lệ đến từ framework/DB (thông điệp kỹ thuật), không phải từ code nghiệp vụ của dự án. */
    static boolean laLoiNoiBo(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof org.springframework.dao.DataAccessException
                    || t instanceof jakarta.persistence.PersistenceException
                    || t instanceof java.sql.SQLException
                    || t.getClass().getName().startsWith("org.hibernate.")) {
                return true;
            }
            if (t.getCause() == t) break;
        }
        return false;
    }

    /** Lỗi không lường trước — 500, và ghi log kèm stack để còn điều tra. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("[API 500] Lỗi không xử lý được: {}", ex.getMessage(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error("Hệ thống gặp lỗi không mong muốn. Vui lòng thử lại sau!"));
    }
}
