package com.ptit.smartlocker;

import com.ptit.smartlocker.entity.Compartment;
import com.ptit.smartlocker.entity.Locker;
import com.ptit.smartlocker.repository.CompartmentRepository;
import com.ptit.smartlocker.repository.LockerRepository;
import com.ptit.smartlocker.service.LockerService;
import com.ptit.smartlocker.service.MqttService;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Broker chỉ giữ MỘT bản tin retained cho {@code maintenance/compartment}, nên mỗi bản tin phải mang
 * trạng thái cả hai ngăn. Trước đây khoá ngăn 1 rồi ngăn 2 thì broker chỉ còn {@code 1,1}: tủ mất điện
 * bật lại là ngăn 1 tự thoát bảo trì.
 */
@SpringBootTest
@Transactional
class MaintenanceRetainedPayloadTests {

    private static final String LOCKER_ID = "LOCKER_HN_01";
    private static final String TOPIC_NGAN = "ptit/Tu_1/maintenance/compartment";
    private static final String TOPIC_TU = "ptit/Tu_1/maintenance/locker";

    @TestConfiguration
    static class MockMqttClientConfig {
        @Bean
        @Primary
        MqttClient mockMqttClientBaoTri() {
            MqttClient client = mock(MqttClient.class);
            when(client.isConnected()).thenReturn(true);
            return client;
        }
    }

    @Autowired private LockerService lockerService;
    @Autowired private LockerRepository lockerRepository;
    @Autowired private CompartmentRepository compartmentRepository;
    @MockitoSpyBean private MqttService mqttService;

    @BeforeEach
    void setUp() {
        datNgan(1, "EMPTY");
        datNgan(2, "EMPTY");
        clearInvocations(mqttService);
    }

    private void datNgan(int compIndex, String status) {
        Compartment c = compartmentRepository
                .findByLocker_LockerIdAndCompIndex(LOCKER_ID, compIndex).orElseThrow();
        c.setStatus(status);
        compartmentRepository.saveAndFlush(c);
    }

    private void khoa(int compIndex, boolean lock) {
        clearInvocations(mqttService);
        lockerService.setCompartmentMaintenance(LOCKER_ID, compIndex, lock, "TEST", null, "admin");
    }

    @Test
    @DisplayName("Khoá/mở từng ngăn → bản tin retained luôn mang trạng thái cả hai ngăn")
    void banTinMangTrangThaiCaHaiNgan() {
        khoa(1, true);
        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,1,1,0", 1, true);
        khoa(2, true);
        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,1,1,1", 1, true);
        khoa(1, false);
        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,0,1,1", 1, true);
        khoa(2, false);
        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,0,1,0", 1, true);
    }

    @Test
    @DisplayName("Ngăn có hàng hoặc đang giữ chỗ không bị gửi nhầm là bảo trì")
    void nganCoHangKhongPhaiBaoTri() {
        datNgan(2, "OCCUPIED");
        khoa(1, true);
        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,1,1,0", 1, true);
    }

    @Test
    @DisplayName("Backend vừa khởi động → gửi trạng thái bảo trì ngay, không đợi tới lần nối lại")
    void khoiDongGuiTrangThai() {
        datNgan(1, "OUT_OF_SERVICE");

        mqttService.init();

        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,1,1,0", 1, true);
        verify(mqttService).publishRawMessage(TOPIC_TU, "0", 1, true);
    }

    @Test
    @DisplayName("Nối lại broker → gửi lại trạng thái bảo trì trong DB, chỉ cho tủ thật")
    void noiLaiBrokerGuiLaiTrangThai() {
        datNgan(1, "OUT_OF_SERVICE");
        datNgan(2, "OUT_OF_SERVICE");
        Locker locker = lockerRepository.findById(LOCKER_ID).orElseThrow();
        locker.setConnectionStatus("MAINTENANCE");
        lockerRepository.saveAndFlush(locker);

        mqttService.connectComplete(true, "tcp://test");

        verify(mqttService).publishRawMessage(TOPIC_NGAN, "0,1,1,1", 1, true);
        verify(mqttService).publishRawMessage(TOPIC_TU, "1", 1, true);
        verify(mqttService, never())
                .publishRawMessage(contains("Tu_2/maintenance"), anyString(), anyInt(), anyBoolean());
    }
}
