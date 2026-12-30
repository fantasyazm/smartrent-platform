package com.smartrent.rental.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.smartrent.common.constant.HttpStatus;
import com.smartrent.common.exception.ServiceException;
import com.smartrent.rental.domain.*;
import com.smartrent.rental.mapper.SrHouseMapper;
import com.smartrent.rental.mapper.SrOpsMapper;

/**
 * SmartRent 核心业务服务层（整合房源、预约锁、审批、合同、账单、工单、IoT 告警规则评估与看板缓存）
 */
@Service
public class SrRentalService
{
    private static final Logger log = LoggerFactory.getLogger(SrRentalService.class);
    private static final char[] HEX_UPPER = "0123456789ABCDEF".toCharArray();

    private volatile LocalDate cachedDateKey;
    private volatile String cachedBasicIsoDate;

    @Autowired
    private SrHouseMapper houseMapper;

    @Autowired
    private SrOpsMapper opsMapper;

    @Autowired
    private SrRedisService redisService;

    // ================== 小区 ==================
    public List<SrCommunity> listCommunities(SrCommunity q) { return houseMapper.selectCommunityList(q); }
    public SrCommunity getCommunity(Long id) { return houseMapper.selectCommunityById(id); }
    public int addCommunity(SrCommunity c)
    {
        int r = houseMapper.insertCommunity(c);
        redisService.evictDashboard();
        return r;
    }
    public int updateCommunity(SrCommunity c)
    {
        int r = houseMapper.updateCommunity(c);
        redisService.evictHouse(null);
        return r;
    }
    public int deleteCommunity(Long id)
    {
        int r = houseMapper.deleteCommunityById(id);
        redisService.evictHouse(null);
        return r;
    }

    // ================== 房源 ==================
    public List<SrHouse> listHouses(SrHouse q) { return houseMapper.selectHouseList(q); }

    public List<SrHouse> listHotHousesCached()
    {
        List<SrHouse> cached = redisService.getHotHouses();
        if (cached != null)
        {
            return cached;
        }
        List<SrHouse> list = houseMapper.selectHotHouses();
        redisService.setHotHouses(list);
        return list;
    }

    public SrHouse getHouseCached(Long houseId, boolean incView)
    {
        SrHouse house = redisService.getHouseDetail(houseId);
        if (house == null)
        {
            house = houseMapper.selectHouseById(houseId);
            if (house != null)
            {
                redisService.setHouseDetail(house);
            }
        }
        if (house != null && incView)
        {
            houseMapper.incrementViewCount(houseId);
            house.setViewCount((house.getViewCount() == null ? 0 : house.getViewCount()) + 1);
            redisService.setHouseDetail(house);
        }
        return house;
    }

    public int addHouse(SrHouse h)
    {
        int r = houseMapper.insertHouse(h);
        redisService.evictHouse(h.getHouseId());
        return r;
    }

    public int updateHouse(SrHouse h)
    {
        int r = houseMapper.updateHouse(h);
        redisService.evictHouse(h.getHouseId());
        return r;
    }

    public int deleteHouse(Long id)
    {
        int r = houseMapper.deleteHouseById(id);
        redisService.evictHouse(id);
        return r;
    }

    // ================== 收藏 & 站内消息 ==================
    public List<SrHouse> listFavoriteHouses(Long userId) { return houseMapper.selectFavoriteHousesByUser(userId); }

    public boolean toggleFavorite(Long userId, Long houseId)
    {
        if (houseMapper.selectHouseById(houseId) == null)
        {
            throw new ServiceException("房源不存在");
        }
        if (houseMapper.selectFavorite(userId, houseId) != null)
        {
            houseMapper.deleteFavorite(userId, houseId);
            return false;
        }
        SrFavorite fav = new SrFavorite();
        fav.setUserId(userId);
        fav.setHouseId(houseId);
        houseMapper.insertFavorite(fav);
        return true;
    }

    public List<SrMessage> listMessages(Long userId) { return houseMapper.selectMessageList(userId); }
    public int countUnread(Long userId) { return houseMapper.countUnreadMessages(userId); }
    public int markMsgRead(Long msgId, Long userId) { return houseMapper.markMessageRead(msgId, userId); }
    public int markAllMsgRead(Long userId) { return houseMapper.markAllMessagesRead(userId); }

    public void pushMessage(Long userId, String title, String content, String msgType)
    {
        if (userId == null) return;
        SrMessage m = new SrMessage();
        m.setUserId(userId);
        m.setTitle(title);
        m.setContent(content);
        m.setMsgType(msgType);
        houseMapper.insertMessage(m);
    }

