package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.AuthSession;
import com.ptit.smartlocker.entity.DeviceEvent;
import com.ptit.smartlocker.entity.User;
import com.ptit.smartlocker.repository.AuthSessionRepository;
import com.ptit.smartlocker.repository.DeviceEventRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review 2026-11 — T3: {@code GET /api/mqtt/recent-logs} chỉ cho ADMIN và che payload chứa mã.
 *
 * <p>Lỗi cũ: mọi vai trò đã đăng nhập (kể cả CUSTOMER) đọc được toàn bộ {@code device_events},
 * trong đó payload {@code HW_MQTT_QR_SHIPPER} là mã QR shipper cố định.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RecentLogsAccessTests {

    private static final String SECRET = "SHIPQR-T3-BI-MAT-123";

    @Value("${local.server.port}") private int port;

    @Autowired private UserRepository userRepository;
    @Autowired private AuthSessionRepository authSessionRepository;
    @Autowired private DeviceEventRepository deviceEventRepository;
    @Autowired private LockerRepository lockerRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void setUp() {
        tearDown();
        for (String role : new String[]{"CUSTOMER", "SHIPPER", "ADMIN"}) {
            User u = userRepository.save(User.builder().username("t3logs_" + role.toLowerCase())
                    .password("x").fullName("T3 " + role).phone("09901300" + role.length()).role(role).build());
            authSessionRepository.save(AuthSession.builder().token("T3LOGS-TOKEN-" + role).user(u).role(role)
                    .expiresAt(LocalDateTime.now().plusHours(1)).revoked(false).build());
        }
        deviceEventRepository.save(DeviceEvent.builder()
                .locker(lockerRepository.findById("LOCKER_HN_06").orElseThrow())
                .eventType("HW_MQTT_QR_SHIPPER")
                .eventPayload("{\"qr\":\"" + SECRET + "\"}")
                .createdAt(LocalDateTime.now())
                .build());
    }

    @AfterEach
    void tearDown() {
        deviceEventRepository.findAll().stream()
                .filter(e -> e.getEventPayload() != null && e.getEventPayload().contains(SECRET))
                .forEach(deviceEventRepository::delete);
        authSessionRepository.findAll().stream()
                .filter(s -> s.getToken().startsWith("T3LOGS-TOKEN"))
                .forEach(authSessionRepository::delete);
        userRepository.findAll().stream()
                .filter(u -> u.getUsername().startsWith("t3logs_"))
                .forEach(userRepository::delete);
    }

    @Test
    @DisplayName("T3: CUSTOMER và SHIPPER gọi recent-logs ⇒ 403, không lộ mã QR shipper")
    void khongPhaiAdminBiChan() throws Exception {
        for (String role : new String[]{"CUSTOMER", "SHIPPER"}) {
            HttpResponse<String> res = get("T3LOGS-TOKEN-" + role);
            assertEquals(403, res.statusCode(), role + ": " + res.body());
            assertFalse(res.body().contains(SECRET), role + " không được thấy mã: " + res.body());
        }
    }

    @Test
    @DisplayName("T3: ADMIN gọi được nhưng payload chứa mã QR shipper bị che")
    void adminThayNhungBiChe() throws Exception {
        HttpResponse<String> res = get("T3LOGS-TOKEN-ADMIN");
        assertEquals(200, res.statusCode(), res.body());
        assertTrue(res.body().contains("HW_MQTT_QR_SHIPPER"), "Sự kiện vẫn phải có trong log: " + res.body());
        assertFalse(res.body().contains(SECRET), "Mã QR shipper phải bị che: " + res.body());
    }

    private HttpResponse<String> get(String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/mqtt/recent-logs"))
                .header("Authorization", "Bearer " + token).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
