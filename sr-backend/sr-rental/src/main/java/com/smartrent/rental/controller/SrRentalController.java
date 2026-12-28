package com.smartrent.rental.controller;

import java.math.BigDecimal;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import com.smartrent.common.core.controller.BaseController;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.utils.SecurityUtils;
import com.smartrent.rental.domain.*;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * SmartRent 管理后台统一 RESTful 控制器（房源运营 + 运维监测 + 看板统计 + Redis 监控）
 */
@RestController
@RequestMapping("/rental")
public class SrRentalController extends BaseController
{
    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrRedisService redisService;

    // ======== 小区 ========
    @PreAuthorize("@ss.hasAnyPermi('sr:community:list,sr:house:list')")
    @GetMapping("/community/list")
    public AjaxResult listCommunity(SrCommunity q) { return AjaxResult.success(rentalService.listCommunities(q)); }

    @PreAuthorize("@ss.hasPermi('sr:community:list')")
    @PostMapping("/community")
    public AjaxResult addCommunity(@RequestBody SrCommunity c)
    {
        c.setCreateBy(SecurityUtils.getUsername());
        return toAjax(rentalService.addCommunity(c));
    }

    @PreAuthorize("@ss.hasPermi('sr:community:list')")
    @PutMapping("/community")
    public AjaxResult editCommunity(@RequestBody SrCommunity c)
    {
        c.setUpdateBy(SecurityUtils.getUsername());
        return toAjax(rentalService.updateCommunity(c));
    }

    @PreAuthorize("@ss.hasPermi('sr:community:list')")
    @DeleteMapping("/community/{id}")
    public AjaxResult delCommunity(@PathVariable Long id) { return toAjax(rentalService.deleteCommunity(id)); }

    // ======== 房源 ========
    @PreAuthorize("@ss.hasAnyPermi('sr:house:list,sr:contract:list')")
    @GetMapping("/house/list")
    public AjaxResult listHouse(SrHouse q) { return AjaxResult.success(rentalService.listHouses(q)); }

    @PreAuthorize("@ss.hasAnyPermi('sr:house:list,sr:contract:list')")
    @GetMapping("/house/{id}")
    public AjaxResult getHouse(@PathVariable Long id) { return AjaxResult.success(rentalService.getHouseCached(id, false)); }

    @PreAuthorize("@ss.hasPermi('sr:house:list')")
    @PostMapping("/house")
    public AjaxResult addHouse(@RequestBody SrHouse h)
    {
        if (h.getLandlordId() == null) h.setLandlordId(SecurityUtils.getUserId());
        if (h.getLandlordName() == null || h.getLandlordName().isEmpty())
            h.setLandlordName(SecurityUtils.getLoginUser().getUser().getNickName());
        h.setCreateBy(SecurityUtils.getUsername());
        return toAjax(rentalService.addHouse(h));
    }

    @PreAuthorize("@ss.hasPermi('sr:house:list')")
    @PutMapping("/house")
    public AjaxResult editHouse(@RequestBody SrHouse h)
    {
        h.setUpdateBy(SecurityUtils.getUsername());
        return toAjax(rentalService.updateHouse(h));
    }

    @PreAuthorize("@ss.hasPermi('sr:house:list')")
    @DeleteMapping("/house/{id}")
    public AjaxResult delHouse(@PathVariable Long id) { return toAjax(rentalService.deleteHouse(id)); }

    // ======== 看房预约 & 审批 ========
    @PreAuthorize("@ss.hasPermi('sr:booking:list')")
    @GetMapping("/booking/list")
    public AjaxResult listBooking(SrBooking q) { return AjaxResult.success(rentalService.listBookings(q)); }

    @PreAuthorize("@ss.hasPermi('sr:booking:list')")
    @PutMapping("/booking/{bookingId}/audit")
    public AjaxResult auditBooking(@PathVariable Long bookingId, @RequestBody Map<String, String> body)
    {
        String action = body.get("action");
        String opinion = body.get("opinion");
        rentalService.auditBooking(bookingId, action, opinion, SecurityUtils.getUserId(), SecurityUtils.getUsername());
        return AjaxResult.success("操作成功");
    }

    @PreAuthorize("@ss.hasPermi('sr:audit:list')")
    @GetMapping("/audit/list")
    public AjaxResult listAudit(SrAuditRecord q) { return AjaxResult.success(rentalService.listAuditRecords(q)); }

    // ======== 合同 ========
    @PreAuthorize("@ss.hasPermi('sr:contract:list')")
    @GetMapping("/contract/list")
    public AjaxResult listContract(SrContract q) { return AjaxResult.success(rentalService.listContracts(q)); }

    @PreAuthorize("@ss.hasPermi('sr:contract:list')")
    @PostMapping("/contract")
    public AjaxResult addContract(@RequestBody SrContract c)
    {
        c.setCreateBy(SecurityUtils.getUsername());
        return AjaxResult.success(rentalService.createContract(c));
    }

    @PreAuthorize("@ss.hasPermi('sr:contract:list')")
    @PutMapping("/contract/{contractId}/terminate")
    public AjaxResult terminateContract(@PathVariable Long contractId)
    {
        rentalService.terminateContract(contractId);
        return AjaxResult.success("退租办理成功");
    }

    // ======== 账单 ========
    @PreAuthorize("@ss.hasPermi('sr:bill:list')")
    @GetMapping("/bill/list")
    public AjaxResult listBill(SrBill q) { return AjaxResult.success(rentalService.listBills(q)); }

    @PreAuthorize("@ss.hasPermi('sr:bill:list')")
    @PostMapping("/bill")
    public AjaxResult addBill(@RequestBody SrBill b) { return toAjax(rentalService.addBill(b)); }

