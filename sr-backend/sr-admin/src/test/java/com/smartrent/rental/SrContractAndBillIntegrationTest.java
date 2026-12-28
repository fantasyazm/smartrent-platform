package com.smartrent.rental;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import com.smartrent.RuoYiApplication;
import com.smartrent.rental.domain.SrBill;
import com.smartrent.rental.domain.SrContract;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.mapper.SrHouseMapper;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 场景 3：合同签约自动流转房态并生成押金 + 首期租金账单（含退租恢复空置验证）
 */
@SpringBootTest(classes = RuoYiApplication.class)
@DisplayName("合同签约房态流转与自动生成账单集成测试")
class SrContractAndBillIntegrationTest
{
    private static final Long VACANT_HOUSE_ID = 1L;

    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrHouseMapper houseMapper;

    @Autowired
    private SrRedisService redisService;

    @AfterEach
    void cleanupCache()
    {
        redisService.evictHouse(VACANT_HOUSE_ID);
    }

    @Test
    @Transactional
    @DisplayName("签约后房源自动转为已出租并生成押金+首期租金两笔账单，退租后恢复空置")
    void shouldTransitionHouseStatusAndGenerateDepositAndFirstRentBills()
    {
        SrHouse before = houseMapper.selectHouseById(VACANT_HOUSE_ID);
        assertNotNull(before, "测试房源 1 应存在");
        assertEquals("1", before.getStatus(), "签约前房源应为空置上架状态");

        SrContract contract = new SrContract();
        contract.setHouseId(VACANT_HOUSE_ID);
        contract.setTenantId(102L);
        contract.setTenantName("陈晓宇");
        contract.setTenantPhone("13900002001");
        contract.setStartDate("2027-01-01");
        contract.setEndDate("2027-12-31");
        contract.setMonthlyRent(new BigDecimal("2680.00"));
        contract.setDeposit(new BigDecimal("2680.00"));
        contract.setPayCycle("押一付三");
        contract.setRemark("JUnit 签约自动化集成测试");
        contract.setCreateBy("admin");

        SrContract saved = rentalService.createContract(contract);
        assertNotNull(saved.getContractId(), "合同 ID 应自动回填");
        assertNotNull(saved.getContractNo());
        assertTrue(saved.getContractNo().startsWith("HT"), "合同编号应以 HT 开头");

        // 1. 验证房态自动流转为已出租（3）
        SrHouse afterSign = houseMapper.selectHouseById(VACANT_HOUSE_ID);
        assertEquals("3", afterSign.getStatus(), "签约后房源状态应自动流转为已出租(3)");

        // 2. 验证自动生成押金账单 + 首期租金账单
        SrBill billQuery = new SrBill();
        billQuery.setContractId(saved.getContractId());
        List<SrBill> bills = rentalService.listBills(billQuery);
        assertEquals(2, bills.size(), "签约应自动生成 2 笔账单（押金 + 首期租金）");

        SrBill depositBill = bills.stream().filter(b -> "押金".equals(b.getBillType())).findFirst().orElse(null);
        SrBill rentBill = bills.stream().filter(b -> "租金".equals(b.getBillType())).findFirst().orElse(null);
        assertNotNull(depositBill, "应包含押金账单");
        assertNotNull(rentBill, "应包含首期租金账单");
        assertEquals(0, new BigDecimal("2680.00").compareTo(depositBill.getAmount()), "押金账单金额应与合同押金一致");
        assertEquals(0, new BigDecimal("2680.00").compareTo(rentBill.getAmount()), "首期租金账单金额应与月租一致");
        assertEquals("0", depositBill.getStatus(), "新生成押金账单初始状态应为待支付(0)");
        assertEquals("0", rentBill.getStatus(), "新生成租金账单初始状态应为待支付(0)");

        // 3. 验证退租后房源恢复空置状态（1）
        rentalService.terminateContract(saved.getContractId());
        SrHouse afterTerminate = houseMapper.selectHouseById(VACANT_HOUSE_ID);
        assertEquals("1", afterTerminate.getStatus(), "办理退租后房源应恢复为空置上架(1)");
    }
}
