package com.ptit.smartlocker.controller;

import com.ptit.smartlocker.dto.ApiResponse;
import com.ptit.smartlocker.dto.KioskEventDTO;
import com.ptit.smartlocker.dto.PickupDTO;
import com.ptit.smartlocker.entity.Order;
import com.ptit.smartlocker.entity.User;
import com.ptit.smartlocker.repository.OrderRepository;
import com.ptit.smartlocker.repository.UserRepository;
import com.ptit.smartlocker.service.KioskEventService;
import com.ptit.smartlocker.service.PickupService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/pickup")
public class PickupController {

    private final PickupService pickupService;
    private final KioskEventService kioskEventService;
    private final UserRepository userRepository;
    private final OrderRepository orderRepository;

    public PickupController(PickupService pickupService, KioskEventService kioskEventService,
                            UserRepository userRepository, OrderRepository orderRepository) {
        this.pickupService = pickupService;
        this.kioskEventService = kioskEventService;
        this.userRepository = userRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * Khách hàng lấy đồ tại tủ (Hỗ trợ xác thực bằng mã OTP 6 số hoặc quét mã QR qua GM65).
     *
     * <p>Không {@code catch} tại đây nữa: {@code GlobalExceptionHandler} ánh xạ
     * {@code ResourceNotFoundException → 404}, {@code BusinessException → 409}.
     * Message tiếng Việt vẫn nguyên văn nên client không phải đổi gì.
     */
    @PostMapping("/verify")
    public ResponseEntity<ApiResponse<PickupDTO.PickupResponse>> verifyPickup(
            @RequestBody PickupDTO.VerifyCredentialRequest request,
            Authentication authentication) {
        // T1 — chỉ mở được ngăn của đơn mang SĐT của chính người đăng nhập.
        PickupDTO.PickupResponse response = pickupService.verifyAndPickup(request, requireOwnerPhone(authentication));
        return ResponseEntity.ok(ApiResponse.ok(response.getMessage(), response));
    }

    /**
     * Khách hàng yêu cầu tạo mã OTP mới (hiệu lực 5 phút).
     *
     * <p>T1 (review 2026-11) — chủ đơn = SĐT trong <b>tài khoản đang đăng nhập</b>, không phải tham
     * số {@code customerPhone} (client tự gửi gì cũng được). Tham số giữ lại cho tương thích: nếu có
     * thì phải trùng SĐT tài khoản, khác ⇒ 403. OTP vẫn trả về trong response vì người nhận chắc
     * chắn là chủ đơn (giống {@code GET /api/orders/{id}?phone=} trả mã cho chủ đơn).
     */
    @PostMapping("/request-otp")
    public ResponseEntity<ApiResponse<String>> requestOtp(
            @RequestParam String orderId,
            @RequestParam(required = false) String customerPhone,
            Authentication authentication) {
        String ownerPhone = requireOwnerPhone(authentication);
        if (customerPhone != null && !customerPhone.isBlank()
                && !customerPhone.trim().equalsIgnoreCase(ownerPhone.trim())) {
            throw new AccessDeniedException("Số điện thoại không khớp với tài khoản đang đăng nhập!");
        }
        String otp = pickupService.generateNewOtp(orderId, ownerPhone);
        return ResponseEntity.ok(ApiResponse.ok("Tạo mã OTP thành công (hiệu lực 5 phút)!", otp));
    }

    /** SĐT của người đang đăng nhập; tài khoản không có SĐT thì không thể là chủ đơn nào ⇒ 403. */
    private String requireOwnerPhone(Authentication authentication) {
        String phone = authentication == null || authentication.getName() == null ? null
                : userRepository.findByUsername(authentication.getName()).map(User::getPhone).orElse(null);
        if (phone == null || phone.isBlank()) {
            throw new AccessDeniedException("Tài khoản chưa có số điện thoại nên không thể nhận hàng!");
        }
        return phone;
    }

    /**
     * GĐ20 — Sự kiện Kiosk của tủ, dành cho **web khách hàng**.
     *
     * <p><b>Vì sao khách cần endpoint này:</b> khi khách đứng ở tủ và bấm "nhận hàng bằng QR/OTP"
     * trên màn hình tủ, firmware phát {@code ptit/{dev}/receive/method}. Backend ghi sự kiện, và
     * web khách poll endpoint này để <b>tự mở</b> đúng modal (QR hoặc OTP) — khách không phải bấm
     * thêm lần nữa trên điện thoại.
     *
     * <p><b>Bảo mật — đọc kỹ trước khi mở rộng:</b> endpoint trả về sự kiện của <b>mọi khách đứng
     * cùng tủ</b> (bộ đệm gắn theo TỦ, giống {@code /api/shipper/kiosk-events}), nên nó chỉ chứa
     * {@code orderId}, {@code trackingCode}, {@code compartment}, {@code message} — <b>TUYỆT ĐỐI
     * KHÔNG được đưa {@code qrToken}/{@code otpCode} vào {@code KioskEvent}</b>. Nếu cần mã mở tủ,
     * phải đi qua {@code POST /api/pickup/request-otp} hoặc {@code GET /api/orders/{id}?phone=...},
     * nơi có kiểm chủ sở hữu theo SĐT.
     *
     * <p>Cùng kiểu trả {@link KioskEventDTO} với endpoint của shipper — không tạo DTO thứ hai, để
     * hai màn hình đọc cùng một hợp đồng.
     */
    @GetMapping("/kiosk-events")
    public ResponseEntity<ApiResponse<KioskEventDTO>> getKioskEvents(
            @RequestParam(required = false) String lockerId,
            @RequestParam(required = false) Long after,
            Authentication authentication) {
        // T2 — chỉ sự kiện của đơn thuộc chính khách (xem KioskEventService#sinceForCustomer).
        // Web poll 1,5 giây/lần: chỉ tra đơn của khách khi thật sự có sự kiện gắn đơn.
        String ownerPhone = requireOwnerPhone(authentication);
        boolean coSuKienGanDon = kioskEventService.since(lockerId, after).stream()
                .anyMatch(e -> e.getOrderId() != null);
        Set<String> ownOrderIds = !coSuKienGanDon ? Set.of()
                : orderRepository.findByCustomerPhone(ownerPhone).stream()
                        .map(Order::getOrderId).collect(Collectors.toSet());
        KioskEventDTO payload = KioskEventDTO.builder()
                .latestSeq(kioskEventService.latestSeq())
                .events(kioskEventService.sinceForCustomer(lockerId, after, ownOrderIds))
                .build();
        return ResponseEntity.ok(ApiResponse.ok("Lấy sự kiện Kiosk thành công", payload));
    }
}