    @PreAuthorize("@ss.hasPermi('sr:bill:list')")
    @PutMapping("/bill/{billId}/pay")
    public AjaxResult payBill(@PathVariable Long billId, @RequestBody(required = false) Map<String, String> body)
    {
        String method = body != null && body.get("payMethod") != null ? body.get("payMethod") : "后台人工核销";
        rentalService.payBill(billId, method, SecurityUtils.getUserId(), true);
        return AjaxResult.success("缴费/核销成功");
    }

    // ======== 报修保洁工单 ========
    @PreAuthorize("@ss.hasPermi('sr:order:list')")
    @GetMapping("/order/list")
    public AjaxResult listOrder(SrServiceOrder q) { return AjaxResult.success(rentalService.listOrders(q)); }

    @PreAuthorize("@ss.hasPermi('sr:order:list')")
    @PostMapping("/order")
    public AjaxResult addOrder(@RequestBody SrServiceOrder o)
    {
        if (o.getTenantId() == null) o.setTenantId(SecurityUtils.getUserId());
        if (o.getTenantName() == null || o.getTenantName().isEmpty())
            o.setTenantName(SecurityUtils.getLoginUser().getUser().getNickName());
        return AjaxResult.success(rentalService.createOrder(o));
    }

    @PreAuthorize("@ss.hasPermi('sr:order:list')")
    @PutMapping("/order")
    public AjaxResult editOrder(@RequestBody SrServiceOrder o) { return toAjax(rentalService.updateOrder(o)); }

    // ======== 智能设备 ========
    @PreAuthorize("@ss.hasPermi('sr:device:list')")
    @GetMapping("/device/list")
    public AjaxResult listDevice(SrDevice q) { return AjaxResult.success(rentalService.listDevices(q)); }

    @PreAuthorize("@ss.hasPermi('sr:device:list')")
    @PostMapping("/device")
    public AjaxResult addDevice(@RequestBody SrDevice d) { return toAjax(rentalService.addDevice(d)); }

    @PreAuthorize("@ss.hasPermi('sr:device:list')")
    @PutMapping("/device")
    public AjaxResult editDevice(@RequestBody SrDevice d) { return toAjax(rentalService.updateDevice(d)); }

    @PreAuthorize("@ss.hasPermi('sr:device:list')")
    @DeleteMapping("/device/{id}")
    public AjaxResult delDevice(@PathVariable Long id) { return toAjax(rentalService.deleteDevice(id)); }

    // ======== 告警规则 ========
    @PreAuthorize("@ss.hasPermi('sr:alertRule:list')")
    @GetMapping("/alertRule/list")
    public AjaxResult listRule(SrAlertRule q) { return AjaxResult.success(rentalService.listAlertRules(q)); }

    @PreAuthorize("@ss.hasPermi('sr:alertRule:list')")
    @PostMapping("/alertRule")
    public AjaxResult addRule(@RequestBody SrAlertRule r) { return toAjax(rentalService.addAlertRule(r)); }

    @PreAuthorize("@ss.hasPermi('sr:alertRule:list')")
    @PutMapping("/alertRule")
    public AjaxResult editRule(@RequestBody SrAlertRule r) { return toAjax(rentalService.updateAlertRule(r)); }

    @PreAuthorize("@ss.hasPermi('sr:alertRule:list')")
    @DeleteMapping("/alertRule/{id}")
    public AjaxResult delRule(@PathVariable Long id) { return toAjax(rentalService.deleteAlertRule(id)); }

    // ======== 监测数据 & 告警 ========
    @PreAuthorize("@ss.hasPermi('sr:deviceData:list')")
    @GetMapping("/deviceData/list")
    public AjaxResult listDeviceData(SrDeviceData q) { return AjaxResult.success(rentalService.listDeviceData(q)); }

    @PreAuthorize("@ss.hasAnyPermi('sr:device:list,sr:deviceData:list')")
    @PostMapping("/deviceData/report")
    public AjaxResult reportData(@RequestBody Map<String, Object> body)
    {
        Long deviceId = Long.valueOf(body.get("deviceId").toString());
        String metricName = String.valueOf(body.get("metricName"));
        BigDecimal metricValue = new BigDecimal(body.get("metricValue").toString());
        String unit = body.get("unit") == null ? "" : body.get("unit").toString();
        return AjaxResult.success(rentalService.reportDeviceData(deviceId, metricName, metricValue, unit));
    }

    @PreAuthorize("@ss.hasPermi('sr:deviceData:list')")
    @PutMapping("/deviceData/{dataId}/handle")
    public AjaxResult handleAlert(@PathVariable Long dataId, @RequestBody Map<String, String> body)
    {
        return toAjax(rentalService.handleAlert(dataId, body.get("handleRemark")));
    }

    // ======== 看板统计 & Redis 实时查看 ========
    @PreAuthorize("@ss.hasPermi('sr:dashboard:view')")
    @GetMapping("/dashboard/stats")
    public AjaxResult dashboardStats() { return AjaxResult.success(rentalService.getDashboardStatsCached()); }

    @PreAuthorize("@ss.hasPermi('sr:dashboard:view')")
    @GetMapping("/dashboard/redis")
    public AjaxResult redisSummary() { return AjaxResult.success(redisService.getRedisSummary()); }

    @PreAuthorize("@ss.hasPermi('sr:dashboard:view')")
    @DeleteMapping("/dashboard/redis/cache")
    public AjaxResult flushBusinessCache()
    {
        redisService.evictHouse(null);
        return AjaxResult.success("已主动淘汰房源与看板 Redis 缓存");
    }
}
