package com.ptit.smartlocker.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** GĐ79 — mỗi luồng mở tủ gửi đúng chế độ trong {@code locker/open = <idx>,<chế độ>}. */
class LockerOpenModeTests {

    @Test
    @DisplayName("Nạp → deposit, nhận → pickup, thu hồi → reclaim, mở khẩn cấp → emergency")
    void moiLuongMotCheDo() {
        assertEquals("deposit", MqttService.cheDoLenh("SHIPPER_DEPOSIT"));
        assertEquals("pickup", MqttService.cheDoLenh("CUSTOMER_PICKUP"));
        assertEquals("reclaim", MqttService.cheDoLenh("SHIPPER_RECALL"));
        assertEquals("emergency", MqttService.cheDoLenh("EMERGENCY_OVERRIDE"));
    }

    @Test
    @DisplayName("Không rõ nguồn hoặc null ⇒ pickup như trước")
    void nguonKhacGiuPickup() {
        assertEquals("pickup", MqttService.cheDoLenh(null));
        assertEquals("pickup", MqttService.cheDoLenh("API_MANUAL"));
        assertEquals("reclaim", MqttService.cheDoLenh("shipper_recall"));
    }
}
