package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.smartrent.common.exception.ServiceException;
import com.smartrent.rental.domain.SrBooking;
import com.smartrent.rental.domain.SrCommunity;
import com.smartrent.rental.domain.SrDevice;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.mapper.SrHouseMapper;
import com.smartrent.rental.mapper.SrOpsMapper;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 纯单元测试（不启动 Spring 容器、不连 PG/Redis）：
 * 验证预约锁请求级唯一 holder、事务提交失败 afterCompletion 释放锁、数据库部分唯一索引冲突转换、
 * auditBooking 终态校验防重放误删锁，以及核心写业务“先写 DB 后删缓存”顺序与降级保护。
 */
@DisplayName("预约分布式锁唯一持有者、状态机终态与写路径缓存顺序单元测试")
class SrBookingResilienceUnitTest
{
    private SrRentalService rentalService;
    private SrHouseMapper houseMapper;
    private SrOpsMapper opsMapper;
    private SrRedisService redisService;

    @BeforeEach
    void setUp()
    {
        rentalService = new SrRentalService();
        houseMapper = mock(SrHouseMapper.class);
        opsMapper = mock(SrOpsMapper.class);
        redisService = mock(SrRedisService.class);
        ReflectionTestUtils.setField(rentalService, "houseMapper", houseMapper);
        ReflectionTestUtils.setField(rentalService, "opsMapper", opsMapper);
        ReflectionTestUtils.setField(rentalService, "redisService", redisService);
    }

