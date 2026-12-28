package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import com.smartrent.RuoYiApplication;
import com.smartrent.rental.domain.SrDevice;
import com.smartrent.rental.domain.SrDeviceData;
import com.smartrent.rental.mapper.SrOpsMapper;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 场景 4：IoT 设备模拟异常上报命中 sr_alert_rule 自动触发告警（含正常值不误报验证）
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("IoT 设备上报命中告警规则自动触发集成测试")
class SrIotAlertIntegrationTest
{
    private static final Long SMART_LOCK_DEVICE_ID = 1L;
    private static final Long ELECTRIC_METER_DEVICE_ID = 2L;

    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrOpsMapper opsMapper;

    @Autowired
    private SrRedisService redisService;

    @AfterEach
    void cleanupCache()
    {
        redisService.evictDashboard();
    }

    @Test
    @Transactional
    @DisplayName("门锁低电量上报命中规则(<20%)自动生成重要告警并更新设备电量")
    void shouldTriggerLowBatteryAlertForSmartLock()
    {
        SrDeviceData alertData = rentalService.reportDeviceData(
                SMART_LOCK_DEVICE_ID, "电量", new BigDecimal("12.00"), "%");

        assertNotNull(alertData.getDataId(), "上报监测记录应成功落库");
        assertEquals("1", alertData.getIsAlert(), "电量 12% 低于阈值 20% 应触发告警");
        assertEquals("1", alertData.getHandleStatus(), "新告警状态应为待处理(1)");
        assertEquals("重要", alertData.getAlertLevel(), "门锁低电量规则级别应为重要");
        assertNotNull(alertData.getAlertMsg());
        assertTrue(alertData.getAlertMsg().contains("低电量"), "告警描述应包含命中的规则名称");

        SrDevice updatedDevice = opsMapper.selectDeviceById(SMART_LOCK_DEVICE_ID);
        assertEquals(12, updatedDevice.getBatteryPct(), "设备最新电量应同步更新为 12");
    }

    @Test
    @Transactional
    @DisplayName("电表瞬时功率过载命中规则(>4.5kW)触发严重告警，正常读数不触发告警")
    void shouldTriggerOverloadAlertAndIgnoreNormalReading()
    {
        SrDeviceData overload = rentalService.reportDeviceData(
                ELECTRIC_METER_DEVICE_ID, "瞬时功率", new BigDecimal("5.20"), "kW");
        assertEquals("1", overload.getIsAlert(), "瞬时功率 5.20kW 超过 4.50kW 应触发告警");
        assertEquals("严重", overload.getAlertLevel(), "瞬时功率过载应触发严重告警");
        assertEquals("1", overload.getHandleStatus(), "待处理告警状态应为 1");

        SrDeviceData normal = rentalService.reportDeviceData(
                SMART_LOCK_DEVICE_ID, "电量", new BigDecimal("88.00"), "%");
        assertEquals("0", normal.getIsAlert(), "正常电量 88% 不应触发告警");
        assertEquals("0", normal.getHandleStatus(), "正常监测数据应标记为无需处理(0)");
    }
}
