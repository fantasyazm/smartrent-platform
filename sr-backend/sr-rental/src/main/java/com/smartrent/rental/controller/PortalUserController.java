package com.smartrent.rental.controller;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.common.core.domain.entity.SysUser;
import com.smartrent.common.utils.SecurityUtils;
import com.smartrent.rental.domain.*;
import com.smartrent.rental.service.SrRentalService;

/**
 * 租客门户登录态业务接口（收藏、我的预约/取消、我的合同、我的账单/模拟缴费、报修工单、站内消息）
 */
@RestController
@RequestMapping("/portal/user")
public class PortalUserController
{
    @Autowired
    private SrRentalService rentalService;

    @GetMapping("/favorites")
    public AjaxResult myFavorites()
    {
        return AjaxResult.success(rentalService.listFavoriteHouses(SecurityUtils.getUserId()));
    }

    @PostMapping("/favorites/{houseId}")
    public AjaxResult toggleFavorite(@PathVariable Long houseId)
    {
        boolean fav = rentalService.toggleFavorite(SecurityUtils.getUserId(), houseId);
        return AjaxResult.success(Map.of("favorited", fav));
    }

    @GetMapping("/bookings")
    public AjaxResult myBookings()
    {
        SrBooking q = new SrBooking();
        q.setTenantId(SecurityUtils.getUserId());
        return AjaxResult.success(rentalService.listBookings(q));
    }

    @PostMapping("/bookings")
    public AjaxResult submitBooking(@RequestBody SrBooking booking)
    {
        // 强制绑定当前登录租客身份，防止越权伪造 tenantId 或审批状态
        SysUser currentUser = SecurityUtils.getLoginUser().getUser();
        booking.setTenantId(currentUser.getUserId());
        booking.setStatus("0");
        booking.setAuditRemark(null);
        if (booking.getTenantName() == null || booking.getTenantName().isEmpty())
        {
            booking.setTenantName(currentUser.getNickName());
        }
        if (booking.getTenantPhone() == null || booking.getTenantPhone().isEmpty())
        {
            booking.setTenantPhone(currentUser.getPhonenumber());
        }
        return AjaxResult.success(rentalService.createBooking(booking));
    }

    @PutMapping("/bookings/{bookingId}/cancel")
    public AjaxResult cancelBooking(@PathVariable Long bookingId)
    {
        rentalService.cancelMyBooking(bookingId, SecurityUtils.getUserId(), SecurityUtils.getUsername());
        return AjaxResult.success("预约已取消");
    }

    @GetMapping("/contracts")
    public AjaxResult myContracts()
    {
        SrContract q = new SrContract();
        q.setTenantId(SecurityUtils.getUserId());
        return AjaxResult.success(rentalService.listContracts(q));
    }

    @GetMapping("/bills")
    public AjaxResult myBills()
    {
        SrBill q = new SrBill();
        q.setTenantId(SecurityUtils.getUserId());
        return AjaxResult.success(rentalService.listBills(q));
    }

    @PutMapping("/bills/{billId}/pay")
    public AjaxResult payMyBill(@PathVariable Long billId, @RequestBody(required = false) Map<String, String> body)
    {
        String method = body != null && body.get("payMethod") != null ? body.get("payMethod") : "微信支付（模拟）";
        // 租客个人中心仅允许支付当前登录用户本人账单，管理端核销走 /rental/bill/{billId}/pay
        rentalService.payBill(billId, method, SecurityUtils.getUserId(), false);
        return AjaxResult.success("缴费成功");
    }

    @GetMapping("/orders")
    public AjaxResult myOrders()
    {
        SrServiceOrder q = new SrServiceOrder();
        q.setTenantId(SecurityUtils.getUserId());
        return AjaxResult.success(rentalService.listOrders(q));
    }

    @PostMapping("/orders")
    public AjaxResult submitOrder(@RequestBody SrServiceOrder order)
    {
        // 强制绑定当前登录租客身份，并重置管理侧字段
        SysUser currentUser = SecurityUtils.getLoginUser().getUser();
        order.setTenantId(currentUser.getUserId());
        order.setStatus("0");
        order.setAssigneeName(null);
        order.setHandleResult(null);
        if (order.getTenantName() == null || order.getTenantName().isEmpty())
        {
            order.setTenantName(currentUser.getNickName());
        }
        if (order.getTenantPhone() == null || order.getTenantPhone().isEmpty())
        {
            order.setTenantPhone(currentUser.getPhonenumber());
        }
        return AjaxResult.success(rentalService.createOrder(order));
    }

    @GetMapping("/messages")
    public AjaxResult myMessages()
    {
        Long uid = SecurityUtils.getUserId();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("list", rentalService.listMessages(uid));
        res.put("unread", rentalService.countUnread(uid));
        return AjaxResult.success(res);
    }

    @PutMapping("/messages/{messageId}/read")
    public AjaxResult markRead(@PathVariable Long messageId)
    {
        rentalService.markMsgRead(messageId, SecurityUtils.getUserId());
        return AjaxResult.success();
    }

    @PutMapping("/messages/readAll")
    public AjaxResult markAllRead()
    {
        rentalService.markAllMsgRead(SecurityUtils.getUserId());
        return AjaxResult.success();
    }
}