    // ================== 看房预约 & 审批（含 Redis 分布式原子锁） ==================
    public List<SrBooking> listBookings(SrBooking q) { return opsMapper.selectBookingList(q); }
    public List<SrAuditRecord> listAuditRecords(SrAuditRecord q) { return opsMapper.selectAuditList(q); }

    public String buildBookingLockHolder(Long tenantId, String bookingNo)
    {
        if (tenantId == null || bookingNo == null || bookingNo.isBlank())
        {
            return "";
        }
        return "tenant:" + tenantId + ":" + bookingNo;
    }

    private static boolean isAsciiDigit(char ch)
    {
        return ch >= '0' && ch <= '9';
    }

    private static boolean isValidVisitDateFormat(String s)
    {
        return s != null && s.length() == 10
                && isAsciiDigit(s.charAt(0)) && isAsciiDigit(s.charAt(1))
                && isAsciiDigit(s.charAt(2)) && isAsciiDigit(s.charAt(3))
                && s.charAt(4) == '-'
                && isAsciiDigit(s.charAt(5)) && isAsciiDigit(s.charAt(6))
                && s.charAt(7) == '-'
                && isAsciiDigit(s.charAt(8)) && isAsciiDigit(s.charAt(9));
    }

    private static boolean isValidTimeSlotFormat(String s)
    {
        return s != null && s.length() == 11
                && isAsciiDigit(s.charAt(0)) && isAsciiDigit(s.charAt(1))
                && s.charAt(2) == ':'
                && isAsciiDigit(s.charAt(3)) && isAsciiDigit(s.charAt(4))
                && s.charAt(5) == '-'
                && isAsciiDigit(s.charAt(6)) && isAsciiDigit(s.charAt(7))
                && s.charAt(8) == ':'
                && isAsciiDigit(s.charAt(9)) && isAsciiDigit(s.charAt(10));
    }

