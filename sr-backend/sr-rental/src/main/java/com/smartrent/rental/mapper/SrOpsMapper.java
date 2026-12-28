package com.smartrent.rental.mapper;

import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;
import com.smartrent.rental.domain.*;

/**
 * 预约、审批、合同、账单、工单、智能设备与看板统计 Mapper
 */
public interface SrOpsMapper
{
    List<SrBooking> selectBookingList(SrBooking query);
    SrBooking selectBookingById(Long bookingId);
    int countActiveBookingSlot(@Param("houseId") Long houseId, @Param("visitDate") String visitDate, @Param("timeSlot") String timeSlot);
    int insertBooking(SrBooking booking);
    int updateBookingStatus(@Param("bookingId") Long bookingId, @Param("status") String status, @Param("auditRemark") String auditRemark);

    List<SrAuditRecord> selectAuditList(SrAuditRecord query);
    int insertAuditRecord(SrAuditRecord record);

    List<SrContract> selectContractList(SrContract query);
    SrContract selectContractById(Long contractId);
    int insertContract(SrContract contract);
    int updateContractStatus(@Param("contractId") Long contractId, @Param("status") String status);

    List<SrBill> selectBillList(SrBill query);
    SrBill selectBillById(Long billId);
    int insertBill(SrBill bill);
    int payBill(@Param("billId") Long billId, @Param("payMethod") String payMethod);
    int updateBillStatus(@Param("billId") Long billId, @Param("status") String status);

    List<SrServiceOrder> selectOrderList(SrServiceOrder query);
    SrServiceOrder selectOrderById(Long orderId);
    int insertOrder(SrServiceOrder order);
    int updateOrder(SrServiceOrder order);

    List<SrDevice> selectDeviceList(SrDevice query);
    SrDevice selectDeviceById(Long deviceId);
    int insertDevice(SrDevice device);
    int updateDevice(SrDevice device);
    int deleteDeviceById(Long deviceId);

    List<SrAlertRule> selectAlertRuleList(SrAlertRule query);
    List<SrAlertRule> selectEnabledRulesByType(@Param("deviceType") String deviceType);
    int insertAlertRule(SrAlertRule rule);
    int updateAlertRule(SrAlertRule rule);
    int deleteAlertRuleById(Long ruleId);

    List<SrDeviceData> selectDeviceDataList(SrDeviceData query);
    int insertDeviceData(SrDeviceData data);
    int handleDeviceAlert(@Param("dataId") Long dataId, @Param("handleRemark") String handleRemark);

    // 看板聚合统计
    Map<String, Object> selectOverviewCounts();
    List<Map<String, Object>> selectHouseStatusDistribution();
    List<Map<String, Object>> selectDistrictStats();
    List<Map<String, Object>> selectBillStatusDistribution();
    List<Map<String, Object>> selectAlertSeverityDistribution();
    List<Map<String, Object>> selectOrderTypeDistribution();
}