    @AfterEach
    void tearDown()
    {
        if (TransactionSynchronizationManager.isSynchronizationActive())
        {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private SrHouse availableHouse(Long id)
    {
        SrHouse h = new SrHouse();
        h.setHouseId(id);
        h.setTitle("测试阳光两居");
        h.setStatus("1");
        h.setLandlordId(100L);
        return h;
    }

    private SrBooking sampleBooking(Long tenantId)
    {
        SrBooking b = new SrBooking();
        b.setHouseId(1L);
        b.setTenantId(tenantId);
        b.setTenantName("测试租客");
        b.setTenantPhone("00000000000");
        b.setVisitDate("2099-12-30");
        b.setTimeSlot("14:00-16:00");
        return b;
    }

    @Test
    @DisplayName("同租客两次预约生成请求级唯一 lockHolder，重放旧预约驳回被状态机拦截且不误删新锁")
    void shouldUseUniquePerRequestLockHolderAndRejectTerminalReplay()
    {
        when(houseMapper.selectHouseById(1L)).thenReturn(availableHouse(1L));
        when(redisService.tryLockBookingSlot(eq(1L), eq("2099-12-30"), eq("14:00-16:00"), anyString()))
                .thenReturn(true);
        when(opsMapper.countActiveBookingSlot(1L, "2099-12-30", "14:00-16:00")).thenReturn(0);
        when(opsMapper.insertBooking(any(SrBooking.class))).thenAnswer(inv -> {
            SrBooking arg = inv.getArgument(0);
            arg.setBookingId(arg.getBookingId() == null ? 10L : arg.getBookingId());
            return 1;
        });

        SrBooking b1 = rentalService.createBooking(sampleBooking(102L));
        SrBooking b2 = rentalService.createBooking(sampleBooking(102L));

        assertNotNull(b1.getBookingNo());
        assertNotNull(b2.getBookingNo());
        assertNotEquals(b1.getBookingNo(), b2.getBookingNo(), "两次预约单号必须唯一");

        ArgumentCaptor<String> holderCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisService, times(2)).tryLockBookingSlot(
                eq(1L), eq("2099-12-30"), eq("14:00-16:00"), holderCaptor.capture());
        List<String> holders = holderCaptor.getAllValues();
        assertNotEquals(holders.get(0), holders.get(1), "两次预约必须使用不同的请求级 lockHolder");
        assertTrue(holders.get(0).contains(b1.getBookingNo()));
        assertTrue(holders.get(1).contains(b2.getBookingNo()));

        // 模拟旧预约单 b1 已经是“3已驳回”终态，管理员重放 reject -> 必须被状态机拒绝且不调用解锁
        b1.setStatus("3");
        when(opsMapper.selectBookingById(10L)).thenReturn(b1);
        ServiceException ex = assertThrows(ServiceException.class,
                () -> rentalService.auditBooking(10L, "reject", "重放驳回", 100L, "admin"));
        assertTrue(ex.getMessage().contains("完结"));
        verify(redisService, never()).releaseBookingSlot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("数据库部分唯一索引冲突（DataIntegrityViolationException）自动释放锁并转为友好提示")
    void shouldReleaseLockAndTranslateUniqueIndexViolation()
    {
        when(houseMapper.selectHouseById(1L)).thenReturn(availableHouse(1L));
        when(redisService.tryLockBookingSlot(eq(1L), eq("2099-12-30"), eq("14:00-16:00"), anyString()))
                .thenReturn(true);
        when(opsMapper.countActiveBookingSlot(1L, "2099-12-30", "14:00-16:00")).thenReturn(0);
        when(opsMapper.insertBooking(any(SrBooking.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key uk_sr_booking_active_slot"));

        ServiceException ex = assertThrows(ServiceException.class,
                () -> rentalService.createBooking(sampleBooking(102L)));
        assertTrue(ex.getMessage().contains("已被预约"));
        verify(redisService, times(1)).releaseBookingSlot(
                eq(1L), eq("2099-12-30"), eq("14:00-16:00"), anyString());
    }

    @Test
    @DisplayName("事务提交阶段失败时由 afterCompletion 自动兜底释放预约锁，防止时段被锁死 2 小时")
    void shouldReleaseLockViaTransactionAfterCompletionWhenCommitFails()
    {
        TransactionSynchronizationManager.initSynchronization();
        when(houseMapper.selectHouseById(1L)).thenReturn(availableHouse(1L));
        when(redisService.tryLockBookingSlot(eq(1L), eq("2099-12-30"), eq("14:00-16:00"), anyString()))
                .thenReturn(true);
        when(opsMapper.countActiveBookingSlot(1L, "2099-12-30", "14:00-16:00")).thenReturn(0);
        when(opsMapper.insertBooking(any(SrBooking.class))).thenReturn(1);

        SrBooking created = rentalService.createBooking(sampleBooking(102L));
        assertNotNull(created.getBookingNo());
        verify(redisService, never()).releaseBookingSlot(any(), any(), any(), any());

        // 模拟 Spring 事务代理在 commit 阶段失败并回滚
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        assertFalse(syncs.isEmpty(), "createBooking 应注册事务同步回调");
        for (TransactionSynchronization sync : syncs)
        {
            sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        }

        verify(redisService, times(1)).releaseBookingSlot(
                eq(1L), eq("2099-12-30"), eq("14:00-16:00"),
                eq(rentalService.buildBookingLockHolder(102L, created.getBookingNo())));
    }

    @Test
    @DisplayName("非法预约日期或时段格式在访问锁前即被拦截")
    void shouldRejectInvalidBookingDateAndTimeSlot()
    {
        SrBooking badDate = sampleBooking(102L);
        badDate.setVisitDate("2099-02-30");
        assertThrows(ServiceException.class, () -> rentalService.createBooking(badDate));

        SrBooking badSlot = sampleBooking(102L);
        badSlot.setTimeSlot("14:00-16:00:injected");
        assertThrows(ServiceException.class, () -> rentalService.createBooking(badSlot));

        verify(redisService, never()).tryLockBookingSlot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("小区与设备写操作严格遵循“先写 DB 后淘汰缓存”顺序")
    void communityAndDeviceWritesShouldEvictCacheAfterDbWrite()
    {
        SrCommunity c = new SrCommunity();
        c.setCommunityId(1L);
        when(houseMapper.insertCommunity(c)).thenReturn(1);
        when(houseMapper.updateCommunity(c)).thenReturn(1);
        when(houseMapper.deleteCommunityById(1L)).thenReturn(1);

        SrDevice d = new SrDevice();
        d.setDeviceId(2L);
        when(opsMapper.updateDevice(d)).thenReturn(1);
        when(opsMapper.deleteDeviceById(2L)).thenReturn(1);

        rentalService.addCommunity(c);
        rentalService.updateCommunity(c);
        rentalService.deleteCommunity(1L);
        rentalService.updateDevice(d);
        rentalService.deleteDevice(2L);

        InOrder inOrder = inOrder(houseMapper, opsMapper, redisService);
        inOrder.verify(houseMapper).insertCommunity(c);
        inOrder.verify(redisService).evictDashboard();
        inOrder.verify(houseMapper).updateCommunity(c);
        inOrder.verify(redisService).evictHouse(null);
        inOrder.verify(houseMapper).deleteCommunityById(1L);
        inOrder.verify(redisService).evictHouse(null);
        inOrder.verify(opsMapper).updateDevice(d);
        inOrder.verify(redisService).evictDashboard();
        inOrder.verify(opsMapper).deleteDeviceById(2L);
        inOrder.verify(redisService).evictDashboard();
    }
}