    private void validateBookingSlotInput(String visitDate, String timeSlot)
    {
        if (!isValidVisitDateFormat(visitDate))
        {
            throw new ServiceException("看房日期格式不正确，应为 YYYY-MM-DD");
        }
        try
        {
            LocalDate.parse(visitDate);
        }
        catch (DateTimeParseException e)
        {
            throw new ServiceException("看房日期无效，请重新选择");
        }
        if (!isValidTimeSlotFormat(timeSlot))
        {
            throw new ServiceException("预约时段格式不正确，应为 HH:mm-HH:mm");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public SrBooking createBooking(SrBooking b)
    {
        validateBookingSlotInput(b.getVisitDate(), b.getTimeSlot());
        SrHouse house = houseMapper.selectHouseById(b.getHouseId());
        if (house == null) throw new ServiceException("房源不存在");
        if (!"1".equals(house.getStatus()) && !"2".equals(house.getStatus()))
        {
            throw new ServiceException("当前房源暂不支持预约看房");
        }
        // 生成请求级唯一预约单号与锁持有者 token（含 UUID 熵），防止旧单重放误删新单有效锁
        String bookingNo = genUniqueBookingNo();
        String lockHolder = buildBookingLockHolder(b.getTenantId(), bookingNo);
        boolean locked = redisService.tryLockBookingSlot(b.getHouseId(), b.getVisitDate(), b.getTimeSlot(), lockHolder);
        if (!locked)
        {
            throw new ServiceException("该房源 " + b.getVisitDate() + " " + b.getTimeSlot() + " 时段已被抢约锁定，请更换时段");
        }

        final AtomicBoolean lockReleased = new AtomicBoolean(false);
        Runnable safeReleaseLock = () -> {
            if (lockReleased.compareAndSet(false, true))
            {
                try
                {
                    redisService.releaseBookingSlot(b.getHouseId(), b.getVisitDate(), b.getTimeSlot(), lockHolder);
                }
                catch (Exception releaseEx)
                {
                    log.warn("预约失败/事务回滚后释放时段锁失败(houseId={}, date={}, slot={}): {}",
                            b.getHouseId(), b.getVisitDate(), b.getTimeSlot(), releaseEx.getMessage());
                }
            }
        };

        // 事务代理层 commit 异常不会进入业务 catch 块，必须通过 afterCompletion 兜底释放时段锁
        if (TransactionSynchronizationManager.isSynchronizationActive())
        {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
            {
                @Override
                public void afterCompletion(int status)
                {
                    if (status != TransactionSynchronization.STATUS_COMMITTED)
                    {
                        safeReleaseLock.run();
                    }
                }
            });
        }

        try
        {
            if (opsMapper.countActiveBookingSlot(b.getHouseId(), b.getVisitDate(), b.getTimeSlot()) > 0)
            {
                throw new ServiceException("该看房时段已被预约，请更换其他时间段");
            }
            b.setBookingNo(bookingNo);
            b.setHouseTitle(house.getTitle());
            b.setLandlordId(house.getLandlordId());
            b.setStatus("0");
            opsMapper.insertBooking(b);

            addAudit("booking", b.getBookingId(), "submit", b.getTenantId(), b.getTenantName(), "租客提交看房预约");
            pushMessage(house.getLandlordId(), "新的看房预约",
                    "租客 " + b.getTenantName() + " 预约了「" + house.getTitle() + "」于 " + b.getVisitDate() + " " + b.getTimeSlot() + " 看房。",
                    "booking");
            redisService.evictDashboard();
            return b;
        }
        catch (DataIntegrityViolationException ex)
        {
            safeReleaseLock.run();
            throw new ServiceException("该看房时段已被预约，请更换其他时间段");
        }
        catch (RuntimeException ex)
        {
            safeReleaseLock.run();
            throw ex;
        }
    }

    /**
     * 租客个人中心取消本人看房预约（严格校验当前登录用户归属，防越权取消他人预约）
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancelMyBooking(Long bookingId, Long currentUserId, String username)
    {
        SrBooking b = opsMapper.selectBookingById(bookingId);
        if (b == null)
        {
            throw new ServiceException("预约单不存在");
        }
        if (currentUserId == null || !Objects.equals(b.getTenantId(), currentUserId))
        {
            throw new ServiceException("无权取消他人的看房预约", HttpStatus.FORBIDDEN);
        }
        if (!"0".equals(b.getStatus()) && !"1".equals(b.getStatus()))
        {
            throw new ServiceException("当前预约状态不可取消");
        }
        opsMapper.updateBookingStatus(bookingId, "4", "租客主动取消预约");
        addAudit("booking", bookingId, "cancel", currentUserId, username, "租客主动取消预约");
        redisService.releaseBookingSlot(b.getHouseId(), b.getVisitDate(), b.getTimeSlot(),
                buildBookingLockHolder(b.getTenantId(), b.getBookingNo()));
        pushMessage(b.getLandlordId(), "看房预约已取消",
                "租客 " + b.getTenantName() + " 已取消「" + b.getHouseTitle() + "」于 " + b.getVisitDate() + " " + b.getTimeSlot() + " 的看房预约。",
                "booking");
        redisService.evictDashboard();
    }

    @Transactional(rollbackFor = Exception.class)
    public void auditBooking(Long bookingId, String action, String opinion, Long auditorId, String auditorName)
    {
        SrBooking b = opsMapper.selectBookingById(bookingId);
        if (b == null) throw new ServiceException("预约单不存在");
        String currentStatus = b.getStatus();
        if (!"0".equals(currentStatus) && !"1".equals(currentStatus))
        {
            throw new ServiceException("当前预约状态已完结，不可重复操作");
        }
        String newStatus;
        String title;
        switch (action)
        {
            case "approve":
                if (!"0".equals(currentStatus))
                {
                    throw new ServiceException("仅待审批状态的预约可执行确认操作");
                }
                newStatus = "1";
                title = "看房预约已确认";
                break;
            case "complete":
                if (!"1".equals(currentStatus))
                {
                    throw new ServiceException("仅已确认状态的预约可标记完成");
                }
                newStatus = "2";
                title = "看房已完成";
                break;
            case "reject":
                if (!"0".equals(currentStatus))
                {
                    throw new ServiceException("仅待审批状态的预约可执行驳回操作");
                }
                newStatus = "3";
                title = "看房预约已驳回";
                break;
            case "cancel":
                newStatus = "4";
                title = "看房预约已取消";
                break;
            default:
                throw new ServiceException("不支持的操作：" + action);
        }
        opsMapper.updateBookingStatus(bookingId, newStatus, opinion);
        addAudit("booking", bookingId, action, auditorId, auditorName, opinion);
        if ("reject".equals(action) || "cancel".equals(action))
        {
            redisService.releaseBookingSlot(b.getHouseId(), b.getVisitDate(), b.getTimeSlot(),
                    buildBookingLockHolder(b.getTenantId(), b.getBookingNo()));
        }
        else if ("approve".equals(action))
        {
            houseMapper.updateHouseStatus(b.getHouseId(), "2");
            redisService.evictHouse(b.getHouseId());
        }
        pushMessage(b.getTenantId(), title,
                "您的看房单 " + b.getBookingNo() + "（" + b.getHouseTitle() + "）状态已更新。" + (opinion == null ? "" : "备注：" + opinion),
                "booking");
        redisService.evictDashboard();
    }

    private void addAudit(String targetType, Long targetId, String action, Long auditorId, String auditorName, String opinion)
    {
        SrAuditRecord rec = new SrAuditRecord();
        rec.setTargetType(targetType);
        rec.setTargetId(targetId);
        rec.setAction(action);
        rec.setAuditorId(auditorId);
        rec.setAuditorName(auditorName);
        rec.setOpinion(opinion);
        opsMapper.insertAuditRecord(rec);
    }

    // ================== 合同 & 自动生成账单 ==================
    public List<SrContract> listContracts(SrContract q) { return opsMapper.selectContractList(q); }

    @Transactional(rollbackFor = Exception.class)
    public SrContract createContract(SrContract c)
    {
        SrHouse h = houseMapper.selectHouseById(c.getHouseId());
        if (h == null) throw new ServiceException("房源不存在");
        c.setContractNo(genNo("HT"));
        c.setHouseTitle(h.getTitle());
        if (c.getLandlordId() == null) c.setLandlordId(h.getLandlordId());
        if (c.getLandlordName() == null || c.getLandlordName().isEmpty()) c.setLandlordName(h.getLandlordName());
        if (c.getMonthlyRent() == null) c.setMonthlyRent(h.getRentPrice());
        if (c.getDeposit() == null) c.setDeposit(h.getDepositPrice());
        if (c.getStatus() == null || c.getStatus().isEmpty()) c.setStatus("1");
        opsMapper.insertContract(c);

        // 房源状态流转为已出租
        houseMapper.updateHouseStatus(h.getHouseId(), "3");

        // 自动生成押金账单与首期租金账单
        opsMapper.insertBill(buildContractBill(c, h, "押金", "签约押金", c.getDeposit(),
                "合同 " + c.getContractNo() + " 自动生成"));
        opsMapper.insertBill(buildContractBill(c, h, "租金", c.getStartDate().substring(0, 7) + " 首期",
                c.getMonthlyRent(), "合同 " + c.getContractNo() + " 首期月租"));

        pushMessage(c.getTenantId(), "租约签约生效",
                "您已签约「" + h.getTitle() + "」，合同编号 " + c.getContractNo() + "，押金与首期租金账单已生成。",
                "bill");
        redisService.evictHouse(h.getHouseId());
        return c;
    }

    private SrBill buildContractBill(SrContract c, SrHouse h, String billType, String billPeriod,
            BigDecimal amount, String remark)
    {
        SrBill bill = new SrBill();
        bill.setBillNo(genNo("BL"));
        bill.setContractId(c.getContractId());
        bill.setHouseId(h.getHouseId());
        bill.setHouseTitle(h.getTitle());
        bill.setTenantId(c.getTenantId());
        bill.setTenantName(c.getTenantName());
        bill.setBillType(billType);
        bill.setBillPeriod(billPeriod);
        bill.setAmount(amount);
        bill.setDueDate(c.getStartDate());
        bill.setStatus("0");
        bill.setRemark(remark);
        return bill;
    }

    @Transactional(rollbackFor = Exception.class)
    public void terminateContract(Long contractId)
    {
        SrContract c = opsMapper.selectContractById(contractId);
        if (c == null) throw new ServiceException("合同不存在");
        opsMapper.updateContractStatus(contractId, "3");
        houseMapper.updateHouseStatus(c.getHouseId(), "1");
        redisService.evictHouse(c.getHouseId());
        pushMessage(c.getTenantId(), "退租完成通知",
                "您的合同 " + c.getContractNo() + " 已办理退租，房源已恢复空置状态。", "booking");
    }

    // ================== 账单 ==================
    public List<SrBill> listBills(SrBill q) { return opsMapper.selectBillList(q); }

    public int addBill(SrBill b)
    {
        b.setBillNo(genNo("BL"));
        if (b.getHouseId() != null && (b.getHouseTitle() == null || b.getHouseTitle().isEmpty()))
        {
            SrHouse h = houseMapper.selectHouseById(b.getHouseId());
            if (h != null) b.setHouseTitle(h.getTitle());
        }
        int r = opsMapper.insertBill(b);
        redisService.evictDashboard();
        return r;
    }

    @Transactional(rollbackFor = Exception.class)
    public void payBill(Long billId, String payMethod, Long operatorUserId, boolean isAdminOrLandlord)
    {
        SrBill b = opsMapper.selectBillById(billId);
        if (b == null) throw new ServiceException("账单不存在");
        if (!isAdminOrLandlord && !Objects.equals(b.getTenantId(), operatorUserId))
        {
            throw new ServiceException("无权支付他人账单", HttpStatus.FORBIDDEN);
        }
        if ("1".equals(b.getStatus())) throw new ServiceException("该账单已支付");
        opsMapper.payBill(billId, payMethod);
        pushMessage(b.getTenantId(), "账单缴费成功",
                "账单 " + b.getBillNo() + "（" + b.getBillType() + " ¥" + b.getAmount() + "）已通过" + payMethod + "完成支付。",
                "bill");
        redisService.evictDashboard();
    }

    // ================== 报修保洁工单 ==================
    public List<SrServiceOrder> listOrders(SrServiceOrder q) { return opsMapper.selectOrderList(q); }

    public SrServiceOrder createOrder(SrServiceOrder o)
    {
        o.setOrderNo(genNo("WO"));
        if (o.getHouseId() != null)
        {
            SrHouse h = houseMapper.selectHouseById(o.getHouseId());
            if (h != null)
            {
                o.setHouseTitle(h.getTitle());
                pushMessage(h.getLandlordId(), "新的报修/保洁工单",
                        "租客 " + o.getTenantName() + " 提交了「" + o.getServiceType() + "」工单：" + o.getDescription(),
                        "order");
            }
        }
        opsMapper.insertOrder(o);
        redisService.evictDashboard();
        return o;
    }

    public int updateOrder(SrServiceOrder o)
    {
        int r = opsMapper.updateOrder(o);
        if ("2".equals(o.getStatus()) && o.getOrderId() != null)
        {
            SrServiceOrder existing = opsMapper.selectOrderById(o.getOrderId());
            if (existing != null)
            {
                pushMessage(existing.getTenantId(), "服务工单已完成",
                        "您的工单 " + existing.getOrderNo() + "（" + existing.getServiceType() + "）已处理完成。",
                        "order");
            }
        }
        redisService.evictDashboard();
        return r;
    }

    // ================== 智能设备、告警规则与上报 ==================
    public List<SrDevice> listDevices(SrDevice q) { return opsMapper.selectDeviceList(q); }
    public int addDevice(SrDevice d)
    {
        if (d.getHouseId() != null)
        {
            SrHouse h = houseMapper.selectHouseById(d.getHouseId());
            if (h != null) d.setHouseTitle(h.getTitle());
        }
        int r = opsMapper.insertDevice(d);
        redisService.evictDashboard();
        return r;
    }
    public int updateDevice(SrDevice d)
    {
        int r = opsMapper.updateDevice(d);
        redisService.evictDashboard();
        return r;
    }
    public int deleteDevice(Long id)
    {
        int r = opsMapper.deleteDeviceById(id);
        redisService.evictDashboard();
        return r;
    }

    public List<SrAlertRule> listAlertRules(SrAlertRule q) { return opsMapper.selectAlertRuleList(q); }
    public int addAlertRule(SrAlertRule r) { return opsMapper.insertAlertRule(r); }
    public int updateAlertRule(SrAlertRule r) { return opsMapper.updateAlertRule(r); }
    public int deleteAlertRule(Long id) { return opsMapper.deleteAlertRuleById(id); }

    public List<SrDeviceData> listDeviceData(SrDeviceData q) { return opsMapper.selectDeviceDataList(q); }

    /**
     * 模拟设备数据上报，并自动按 sr_alert_rule 规则评估触发异常告警
     */
    @Transactional(rollbackFor = Exception.class)
    public SrDeviceData reportDeviceData(Long deviceId, String metricName, BigDecimal metricValue, String unit)
    {
        SrDevice dev = opsMapper.selectDeviceById(deviceId);
        if (dev == null) throw new ServiceException("设备不存在");
        SrDeviceData data = new SrDeviceData();
        data.setDeviceId(deviceId);
        data.setDeviceName(dev.getDeviceName());
        data.setHouseId(dev.getHouseId());
        data.setHouseTitle(dev.getHouseTitle());
        data.setDeviceType(dev.getDeviceType());
        data.setMetricName(metricName);
        data.setMetricValue(metricValue);
        data.setUnit(unit);
        data.setIsAlert("0");
        data.setHandleStatus("0");

        List<SrAlertRule> rules = opsMapper.selectEnabledRulesByType(dev.getDeviceType());
        for (SrAlertRule r : rules)
        {
            if (Objects.equals(metricName, r.getMetricName()) && matchThreshold(metricValue, r.getCompareOp(), r.getThresholdVal()))
            {
                data.setIsAlert("1");
                data.setAlertLevel(r.getSeverity());
                data.setAlertMsg(r.getRuleName() + "：上报值 " + metricValue + (unit == null ? "" : unit)
                        + "（阈值 " + r.getCompareOp() + r.getThresholdVal() + (r.getUnit() == null ? "" : r.getUnit()) + "）");
                data.setHandleStatus("1");
                break;
            }
        }
        opsMapper.insertDeviceData(data);

        // 更新设备最新读数与在线状态
        SrDevice upd = new SrDevice();
        upd.setDeviceId(deviceId);
        upd.setLastValue(metricValue + (unit == null ? "" : " " + unit));
        upd.setOnlineStatus("1");
        upd.setLastReportTime(new Date());
        if ("电量".equals(metricName))
        {
            upd.setBatteryPct(metricValue.intValue());
        }
        opsMapper.updateDevice(upd);

        if ("1".equals(data.getIsAlert()))
        {
            SrHouse h = houseMapper.selectHouseById(dev.getHouseId());
            if (h != null) pushMessage(h.getLandlordId(), "设备异常告警：" + dev.getDeviceName(), data.getAlertMsg(), "alert");
        }
        redisService.evictDashboard();
        return data;
    }

    public int handleAlert(Long dataId, String remark)
    {
        int r = opsMapper.handleDeviceAlert(dataId, remark);
        redisService.evictDashboard();
        return r;
    }

    private boolean matchThreshold(BigDecimal val, String op, BigDecimal threshold)
    {
        if (val == null || threshold == null || op == null) return false;
        int cmp = val.compareTo(threshold);
        return switch (op)
        {
            case "<" -> cmp < 0;
            case "<=" -> cmp <= 0;
            case ">" -> cmp > 0;
            case ">=" -> cmp >= 0;
            default -> false;
        };
    }

    // ================== 看板统计（Redis 缓存） ==================
    public Map<String, Object> getDashboardStatsCached()
    {
        Map<String, Object> cached = redisService.getDashboardStats();
        if (cached != null)
        {
            cached.put("fromCache", true);
            return cached;
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("overview", opsMapper.selectOverviewCounts());
        stats.put("houseStatus", opsMapper.selectHouseStatusDistribution());
        stats.put("districtStats", opsMapper.selectDistrictStats());
        stats.put("billStatus", opsMapper.selectBillStatusDistribution());
        stats.put("alertSeverity", opsMapper.selectAlertSeverityDistribution());
        stats.put("orderTypes", opsMapper.selectOrderTypeDistribution());
        redisService.setDashboardStats(stats);
        stats.put("fromCache", false);
        return stats;
    }

    private String todayBasicIsoDate()
    {
        LocalDate today = LocalDate.now();
        if (!today.equals(cachedDateKey))
        {
            cachedBasicIsoDate = today.format(DateTimeFormatter.BASIC_ISO_DATE);
            cachedDateKey = today;
        }
        return cachedBasicIsoDate;
    }

    private String genUniqueBookingNo()
    {
        String date = todayBasicIsoDate();
        // 保留 UUID.randomUUID() 提供的 48-bit 密码学随机熵，零中间字符串分配直接格式化为 12 位大写十六进制
        long entropy48 = UUID.randomUUID().getMostSignificantBits() >>> 16;
        char[] buf = new char[22];
        buf[0] = 'B';
        buf[1] = 'K';
        date.getChars(0, 8, buf, 2);
        for (int i = 21; i >= 10; i--)
        {
            buf[i] = HEX_UPPER[(int) (entropy48 & 0xFL)];
            entropy48 >>>= 4;
        }
        return new String(buf);
    }

    private String genNo(String prefix)
    {
        int rnd = ThreadLocalRandom.current().nextInt(1000, 10000);
        return prefix + todayBasicIsoDate() + rnd;
    }
}
